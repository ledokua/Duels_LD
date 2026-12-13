package net.ledok.duels_ld.manager;

import net.ledok.duels_ld.DuelsLdMod;
import net.ledok.duels_ld.api.DuelsApi;
import net.ledok.duels_ld.integration.EdenBridge;
import net.ledok.duels_ld.tournament.Series;
import net.ledok.duels_ld.tournament.TournamentRound;
import net.ledok.duels_ld.tournament.TournamentSettings;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.BossEvent;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * The rounds of a tournament series (spec §6), on the series' one {@link ActiveDuel}: the players stay in the arena
 * from the first round to the last.
 *
 * <p>Each round: bans (blind, Eden ban picker) → picks (blind, Eden rental picker limited to the kits not banned) →
 * countdown → fight. A round ends by a kill, or at the time limit by HP %, then damage dealt, then overtime (healing
 * reduced). A double KO, or a full tie after overtime, is replayed ({@code maxReplays} in a row, then damage dealt
 * decides). A fighter who is gone when a round ends (disconnect past the grace) loses the series.
 *
 * <p>DuelManager calls in here; everything runs on the server thread.
 */
final class TournamentRounds {
    enum PickState { WAITING, DONE, FAILED }

    private TournamentRounds() {
    }

    private static MutableComponent tr(String key, Object... args) {
        return Component.translatable("duels_ld.tournament.round." + key, args);
    }

    private static List<ServerPlayer> online(MinecraftServer server, TournamentRound run) {
        List<ServerPlayer> out = new ArrayList<>(2);
        for (UUID id : List.of(run.sideA, run.sideB)) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p != null) out.add(p);
        }
        return out;
    }

    private static void tell(MinecraftServer server, TournamentRound run, Component message) {
        for (ServerPlayer p : online(server, run)) {
            p.sendSystemMessage(message);
        }
    }

    // ---- round start ----

    /** A round begins (the players are at their spawns, frozen): bans, picks or the countdown. */
    static void beginRound(MinecraftServer server, ActiveDuel duel) {
        TournamentRound run = duel.getTournament();
        TournamentSettings s = run.settings;
        // Frozen, silenced and unhurt until the fight starts (also between rounds, while bans and picks run).
        duel.setCountdown(true);
        run.bans.clear();
        run.bansDone.clear();
        // Carry-over: the series' bans stay locked for both players; per round: a fresh start.
        if (!s.bansCarryOver) run.banned.clear();
        run.bansThisRound = 0;
        run.deathTick.clear();
        run.overtime = false;
        duel.getSettings().setDurationSeconds(s.roundSeconds);
        duel.getSettings().setWinHpPercentage(0);
        duel.resetPausedMs();
        for (UUID id : List.of(run.sideA, run.sideB)) {
            duel.setRentalPick(id, null, List.of());
        }
        run.kits = !s.ownGear && EdenBridge.rentalAvailable() && !EdenBridge.rentalPresets(s.level).isEmpty();
        tell(server, run, tr("start", run.round, run.scoreA, run.scoreB).withStyle(ChatFormatting.GOLD));
        boolean banPhase = run.kits && s.bans && s.bansPerPlayer > 0 && EdenBridge.tournamentPicksAvailable();
        if (banPhase) {
            int left = allowed(run).size();
            run.bansThisRound = net.ledok.duels_ld.tournament.BanRule.bansThisRound(s.bansPerPlayer, left, s.bansCarryOver);
            if (run.bansThisRound == 0) {
                // Carry-over keeps at least 3 kits: too few left for another ban.
                tell(server, run, tr("no_bans", left).withStyle(ChatFormatting.LIGHT_PURPLE));
                banPhase = false;
            }
        }
        if (banPhase) {
            startBans(server, duel);
        } else if (run.kits) {
            startPicks(server, duel);
        } else if (s.ownGear && EdenBridge.ownCopyAvailable()) {
            if (lendOwnCopies(server, duel)) {
                startCountdown(server, duel);
            } else {
                // Not from inside the round setup: the series is stopped on the next tick (back to PENDING).
                String tid = run.tournamentId;
                String sid = run.seriesId;
                server.execute(() -> DuelManager.abortTournamentSeries(server, tid, sid));
            }
        } else {
            startCountdown(server, duel);
        }
    }

    /** Marks an own-gear copy session in {@code lentKit}, so the usual rental end gives the originals back. */
    static final String OWN_GEAR = "own_gear";

    /**
     * Own-gear mode (D3): each round the players fight in fresh copies of their own items; the originals stay in
     * Eden's stash and come back untouched at the end (no wear, no used consumables).
     */
    private static boolean lendOwnCopies(MinecraftServer server, ActiveDuel duel) {
        TournamentRound run = duel.getTournament();
        String session = "duels:" + duel.getMatchId() + ":" + run.round + ":" + run.records.size() + ":own";
        for (UUID id : List.of(run.sideA, run.sideB)) {
            ServerPlayer player = server.getPlayerList().getPlayer(id);
            if (player == null) continue;
            if (!duel.getLentKit(id).isEmpty()) {
                EdenBridge.endRentalKeepHealth(player);
            }
            if (!EdenBridge.beginOwnCopy(player, session, run.keepSkillTree())) {
                DuelsLdMod.LOGGER.warn("[Duels] Tournament {} {}: couldn't give {} copies of their gear; the series is cancelled.",
                        run.tournamentId, run.seriesId, player.getGameProfile().getName());
                return false;
            }
            duel.setRentalSession(session);
            duel.setLentKit(id, OWN_GEAR);
            player.setHealth(player.getMaxHealth());
            duel.setLastHealth(id, player.getHealth());
        }
        Series.RoundRecord record = new Series.RoundRecord();
        record.pickA = "";
        record.pickB = "";
        run.pendingRecord = record;
        return true;
    }

    private static void startBans(MinecraftServer server, ActiveDuel duel) {
        TournamentRound run = duel.getTournament();
        run.phase = TournamentRound.Phase.BANS;
        run.phaseEndsAt = System.currentTimeMillis() + Math.max(5, run.settings.banSeconds) * 1000L;
        duel.getBossBar().setColor(BossEvent.BossBarColor.PURPLE);
        for (UUID id : List.of(run.sideA, run.sideB)) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p == null || !openBans(p, duel)) {
                run.bansDone.add(id);
            }
        }
    }

    private static boolean openBans(ServerPlayer player, ActiveDuel duel) {
        TournamentRound run = duel.getTournament();
        long remaining = run.phaseEndsAt - System.currentTimeMillis();
        if (remaining <= 0) return false;
        UUID id = player.getUUID();
        // Carry-over: kits banned earlier in the series aren't offered again.
        List<String> offer = run.settings.bansCarryOver && !run.banned.isEmpty() ? allowed(run) : null;
        boolean opened = EdenBridge.openBanPicker(player, run.settings.level,
                tr("ban_title", run.round), tr("ban_hint", run.bansThisRound), run.bansThisRound, offer, remaining,
                bans -> {
                    if (run.phase != TournamentRound.Phase.BANS || duel.getTournament() != run) return;
                    run.bans.put(id, List.copyOf(bans));
                    run.bansDone.add(id);
                    player.sendSystemMessage(tr("banned_own", bans.isEmpty() ? tr("none") : Component.literal(classNames(bans)))
                            .withStyle(ChatFormatting.GRAY));
                },
                () -> {
                    if (run.phase == TournamentRound.Phase.BANS) run.bansDone.add(id);
                });
        if (opened) {
            player.sendSystemMessage(tr("ban_start", run.bansThisRound, Math.max(5, run.settings.banSeconds))
                    .withStyle(ChatFormatting.LIGHT_PURPLE));
        }
        return opened;
    }

    private static void startPicks(MinecraftServer server, ActiveDuel duel) {
        TournamentRound run = duel.getTournament();
        run.phase = TournamentRound.Phase.PICKS;
        run.phaseEndsAt = System.currentTimeMillis() + Math.max(5, run.settings.pickSeconds) * 1000L;
        duel.getBossBar().setColor(BossEvent.BossBarColor.YELLOW);
        for (UUID id : List.of(run.sideA, run.sideB)) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p != null) openPicks(p, duel);
        }
    }

    private static List<String> allowed(TournamentRound run) {
        return net.ledok.duels_ld.tournament.BanRule.allowed(EdenBridge.rentalPresets(run.settings.level), run.banned);
    }

    private static boolean openPicks(ServerPlayer player, ActiveDuel duel) {
        TournamentRound run = duel.getTournament();
        long remaining = run.phaseEndsAt - System.currentTimeMillis();
        if (remaining <= 0) return false;
        UUID id = player.getUUID();
        String kit = duel.getRentalKit(id);
        EdenBridge.Pick current = kit == null ? null : new EdenBridge.Pick(kit, duel.getRentalSpells(id));
        boolean opened = EdenBridge.openRentalPicker(player, run.settings.level, tr("pick_title", run.round),
                tr("pick_hint"), current, remaining, allowed(run),
                pick -> {
                    if (run.phase != TournamentRound.Phase.PICKS || duel.getTournament() != run) return;
                    duel.setRentalPick(id, pick.kitId(), pick.spells());
                    player.sendSystemMessage(tr("picked_own", className(pick.kitId())).withStyle(ChatFormatting.GREEN));
                },
                () -> {
                });
        if (opened) {
            player.sendSystemMessage(tr("pick_start", Math.max(5, run.settings.pickSeconds)).withStyle(ChatFormatting.GOLD));
        } else {
            player.sendSystemMessage(Component.translatable("duels_ld.rental.picker_failed").withStyle(ChatFormatting.RED));
        }
        return opened;
    }

    private static void startCountdown(MinecraftServer server, ActiveDuel duel) {
        TournamentRound run = duel.getTournament();
        run.phase = TournamentRound.Phase.COUNTDOWN;
        duel.resetCountdown(run.settings.countdownSeconds);
        duel.getBossBar().setColor(BossEvent.BossBarColor.RED);
        // Every round starts with all spells ready (the last round's casts, or casts from before the match).
        for (ServerPlayer p : online(server, run)) {
            net.ledok.duels_ld.integration.SpellCooldowns.reset(p);
        }
        tell(server, run, Component.translatable("duels_ld.duel.starting_soon", duel.getInitialCountdownSeconds()));
    }

    /** Bans or picks are running (the countdown hasn't begun). */
    static boolean isPicking(ActiveMatch match) {
        TournamentRound run = match.getTournament();
        return run != null && !run.finishing
                && (run.phase == TournamentRound.Phase.BANS || run.phase == TournamentRound.Phase.PICKS);
    }

    /** One tick of the ban/pick phase with both fighters online. */
    static PickState tickPicking(MinecraftServer server, ActiveDuel duel, long now) {
        TournamentRound run = duel.getTournament();
        long remaining = run.phaseEndsAt - now;
        if (run.phase == TournamentRound.Phase.BANS) {
            boolean done = run.bansDone.contains(run.sideA) && run.bansDone.contains(run.sideB);
            if (!done && remaining > 0) {
                bossTimer(duel, "boss_ban", remaining, run.settings.banSeconds);
                return PickState.WAITING;
            }
            for (ServerPlayer p : online(server, run)) {
                EdenBridge.closeRentalPicker(p);
            }
            // At least one kit always stays: bans that would leave none are dropped (kit lists may have changed).
            List<String> added = net.ledok.duels_ld.tournament.BanRule.apply(run.banned, run.bans.values(),
                    EdenBridge.rentalPresets(run.settings.level));
            if (added.isEmpty()) {
                for (UUID id : List.of(run.sideA, run.sideB)) {
                    List<String> own = new ArrayList<>(run.bans.getOrDefault(id, List.of()));
                    own.retainAll(run.banned);
                    run.bans.put(id, own); // only what really counts goes into the round record
                }
            }
            MutableComponent reveal = tr("bans_revealed", banLine(run, run.sideA), banLine(run, run.sideB));
            if (run.settings.bansCarryOver && !run.banned.isEmpty()) {
                reveal.append(" ").append(tr("bans_locked", classNames(new ArrayList<>(run.banned))));
            }
            tell(server, run, reveal.withStyle(ChatFormatting.LIGHT_PURPLE));
            startPicks(server, duel);
            return PickState.WAITING;
        }
        boolean allPicked = duel.getRentalKit(run.sideA) != null && duel.getRentalKit(run.sideB) != null;
        if (!allPicked && remaining > 0) {
            bossTimer(duel, "boss_pick", remaining, run.settings.pickSeconds);
            return PickState.WAITING;
        }
        return lend(server, duel) ? PickState.DONE : PickState.FAILED;
    }

    private static void bossTimer(ActiveDuel duel, String key, long remaining, int total) {
        int seconds = (int) ((remaining + 999) / 1000);
        Component name = tr(key, seconds);
        if (!name.equals(duel.getBossBar().getName())) {
            duel.getBossBar().setName(name);
            duel.getBossBar().setProgress(Math.max(0f, Math.min(1f, seconds / (float) Math.max(5, total))));
        }
    }

    private static Component banLine(TournamentRound run, UUID player) {
        List<String> bans = run.bans.getOrDefault(player, List.of());
        return Component.literal(nameOf(run, player) + ": ").append(bans.isEmpty() ? tr("none") : Component.literal(classNames(bans)));
    }

    /** Lends every fighter their pick (a random allowed kit when they didn't pick). False = cancel the series. */
    private static boolean lend(MinecraftServer server, ActiveDuel duel) {
        TournamentRound run = duel.getTournament();
        List<String> allowed = allowed(run);
        String session = "duels:" + duel.getMatchId() + ":" + run.round + ":" + run.records.size();
        Series.RoundRecord record = new Series.RoundRecord();
        for (UUID id : List.of(run.sideA, run.sideB)) {
            ServerPlayer player = server.getPlayerList().getPlayer(id);
            if (player == null) continue;
            EdenBridge.closeRentalPicker(player);
            String kit = duel.getRentalKit(id);
            boolean auto = kit == null || !allowed.contains(kit);
            EdenBridge.Pick pick = auto
                    ? new EdenBridge.Pick(allowed.get(ThreadLocalRandom.current().nextInt(allowed.size())), List.of())
                    : new EdenBridge.Pick(kit, duel.getRentalSpells(id));
            // The previous round's loadout goes back first (Eden lends one session at a time); health is reset below.
            if (!duel.getLentKit(id).isEmpty()) {
                EdenBridge.endRentalKeepHealth(player);
            }
            if (!EdenBridge.beginRental(player, session, pick, run.keepSkillTree())) {
                DuelsLdMod.LOGGER.warn("[Duels] Tournament {} {}: couldn't lend {} to {}; the series is cancelled.",
                        run.tournamentId, run.seriesId, pick.kitId(), player.getGameProfile().getName());
                return false;
            }
            duel.setRentalSession(session);
            duel.setRentalPick(id, pick.kitId(), pick.spells());
            duel.setLentKit(id, pick.kitId());
            if (id.equals(run.sideA)) record.pickA = pick.kitId();
            else record.pickB = pick.kitId();
            player.setHealth(player.getMaxHealth());
            duel.setLastHealth(id, player.getHealth());
            player.sendSystemMessage(Component.translatable(auto ? "duels_ld.rental.auto" : "duels_ld.rental.lent",
                    className(pick.kitId())).withStyle(ChatFormatting.GREEN));
        }
        record.bansA = new ArrayList<>(run.bans.getOrDefault(run.sideA, List.of()));
        record.bansB = new ArrayList<>(run.bans.getOrDefault(run.sideB, List.of()));
        run.pendingRecord = record;
        net.ledok.duels_ld.tournament.BracketSync.onRoundLive(server, run, className(record.pickA), iconOf(server, run.sideA),
                className(record.pickB), iconOf(server, run.sideB));
        // Eden puts the picked spells into the book a moment later: refresh the icons then (the book's look may change).
        String tid = run.tournamentId;
        String sid = run.seriesId;
        int round = run.round;
        net.ledok.duels_ld.Later.run(server, 40, () -> {
            if (duel.getTournament() != run || run.round != round || run.finishing) return;
            net.ledok.duels_ld.tournament.BracketSync.onRoundLive(server, run, className(record.pickA), iconOf(server, run.sideA),
                    className(record.pickB), iconOf(server, run.sideB));
        });
        tell(server, run, tr("picks_revealed", nameOf(run, run.sideA), className(record.pickA),
                nameOf(run, run.sideB), className(record.pickB)).withStyle(ChatFormatting.AQUA));
        startCountdown(server, duel);
        return true;
    }

    /** A fighter is back within the grace: reopen their ban or pick screen. */
    static void onReconnect(ServerPlayer player, ActiveDuel duel) {
        TournamentRound run = duel.getTournament();
        if (run == null) return;
        if (run.phase == TournamentRound.Phase.BANS && !run.bansDone.contains(player.getUUID())) {
            if (!openBans(player, duel)) run.bansDone.add(player.getUUID());
        } else if (run.phase == TournamentRound.Phase.PICKS) {
            openPicks(player, duel);
        }
    }

    /** {@code /duel pick} during a tournament pick phase. */
    static boolean reopenPicker(ServerPlayer player, ActiveDuel duel) {
        TournamentRound run = duel.getTournament();
        return run != null && run.phase == TournamentRound.Phase.PICKS && openPicks(player, duel);
    }

    /** The countdown ended: the fight starts. */
    static void onFightStart(ActiveDuel duel) {
        TournamentRound run = duel.getTournament();
        run.phase = TournamentRound.Phase.FIGHT;
        run.damageAtStart.put(run.sideA, duel.getDamageDealt(run.sideA));
        run.damageAtStart.put(run.sideB, duel.getDamageDealt(run.sideB));
    }

    private static float roundDamage(ActiveDuel duel, UUID player) {
        TournamentRound run = duel.getTournament();
        return duel.getDamageDealt(player) - run.damageAtStart.getOrDefault(player, 0f);
    }

    // ---- round end ----

    /** A fighter took a lethal hit (prevented): noted for double KOs. */
    static void onLethal(ActiveDuel duel, UUID player, int tick) {
        TournamentRound run = duel.getTournament();
        if (run != null) run.deathTick.putIfAbsent(player, tick);
    }

    /** Healing multiplier for this player: the tournament's overtime healing, else 1. */
    static float healingFactor(ActiveMatch match) {
        TournamentRound run = match == null ? null : match.getTournament();
        return run != null && run.overtime && run.phase == TournamentRound.Phase.FIGHT ? (float) run.settings.overtimeHealing : 1f;
    }

    /** The round's time ran out with both fighters online. True = the series is decided: end the duel. */
    static boolean onTimeout(MinecraftServer server, ActiveDuel duel, ServerPlayer p1, ServerPlayer p2) {
        TournamentRound run = duel.getTournament();
        float hpA = p1.getHealth() / Math.max(1f, p1.getMaxHealth());
        float hpB = p2.getHealth() / Math.max(1f, p2.getMaxHealth());
        int winner = 0;
        String reason;
        if (Math.abs(hpA - hpB) > 0.001f) {
            winner = hpA > hpB ? Series.SIDE_A : Series.SIDE_B;
            reason = "timeout_hp";
        } else {
            float dA = roundDamage(duel, run.sideA);
            float dB = roundDamage(duel, run.sideB);
            if (Math.abs(dA - dB) > 0.5f) {
                winner = dA > dB ? Series.SIDE_A : Series.SIDE_B;
                reason = "timeout_damage";
            } else if (!run.overtime && run.settings.overtimeSeconds > 0) {
                run.overtime = true;
                duel.getSettings().setDurationSeconds(duel.getSettings().getDurationSeconds() + run.settings.overtimeSeconds);
                tell(server, run, tr("overtime", run.settings.overtimeSeconds,
                        Math.round((1 - run.settings.overtimeHealing) * 100)).withStyle(ChatFormatting.RED));
                return false;
            } else {
                reason = "tie";
            }
        }
        return !roundDecided(server, duel, winner, reason);
    }

    /**
     * DuelManager's endDuel for a tournament series. True = handled (the series goes on: next round, nothing to end);
     * false = the series is decided ({@code run.finishing} and its result are set) and endDuel does the real end.
     */
    static boolean onRoundEnd(MinecraftServer server, ActiveDuel duel, boolean draw, @Nullable UUID winner) {
        TournamentRound run = duel.getTournament();
        ServerPlayer a = server.getPlayerList().getPlayer(run.sideA);
        ServerPlayer b = server.getPlayerList().getPlayer(run.sideB);
        // Gone past the grace (or at once with "instant"): a technical loss of the series.
        if (a == null || b == null) {
            DuelCombatLog.cancel(server, duel);
            finish(run, a == null && b == null ? Series.NOBODY : a == null ? Series.SIDE_B : Series.SIDE_A, "forfeit");
            return false;
        }
        Integer tickA = run.deathTick.get(run.sideA);
        Integer tickB = run.deathTick.get(run.sideB);
        if (tickA != null && tickA.equals(tickB)) {
            return roundDecided(server, duel, 0, "double_ko");
        }
        return roundDecided(server, duel, draw || winner == null ? 0 : run.sideOf(winner), draw ? "tie" : "kill");
    }

    /** side 0 = no winner (replay). Returns true while the series goes on. */
    private static boolean roundDecided(MinecraftServer server, ActiveDuel duel, int side, String reason) {
        TournamentRound run = duel.getTournament();
        if (side == 0) {
            run.replaysInRow++;
            if (run.replaysInRow > run.settings.maxReplays) {
                float dA = roundDamage(duel, run.sideA);
                float dB = roundDamage(duel, run.sideB);
                side = Math.abs(dA - dB) > 0.5f ? (dA > dB ? Series.SIDE_A : Series.SIDE_B)
                        : (ThreadLocalRandom.current().nextBoolean() ? Series.SIDE_A : Series.SIDE_B);
                reason = Math.abs(dA - dB) > 0.5f ? "replays_damage" : "replays_random";
            }
        }
        DuelCombatLog.end(server, duel, side == Series.SIDE_A ? 1 : side == Series.SIDE_B ? 2 : 0);
        Series.RoundRecord record = run.pendingRecord != null ? run.pendingRecord : new Series.RoundRecord();
        run.pendingRecord = null;
        record.number = run.round;
        record.winner = side;
        record.reason = reason;
        record.combatRecord = duel.getCombatRecord();
        run.records.add(record);
        DuelCombatLog.announce(server, duel, List.of(run.sideA, run.sideB));

        if (side == 0) {
            tell(server, run, tr("replay." + reason, run.replaysInRow, run.settings.maxReplays).withStyle(ChatFormatting.YELLOW));
            nextRound(server, duel);
            return true;
        }
        run.replaysInRow = 0;
        run.addWin(side);
        tell(server, run, tr("won." + reason, nameOf(run, run.player(side)), run.round, run.scoreA, run.scoreB)
                .withStyle(ChatFormatting.GOLD));
        net.ledok.duels_ld.tournament.TournamentManager.onRoundRecorded(run);
        int seriesWinner = run.seriesWinner();
        if (seriesWinner != 0) {
            finish(run, seriesWinner, "win");
            return false;
        }
        run.round++;
        nextRound(server, duel);
        return true;
    }

    private static void finish(TournamentRound run, int side, String reason) {
        run.finishing = true;
        run.resultSide = side;
        run.resultReason = reason;
    }

    /** Clears the arena and the fighters and starts the next round (players stay in the arena). */
    private static void nextRound(MinecraftServer server, ActiveDuel duel) {
        TournamentRound run = duel.getTournament();
        ArenaManager.Arena arena = duel.getArenaName() == null ? null : ArenaManager.getArena(duel.getArenaName());
        // Traps, summons, projectiles and items of the last round.
        ArenaCleanup.onFightStart(server, duel.getArenaName(), "round",
                net.ledok.duels_ld.tournament.SeriesKey.of(run.tournamentId, run.seriesId));
        for (ServerPlayer p : online(server, run)) {
            resetFighter(p);
            if (arena != null) {
                DuelManager.teleportToSpawn(duel, arena, p);
            }
            duel.setFreezePosition(p.getUUID(), p.position());
            duel.setLastHealth(p.getUUID(), p.getHealth());
        }
        duel.setStartTime(0L);
        beginRound(server, duel);
    }

    /** Between rounds: no effects (buffs, DoTs), no fire, full health and food. */
    static void resetFighter(ServerPlayer player) {
        player.removeAllEffects();
        player.setAbsorptionAmount(0f);
        player.clearFire();
        player.setTicksFrozen(0);
        player.fallDistance = 0f;
        player.setDeltaMovement(0, 0, 0);
        player.setHealth(player.getMaxHealth());
        player.getFoodData().setFoodLevel(20);
        player.getFoodData().setSaturation(20f);
        player.setLastHurtByMob(null);
    }

    /**
     * The kit's icon on the bracket: the fighter's spell book (worn, else in the kit), else the main-hand item. Eden's
     * rental presets have no icon of their own.
     */
    private static ItemStack iconOf(MinecraftServer server, UUID id) {
        ServerPlayer p = server.getPlayerList().getPlayer(id);
        return p == null ? ItemStack.EMPTY : net.ledok.duels_ld.integration.SpellBooks.iconOf(p);
    }

    // ---- names ----

    private static String nameOf(TournamentRound run, UUID id) {
        return net.ledok.duels_ld.tournament.TournamentManager.nameOf(run.tournamentId, id);
    }

    private static String className(String kitId) {
        if (kitId == null || kitId.isEmpty()) return "?";
        int slash = kitId.lastIndexOf('/');
        return slash >= 0 ? kitId.substring(slash + 1) : kitId;
    }

    private static String classNames(List<String> kits) {
        List<String> names = new ArrayList<>();
        for (String k : kits) names.add(className(k));
        return String.join(", ", names);
    }

    static DuelsApi.Mode mode() {
        return DuelsApi.Mode.ONE_V_ONE;
    }
}
