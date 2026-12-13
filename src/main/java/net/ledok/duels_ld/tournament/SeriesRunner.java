package net.ledok.duels_ld.tournament;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.ledok.duels_ld.DuelsLdMod;
import net.ledok.duels_ld.integration.EdenBridge;
import net.ledok.duels_ld.manager.ArenaManager;
import net.ledok.duels_ld.manager.DuelManager;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Starting a series (spec §4/§6): the start checks, the 60 s ready check (Eden click prompts, chat links as the
 * fallback), the pre-capture guard, the arena lock and the hand-over to {@link DuelManager#startTournamentDuel}.
 *
 * <p>Arena lock: everything runs on the server thread, and an arena is taken by {@link ArenaManager#markActive} in
 * the same tick it is checked free, so two launches can't get the same arena. Reservations and breaks are by arena
 * name, so they hold across tournaments. Series are keyed by {@link SeriesKey} (series ids repeat per tournament).
 */
public final class SeriesRunner {
    private static final ResourceLocation ACCEPT = ResourceLocation.fromNamespaceAndPath("duels_ld", "tournament/accept");
    private static final ResourceLocation DECLINE = ResourceLocation.fromNamespaceAndPath("duels_ld", "tournament/decline");

    /** One ready check per series. */
    private static final class Ready {
        final String tournamentId;
        final String seriesId;
        final long deadline;
        /** The arena reserved for this series (spec §4's ArenaLock). */
        final String arena;
        /** {@link SeriesKey} of the series. */
        final String key;
        final Set<UUID> accepted = new HashSet<>();
        final Set<UUID> declined = new HashSet<>();
        boolean waitingForArena;

        Ready(String tournamentId, String seriesId, long deadline, String arena) {
            this.tournamentId = tournamentId;
            this.seriesId = seriesId;
            this.deadline = deadline;
            this.arena = arena;
            this.key = SeriesKey.of(tournamentId, seriesId);
        }
    }

    /**
     * An arena resting after an Auto-Mode match of {@code tournamentId}: no auto start there (by any tournament) until
     * {@code endsAt}.
     */
    public record Break(String tournamentId, long endsAt, String nextSeries) {
    }

    /** {@link SeriesKey} → its ready check. */
    private static final Map<String, Ready> CHECKS = new LinkedHashMap<>();
    /** Arena name → the {@link SeriesKey} whose ready check holds it (global: one arena, one series). */
    private static final Map<String, String> RESERVED = new LinkedHashMap<>();
    /** Arena name → its break (arena names are unique across tournaments; the break names its tournament). */
    private static final Map<String, Break> BREAKS = new LinkedHashMap<>();

    private SeriesRunner() {
    }

    private static MutableComponent tr(String key, Object... args) {
        return Component.translatable("duels_ld.tournament." + key, args);
    }

    public static void init() {
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (server.getTickCount() % 10 == 0) {
                tick(server);
            }
        });
        EdenBridge.onPromptPressed("duels_ld", (player, id) -> {
            if (id.equals(ACCEPT)) respond(player, true);
            else if (id.equals(DECLINE)) respond(player, false);
        });
    }

    public static void clear() {
        CHECKS.clear();
        RESERVED.clear();
        BREAKS.clear();
    }

    /** Breaks still running (arena → break), for the bracket header. */
    public static Map<String, Break> breaks() {
        long now = System.currentTimeMillis();
        BREAKS.values().removeIf(b -> b.endsAt <= now);
        return Map.copyOf(BREAKS);
    }

    /** The ready-check deadline of a series ({@link SeriesKey}), or 0. */
    public static long readyDeadline(String seriesKey) {
        Ready r = CHECKS.get(seriesKey);
        return r == null ? 0L : r.deadline;
    }

    private static Ready remove(String seriesKey) {
        Ready r = CHECKS.remove(seriesKey);
        if (r != null) RESERVED.remove(r.arena, seriesKey);
        return r;
    }

    // ---- start checks ----

    /** Why a series shouldn't start now (spec §4's cases), in order; empty = fine. */
    public enum Problem {
        /** A side is TBD or a BYE: can't be played, only awarded. */
        INCOMPLETE(false),
        /** Already confirming, running or done. */
        STARTED(false),
        /** An earlier round isn't finished. */
        OUT_OF_ORDER(true),
        /** A player is offline (they would lose the ready check). */
        OFFLINE(true),
        /** A player is in another match or activity. */
        BUSY(false),
        /** No arena is free. */
        NO_ARENA(false);

        public final boolean forceable;

        Problem(boolean forceable) {
            this.forceable = forceable;
        }
    }

    public static List<Problem> check(MinecraftServer server, Tournament t, Series s) {
        List<Problem> out = new ArrayList<>();
        if (!s.isPlayable()) out.add(Problem.INCOMPLETE);
        if (s.isStarted() || CHECKS.containsKey(SeriesKey.of(t, s))) out.add(Problem.STARTED);
        if (t.bracket.currentRound() >= 0 && s.round > t.bracket.currentRound()) out.add(Problem.OUT_OF_ORDER);
        for (UUID id : new UUID[]{s.a, s.b}) {
            if (id == null) continue;
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p == null) {
                if (!out.contains(Problem.OFFLINE)) out.add(Problem.OFFLINE);
            } else if (DuelManager.isInDuel(p) || TournamentSpectate.busyElsewhere(id) || isInCheck(id, SeriesKey.of(t, s))) {
                if (!out.contains(Problem.BUSY)) out.add(Problem.BUSY);
            }
        }
        if (freeArena(t, true) == null) out.add(Problem.NO_ARENA);
        return out;
    }

    /** The player is in any ready check now. */
    static boolean isInAnyCheck(UUID player) {
        return isInCheck(player, "");
    }

    /** The player is in a ready check of another series, in any tournament. */
    private static boolean isInCheck(UUID player, String exceptKey) {
        for (Ready r : CHECKS.values()) {
            if (r.key.equals(exceptKey)) continue;
            Tournament t = TournamentManager.get(r.tournamentId);
            Series s = t == null || t.bracket == null ? null : t.bracket.find(r.seriesId);
            if (s != null && s.has(player)) return true;
        }
        return false;
    }

    /**
     * A free 1v1 arena from the tournament's list (any ready one when the list is empty), or null. Free = no fight,
     * no reservation, and (unless {@code breaksToo}) not resting after an Auto-Mode match. Arenas out of a break come
     * first.
     */
    @Nullable
    static ArenaManager.Arena freeArena(Tournament t, boolean breaksToo) {
        TournamentSettings settings = t.settings;
        List<ArenaManager.Arena> candidates = new ArrayList<>();
        List<ArenaManager.Arena> resting = new ArrayList<>();
        Map<String, Break> breaks = breaks();
        for (ArenaManager.Arena arena : ArenaManager.listArenas()) {
            if (ArenaManager.isActive(arena.name) || RESERVED.containsKey(arena.name) || !ArenaManager.isReadyFor(arena, 1)) continue;
            if (!t.rentedArenas.isEmpty()) {
                // A tournament that rents arenas plays only on its own.
                if (!t.rentedArenas.contains(arena.name)) continue;
            } else {
                if (settings.arenas != null && !settings.arenas.isEmpty() && !settings.arenas.contains(arena.name)) continue;
                Tournament renter = TournamentManager.rentedBy(arena.name);
                if (renter != null && renter != t) continue;
            }
            if (breaks.containsKey(arena.name)) {
                resting.add(arena);
            } else {
                candidates.add(arena);
            }
        }
        if (!candidates.isEmpty()) return candidates.get(0);
        return breaksToo && !resting.isEmpty() ? resting.get(0) : null;
    }

    // ---- ready check ----

    /**
     * Opens the ready check for a series that passed the checks (or was forced) and reserves its arena. A staff start
     * may take an arena that is resting: that cancels its break (spec §4). False when no arena is free.
     */
    static boolean startReadyCheck(MinecraftServer server, Tournament t, Series s, boolean manual) {
        ArenaManager.Arena arena = freeArena(t, manual);
        if (arena == null) return false;
        BREAKS.remove(arena.name);
        Ready ready = new Ready(t.id, s.id, System.currentTimeMillis() + Math.max(10, t.settings.readySeconds) * 1000L, arena.name);
        RESERVED.put(arena.name, ready.key);
        CHECKS.put(ready.key, ready);
        s.status = Series.Status.CONFIRMING;
        for (int side : new int[]{Series.SIDE_A, Series.SIDE_B}) {
            ServerPlayer p = server.getPlayerList().getPlayer(s.player(side));
            if (p != null) showReady(p, t, s, ready);
        }
        return true;
    }

    private static void showReady(ServerPlayer player, Tournament t, Series s, Ready ready) {
        int seconds = (int) Math.max(1, (ready.deadline - System.currentTimeMillis() + 999) / 1000);
        String opponent = t.nameOf(s.player(Series.other(s.sideOf(player.getUUID()))));
        player.sendSystemMessage(tr("ready.prompt", s.id, opponent, seconds).withStyle(ChatFormatting.GOLD));
        MutableComponent accept = tr("ready.accept").withStyle(style -> style.withColor(ChatFormatting.GREEN).withBold(true)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/duel tournament ready accept")));
        MutableComponent decline = tr("ready.decline").withStyle(style -> style.withColor(ChatFormatting.RED)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/duel tournament ready decline")));
        player.sendSystemMessage(Component.empty().append(accept).append("  ").append(decline)
                .append("  ").append(tr("ready.warning").withStyle(ChatFormatting.GRAY)));
        EdenBridge.showPrompt(player, ACCEPT, tr("ready.accept_title"), tr("ready.subtitle", opponent, seconds), false);
        EdenBridge.showPrompt(player, DECLINE, tr("ready.decline_title"), null, true);
    }

    private static void hidePrompts(MinecraftServer server, Series s) {
        for (UUID id : new UUID[]{s.a, s.b}) {
            ServerPlayer p = id == null ? null : server.getPlayerList().getPlayer(id);
            if (p != null) {
                EdenBridge.hidePrompt(p, ACCEPT);
                EdenBridge.hidePrompt(p, DECLINE);
            }
        }
    }

    /** The player answered their ready check ({@code /duel tournament ready accept|decline} or a prompt). */
    public static TournamentManager.Result respond(ServerPlayer player, boolean accept) {
        UUID id = player.getUUID();
        for (Ready ready : CHECKS.values()) {
            Tournament t = TournamentManager.get(ready.tournamentId);
            Series s = t == null || t.bracket == null ? null : t.bracket.find(ready.seriesId);
            if (s == null || !s.has(id)) continue;
            if (ready.accepted.contains(id) || ready.declined.contains(id)) {
                return TournamentManager.Result.fail(tr("ready.already"));
            }
            if (accept) {
                Component refusal = guard(player);
                if (refusal != null) {
                    return TournamentManager.Result.fail(refusal);
                }
                ready.accepted.add(id);
                EdenBridge.hidePrompt(player, ACCEPT);
                EdenBridge.hidePrompt(player, DECLINE);
                return TournamentManager.Result.ok(tr("ready.accepted"));
            }
            ready.declined.add(id);
            EdenBridge.hidePrompt(player, ACCEPT);
            EdenBridge.hidePrompt(player, DECLINE);
            return TournamentManager.Result.ok(tr("ready.declined"));
        }
        return TournamentManager.Result.fail(tr("ready.none"));
    }

    /**
     * Spec §5's pre-capture guard: not while dead, falling, in lava or fire, or just hit by a player. Null = fine.
     * The player can answer again inside the ready window.
     */
    @Nullable
    private static Component guard(ServerPlayer player) {
        if (player.isDeadOrDying()) return tr("guard.dead");
        if (!player.onGround() && player.fallDistance > 3f && !player.getAbilities().flying) return tr("guard.falling");
        if (player.isInLava() || player.isOnFire()) return tr("guard.lava");
        if (player.getLastHurtByMob() instanceof Player
                && player.tickCount - player.getLastHurtByMobTimestamp() < 200) return tr("guard.combat");
        return null;
    }

    private static void tick(MinecraftServer server) {
        long now = System.currentTimeMillis();
        autoStart(server);
        for (Ready ready : new ArrayList<>(CHECKS.values())) {
            Tournament t = TournamentManager.get(ready.tournamentId);
            Series s = t == null || t.bracket == null ? null : t.bracket.find(ready.seriesId);
            if (s == null || t.state.isOver() || s.status != Series.Status.CONFIRMING) {
                remove(ready.key);
                continue;
            }
            boolean bothAnswered = ready.accepted.size() + ready.declined.size() >= 2;
            if (ready.accepted.contains(s.a) && ready.accepted.contains(s.b)) {
                launch(server, t, s, ready);
            } else if (bothAnswered || now >= ready.deadline) {
                remove(ready.key);
                hidePrompts(server, s);
                TournamentManager.onReadyCheckFailed(server, t, s, ready.accepted.contains(s.a), ready.accepted.contains(s.b));
            }
        }
    }

    private static void launch(MinecraftServer server, Tournament t, Series s, Ready ready) {
        ServerPlayer a = server.getPlayerList().getPlayer(s.a);
        ServerPlayer b = server.getPlayerList().getPlayer(s.b);
        if (a == null || b == null || DuelManager.isInDuel(a) || DuelManager.isInDuel(b)) {
            // Left or got pulled into something after accepting: whoever is still available goes on.
            remove(ready.key);
            hidePrompts(server, s);
            boolean okA = a != null && !DuelManager.isInDuel(a);
            boolean okB = b != null && !DuelManager.isInDuel(b);
            TournamentManager.onReadyCheckFailed(server, t, s, okA, okB);
            return;
        }
        // The reserved arena; if a plain duel took it meanwhile, any other free one.
        ArenaManager.Arena arena = ArenaManager.getArena(ready.arena);
        if (arena == null || ArenaManager.isActive(arena.name)) {
            RESERVED.remove(ready.arena, ready.key);
            arena = freeArena(t, true);
        }
        List<ArenaManager.SpawnPoint> spawnA = arena == null ? List.of() : ArenaManager.pickSpawns(arena, 1, 1);
        List<ArenaManager.SpawnPoint> spawnB = arena == null ? List.of() : ArenaManager.pickSpawns(arena, 2, 1);
        if (arena == null || spawnA.isEmpty() || spawnB.isEmpty()) {
            if (!ready.waitingForArena) {
                ready.waitingForArena = true;
                a.sendSystemMessage(tr("ready.waiting_arena").withStyle(ChatFormatting.YELLOW));
                b.sendSystemMessage(tr("ready.waiting_arena").withStyle(ChatFormatting.YELLOW));
            }
            return;
        }
        remove(ready.key);
        hidePrompts(server, s);
        BREAKS.remove(arena.name);
        ArenaManager.markActive(arena.name);
        for (ServerPlayer p : List.of(a, b)) {
            TournamentSpectate.stopFor(server, p); // watching another match: back to their spot first
            p.closeContainer();
            p.stopRiding();
        }
        TournamentRound run = new TournamentRound(t.id, s.id, t.settings.copy(), s.a, s.b);
        s.status = Series.Status.IN_PROGRESS;
        s.arena = arena.name;
        s.scoreA = 0;
        s.scoreB = 0;
        s.rounds.clear();
        TournamentManager.saveNow(t);
        if (!DuelManager.startTournamentDuel(a, b, arena, spawnA.get(0), spawnB.get(0), run)) {
            ArenaManager.markInactive(arena.name);
            s.status = Series.Status.PENDING;
            s.arena = "";
            TournamentManager.saveNow(t);
            DuelsLdMod.LOGGER.warn("[Duels] Tournament {} {}: the duel didn't start.", t.id, s.id);
            return;
        }
        server.getPlayerList().broadcastSystemMessage(tr("announce.started", TournamentManager.matchLabel(t, s), t.nameOf(s.a),
                        t.nameOf(s.b), arena.name)
                .withStyle(ChatFormatting.YELLOW).append(" ").append(TournamentSpectate.watchButton(t, s)), false);
    }

    // ---- Auto-Mode (spec §4) ----

    /** Series of this tournament confirming or in the arena. */
    private static int activeCount(Tournament t) {
        int n = 0;
        for (List<Series> round : t.bracket.roundsWithThird()) {
            for (Series s : round) {
                if (s.status == Series.Status.CONFIRMING || s.status == Series.Status.IN_PROGRESS
                        || s.status == Series.Status.PICKING) n++;
            }
        }
        return n;
    }

    /** The next pairing Auto-Mode would start: ready, lowest round first, both players not busy elsewhere. */
    @Nullable
    static Series nextAuto(MinecraftServer server, Tournament t) {
        for (Series s : t.bracket.ready()) {
            String key = SeriesKey.of(t, s);
            if (CHECKS.containsKey(key)) continue;
            boolean free = true;
            for (UUID id : new UUID[]{s.a, s.b}) {
                ServerPlayer p = server.getPlayerList().getPlayer(id);
                // Busy anywhere, also in another tournament's ready check (one player never gets two pairings).
                // Watching another match doesn't count: they are taken out when their own starts.
                if (p != null && (DuelManager.isInDuel(p) || TournamentSpectate.busyElsewhere(id) || isInCheck(id, key))) {
                    free = false;
                }
            }
            if (free) return s;
        }
        return null;
    }

    /**
     * Starts ready checks for every tournament in Auto-Mode and running, up to {@code activeArenas} series each, on
     * arenas that aren't resting or reserved. Runs on the server whether staff are online or not.
     */
    private static void autoStart(MinecraftServer server) {
        for (Tournament t : TournamentManager.open()) {
            if (t.bracket == null || t.state != Tournament.State.RUNNING
                    || t.settings.launchMode != TournamentSettings.LaunchMode.AUTO) continue;
            autoStart(server, t);
        }
    }

    private static void autoStart(MinecraftServer server, Tournament t) {
        int active = activeCount(t);
        while (active < Math.max(1, t.settings.activeArenas)) {
            Series next = nextAuto(server, t);
            if (next == null || freeArena(t, false) == null) return;
            if (!startReadyCheck(server, t, next, false)) return;
            TournamentManager.saveNow(t);
            server.getPlayerList().broadcastSystemMessage(Component.translatable("duels_ld.tournament.auto.started",
                    TournamentManager.matchLabel(t, next), t.nameOf(next.a), t.nameOf(next.b)).withStyle(ChatFormatting.YELLOW), false);
            active++;
        }
    }

    /** A series ended with a result: in Auto-Mode its arena rests for {@code breakSeconds}, and the next pairing is named. */
    static void onSeriesFinished(MinecraftServer server, Tournament t, Series s) {
        if (t.settings.launchMode != TournamentSettings.LaunchMode.AUTO || s.arena == null || s.arena.isEmpty()
                || t.state.isOver()) return;
        int seconds = Math.max(0, t.settings.breakSeconds);
        Series next = nextAuto(server, t);
        BREAKS.put(s.arena, new Break(t.id, System.currentTimeMillis() + seconds * 1000L, next == null ? "" : next.id));
        if (next != null && seconds > 0) {
            server.getPlayerList().broadcastSystemMessage(Component.translatable("duels_ld.tournament.auto.break",
                    seconds, TournamentManager.matchLabel(t, next), t.nameOf(next.a), t.nameOf(next.b)).withStyle(ChatFormatting.AQUA), false);
        }
    }

    /** Drops a series' ready check, if any (staff action). True when there was one. */
    static boolean dropCheck(MinecraftServer server, Tournament t, Series s) {
        Ready r = remove(SeriesKey.of(t, s));
        if (r != null) {
            hidePrompts(server, s);
            return true;
        }
        return false;
    }

    /** The player logged in during their ready check: show it again. */
    static void onJoin(ServerPlayer player) {
        for (Ready ready : CHECKS.values()) {
            Tournament t = TournamentManager.get(ready.tournamentId);
            Series s = t == null || t.bracket == null ? null : t.bracket.find(ready.seriesId);
            if (s != null && s.has(player.getUUID()) && !ready.accepted.contains(player.getUUID())
                    && !ready.declined.contains(player.getUUID())) {
                showReady(player, t, s, ready);
            }
        }
    }
}
