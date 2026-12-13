package net.ledok.duels_ld.manager;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.ledok.duels_ld.DuelsLdMod;
import net.ledok.duels_ld.api.DuelsApi;
import net.ledok.duels_ld.integration.ArenasBridge;
import net.ledok.duels_ld.integration.EdenBridge;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.BossEvent;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Ranked duels on rental builds (LeDok 2026-11-09, 2026-11-18): every ranked fighter, 1v1 and 2v2, fights with a
 * preset class loadout at one fixed level instead of their own gear, so the ladder measures skill and the results
 * give clean class balance data. Casual and wager duels keep the player's own gear.
 *
 * <p>After the teleport into the arena the match starts with a pick phase instead of the countdown: everyone is
 * frozen and silenced as in the countdown, and Eden's rental picker opens. The phase ends when everyone picked or the
 * time is up; whoever didn't pick gets the preset recommended for their skill-tree class. Then Eden lends each fighter
 * their pick (their own items are put aside) and the usual countdown runs. Every end of the match gives the items
 * back, offline players at their next login (Eden). If a loadout can't be lent, the match is cancelled without a
 * result.
 *
 * <p>Without Eden's rental (no Eden_LD 1.3.120+, no presets at the level, or {@code rankedRental.enabled} off), ranked
 * fights use the player's own gear as before. Server thread.
 */
public final class RankedRental {

    public enum Phase { WAITING, READY, FAILED }

    private RankedRental() {
    }

    private static MatchmakingConfigManager.RankedRentalConfig config() {
        return MatchmakingConfigManager.getConfig().rankedRental;
    }

    /**
     * Starts the pick phase of a ranked match that was just set up in its arena. False when the match fights with
     * the players' own gear (rental off or unavailable); the countdown then runs as before.
     */
    static boolean startPickPhase(MinecraftServer server, ActiveMatch match, List<UUID> fighters) {
        MatchmakingConfigManager.RankedRentalConfig cfg = config();
        if (cfg == null || !cfg.enabled) {
            return false;
        }
        if (!EdenBridge.rentalAvailable()) {
            DuelsLdMod.LOGGER.warn("[Duels] Ranked match with own gear: Eden_LD 1.3.120+ (rental builds) isn't installed.");
            return false;
        }
        if (EdenBridge.rentalPresets(cfg.level).isEmpty()) {
            DuelsLdMod.LOGGER.warn("[Duels] Ranked match with own gear: no rental presets at level {}.", cfg.level);
            return false;
        }
        match.setRentalSession("duels:" + match.getMatchId());
        match.setPickEndsAt(System.currentTimeMillis() + Math.max(5, cfg.pickSeconds) * 1000L);
        match.getBossBar().setColor(BossEvent.BossBarColor.YELLOW);
        for (UUID id : fighters) {
            ServerPlayer player = server.getPlayerList().getPlayer(id);
            if (player != null) {
                player.sendSystemMessage(Component.translatable("duels_ld.rental.pick_start", cfg.level, Math.max(5, cfg.pickSeconds))
                    .withStyle(ChatFormatting.GOLD));
                openPicker(player, match);
            }
        }
        return true;
    }

    /** Opens (or reopens) the player's picker while their match is in its pick phase. */
    static boolean openPicker(ServerPlayer player, ActiveMatch match) {
        long remaining = match.getPickEndsAt() - System.currentTimeMillis();
        if (!match.isPickPhase() || remaining <= 0) {
            return false;
        }
        UUID id = player.getUUID();
        String kit = match.getRentalKit(id);
        EdenBridge.Pick current = kit == null ? null : new EdenBridge.Pick(kit, match.getRentalSpells(id));
        boolean opened = EdenBridge.openRentalPicker(player, config().level,
            Component.translatable("duels_ld.rental.picker_title"),
            Component.translatable("duels_ld.rental.picker_hint"),
            current, remaining,
            pick -> onPick(player.server, match, id, pick),
            () -> onClosed(player.server, match, id));
        if (!opened) {
            player.sendSystemMessage(Component.translatable("duels_ld.rental.picker_failed").withStyle(ChatFormatting.RED));
        }
        return opened;
    }

    /** {@code /duel pick}: reopens the picker. False when the player has no pick phase running. */
    public static boolean reopen(ServerPlayer player) {
        ActiveMatch match = DuelManager.getMatch(player);
        if (match instanceof ActiveDuel duel && duel.isTournament()) {
            return TournamentRounds.reopenPicker(player, duel);
        }
        return match != null && openPicker(player, match);
    }

    private static void onPick(MinecraftServer server, ActiveMatch match, UUID id, EdenBridge.Pick pick) {
        if (!match.isPickPhase()) {
            return;
        }
        match.setRentalPick(id, pick.kitId(), pick.spells());
        ServerPlayer player = server.getPlayerList().getPlayer(id);
        if (player != null) {
            player.sendSystemMessage(Component.translatable("duels_ld.rental.picked", className(pick.kitId()))
                .withStyle(ChatFormatting.GREEN));
        }
    }

    private static void onClosed(MinecraftServer server, ActiveMatch match, UUID id) {
        ServerPlayer player = server.getPlayerList().getPlayer(id);
        if (player == null || !match.isPickPhase() || match.getRentalKit(id) != null) {
            return;
        }
        player.sendSystemMessage(Component.translatable("duels_ld.rental.closed_unpicked",
                Component.translatable("duels_ld.rental.reopen").withStyle(style -> style
                    .withColor(ChatFormatting.AQUA).withUnderlined(true)
                    .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/duel pick"))
                    .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("/duel pick")))))
            .withStyle(ChatFormatting.YELLOW));
    }

    /**
     * One tick of the pick phase, with every fighter in {@code fighters} online. WAITING while someone may still
     * pick; READY once everyone has their loadout (the countdown follows); FAILED when a loadout couldn't be lent
     * (cancel the match; nobody rents any more).
     */
    static Phase tick(MinecraftServer server, ActiveMatch match, List<UUID> fighters, long now) {
        boolean allPicked = fighters.stream().allMatch(id -> match.getRentalKit(id) != null);
        long remaining = match.getPickEndsAt() - now;
        if (!allPicked && remaining > 0) {
            int seconds = (int) ((remaining + 999) / 1000);
            Component name = Component.translatable("duels_ld.rental.boss_pick", seconds);
            if (!name.equals(match.getBossBar().getName())) {
                match.getBossBar().setName(name);
                int total = Math.max(5, config().pickSeconds);
                match.getBossBar().setProgress(Math.max(0f, Math.min(1f, seconds / (float) total)));
            }
            return Phase.WAITING;
        }
        return lend(server, match, fighters);
    }

    private static Phase lend(MinecraftServer server, ActiveMatch match, List<UUID> fighters) {
        match.setPickEndsAt(0L);
        int level = config().level;
        List<ServerPlayer> lent = new ArrayList<>();
        for (UUID id : fighters) {
            ServerPlayer player = server.getPlayerList().getPlayer(id);
            if (player == null) {
                continue;
            }
            EdenBridge.closeRentalPicker(player);
            String kit = match.getRentalKit(id);
            boolean auto = kit == null;
            EdenBridge.Pick pick = auto ? EdenBridge.recommendedRental(player, level)
                : new EdenBridge.Pick(kit, match.getRentalSpells(id));
            if (pick == null || !EdenBridge.beginRental(player, match.getRentalSession(), pick)) {
                DuelsLdMod.LOGGER.warn("[Duels] Ranked rental: couldn't lend {} to {}; the match is cancelled.",
                    pick == null ? "a preset (none at level " + level + ")" : pick.kitId(), player.getGameProfile().getName());
                for (ServerPlayer other : lent) {
                    EdenBridge.endRental(server, other.getUUID());
                    match.setLentKit(other.getUUID(), "");
                }
                return Phase.FAILED;
            }
            match.setRentalPick(id, pick.kitId(), pick.spells());
            match.setLentKit(id, pick.kitId());
            lent.add(player);
            // The loadout's armor changes max health: start the fight at full health again.
            player.setHealth(player.getMaxHealth());
            match.setLastHealth(id, player.getHealth());
            player.sendSystemMessage(Component.translatable(auto ? "duels_ld.rental.auto" : "duels_ld.rental.lent",
                className(pick.kitId())).withStyle(ChatFormatting.GREEN));
            DuelsLdMod.LOGGER.info("[Duels] Ranked rental: {} fights as {} {}{}", player.getGameProfile().getName(),
                pick.kitId(), pick.spells(), auto ? " (not picked: recommended)" : "");
        }
        match.getBossBar().setColor(BossEvent.BossBarColor.RED);
        return Phase.READY;
    }

    /**
     * Ends the rentals of a finished (or cancelled) match: closes open pickers and gives every fighter's own items
     * back, offline fighters at their next login. Call before restoring the players.
     */
    static void endRentals(MinecraftServer server, ActiveMatch match, List<UUID> fighters) {
        if (match.getRentalSession() == null) {
            return;
        }
        match.setPickEndsAt(0L);
        for (UUID id : fighters) {
            EdenBridge.closeRentalPicker(server.getPlayerList().getPlayer(id));
            if (!match.getLentKit(id).isEmpty()) {
                EdenBridge.endRental(server, id);
            }
        }
    }

    /** Whether this match lent rental builds (so it belongs in the balance log). */
    static boolean rented(ActiveMatch match, List<UUID> fighters) {
        return match.getRentalSession() != null && fighters.stream().anyMatch(id -> !match.getLentKit(id).isEmpty());
    }

    private static Component className(String kitId) {
        String cls = EdenBridge.rentalClass(kitId);
        String preset = kitId.substring(kitId.lastIndexOf('/') + 1);
        return Component.literal(cls.isEmpty() ? preset : preset.equals(cls) ? cls : cls + " (" + preset + ")");
    }

    // ── balance log ─────────────────────────────────────────────────────────

    /**
     * Appends one line per rental match to {@code <world>/duels_ld/rental_results.jsonl}: mode, result, duration, and
     * per fighter the kit, class, level, spells and damage dealt/taken, for win rates per class pair.
     *
     * @param side1 the winners (team 1 on a draw or cancel)
     * @param result "win", "draw" or "cancelled"
     */
    static void logResult(MinecraftServer server, ActiveMatch match, DuelsApi.Mode mode, List<UUID> side1,
                          List<UUID> side2, String result, long durationMs) {
        List<UUID> all = new ArrayList<>(side1);
        all.addAll(side2);
        if (!rented(match, all)) {
            return;
        }
        JsonObject line = new JsonObject();
        line.addProperty("time", System.currentTimeMillis());
        line.addProperty("session", match.getRentalSession());
        line.addProperty("mode", mode.name());
        line.addProperty("arena", match.getArenaName());
        line.addProperty("result", result);
        line.addProperty("duration_ms", durationMs);
        line.addProperty("combat_log", match.getCombatRecord());
        JsonArray sides = new JsonArray();
        for (List<UUID> side : List.of(side1, side2)) {
            JsonArray fighters = new JsonArray();
            for (UUID id : side) {
                JsonObject f = new JsonObject();
                f.addProperty("uuid", id.toString());
                f.addProperty("name", name(server, id));
                String kit = match.getLentKit(id);
                f.addProperty("kit", kit);
                f.addProperty("class", kit.isEmpty() ? "" : EdenBridge.rentalClass(kit));
                f.addProperty("level", kit.isEmpty() ? -1 : EdenBridge.rentalLevel(kit));
                JsonArray spells = new JsonArray();
                match.getRentalSpells(id).forEach(spells::add);
                f.add("spells", spells);
                // Arenas' combat log counts what was really applied (and heals, kills); Duels' own tracker is the
                // fallback without Arenas.
                ArenasBridge.Summary summary = match.getCombatSummaries().get(id);
                f.addProperty("damage_dealt", round1(summary != null ? summary.dealt() : match.getDamageDealt(id)));
                f.addProperty("damage_taken", round1(summary != null ? summary.taken() : match.getDamageTaken(id)));
                if (summary != null) {
                    f.addProperty("healed", round1(summary.healed()));
                    f.addProperty("top_hit", round1(summary.topHit()));
                    f.addProperty("kills", summary.kills());
                    f.addProperty("deaths", summary.deaths());
                    f.addProperty("assists", summary.assists());
                    f.addProperty("blocked", round1(summary.blocked()));
                    f.addProperty("best_minute", round1(summary.bestMinute()));
                }
                fighters.add(f);
            }
            sides.add(fighters);
        }
        line.add("sides", sides);
        Path file = server.getWorldPath(LevelResource.ROOT).resolve("duels_ld").resolve("rental_results.jsonl");
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, line + "\n", StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            DuelsLdMod.LOGGER.warn("[Duels] Couldn't write the rental results log", e);
        }
    }

    private static float round1(float value) {
        return Math.round(value * 10f) / 10f;
    }

    private static String name(MinecraftServer server, UUID id) {
        ServerPlayer online = server.getPlayerList().getPlayer(id);
        return online != null ? online.getGameProfile().getName()
            : server.getProfileCache().get(id).map(profile -> profile.getName()).orElse(id.toString().substring(0, 8));
    }
}
