package net.ledok.duels_ld.manager;

import net.ledok.duels_ld.DuelsLdMod;
import net.ledok.duels_ld.api.DuelsApi;
import net.ledok.duels_ld.integration.ArenasBridge;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Records duel fights in Arenas_LD's combat log ({@link ArenasBridge}; LeDok 2026-11-18). Recording starts when the
 * countdown ends (after the ranked rental pick and lend) and stops when the match ends, before anyone is restored, so
 * the restore itself never shows up as gear swaps or heals. A cancelled match or a server stop stores nothing.
 *
 * <p>After the end every fighter gets a clickable "Fight details" line ({@code /duel log <record>}); the record id is
 * also kept in {@link DuelsApi.MatchRecord#combatLog()} so match history can open it. Without Arenas (or with
 * {@code combatLog.enabled} off) all of this does nothing.
 */
public final class DuelCombatLog {
    private DuelCombatLog() {
    }

    private static MatchmakingConfigManager.CombatLogConfig config() {
        return MatchmakingConfigManager.getConfig().combatLog;
    }

    /** Whether this kind of match is recorded at all. */
    private static boolean records(ActiveMatch match) {
        MatchmakingConfigManager.CombatLogConfig cfg = config();
        if (cfg == null || !cfg.enabled || !ArenasBridge.isAvailable()) {
            return false;
        }
        if (match.isWager()) {
            return cfg.wager;
        }
        return match.isTournament() || match.isMatchmaking() || cfg.casual;
    }

    /** The fight begins: start recording every fighter still in it. */
    static void start(MinecraftServer server, ActiveMatch match, DuelsApi.Mode mode, List<UUID> fighters) {
        if (match.getCombatLog() != null || !records(match)) {
            return;
        }
        List<ArenasBridge.Fighter> list = new ArrayList<>(fighters.size());
        for (UUID id : fighters) {
            list.add(new ArenasBridge.Fighter(id, match.getTeamOf(id) == 2 ? "B" : "A", match.getLentKit(id)));
        }
        String kind = match.isWager() ? "wager" : match.isTournament() ? "tournament" : match.isMatchmaking() ? "ranked" : "casual";
        Component title = Component.translatable("duels_ld.combat_log.title." + kind,
            mode == DuelsApi.Mode.TWO_V_TWO ? "2v2" : "1v1");
        try {
            // A tournament series records each round on its own.
            String key = "duels:" + match.getMatchId() + (match.isTournament() ? ":" + match.getTournament().round
                + ":" + match.getTournament().records.size() : "");
            match.setCombatLog(ArenasBridge.start(server, key, title, list));
        } catch (RuntimeException e) {
            DuelsLdMod.LOGGER.warn("[Duels] Couldn't start the combat log for match {}", match.getMatchId(), e);
        }
    }

    /** A fighter reconnected within the grace. */
    static void rejoin(ActiveMatch match, ServerPlayer player) {
        try {
            ArenasBridge.rejoin(match.getCombatLog(), player);
        } catch (RuntimeException e) {
            DuelsLdMod.LOGGER.warn("[Duels] Couldn't rejoin {} to the combat log", player.getGameProfile().getName(), e);
        }
    }

    /** A fighter forfeited by staying offline while the match goes on (2v2). */
    static void remove(ActiveMatch match, UUID player) {
        try {
            ArenasBridge.remove(match.getCombatLog(), player);
        } catch (RuntimeException e) {
            DuelsLdMod.LOGGER.warn("[Duels] Couldn't mark {} out in the combat log", player, e);
        }
    }

    /**
     * The match ended with a result: store the record and keep its id and totals on the match.
     *
     * @param winningTeam 1 or 2, or 0 for a draw
     */
    static void end(MinecraftServer server, ActiveMatch match, int winningTeam) {
        Object handle = match.getCombatLog();
        if (handle == null) {
            return;
        }
        match.setCombatLog(null);
        try {
            ArenasBridge.Ended ended = ArenasBridge.end(server, handle, winningTeam == 1 ? "A" : winningTeam == 2 ? "B" : "draw");
            match.setCombatResult(ended.recordId(), ended.summaries());
        } catch (RuntimeException e) {
            DuelsLdMod.LOGGER.warn("[Duels] Couldn't store the combat log for match {}", match.getMatchId(), e);
        }
    }

    /** The match didn't count (cancelled, server stopping): stop recording, store nothing. */
    static void cancel(MinecraftServer server, ActiveMatch match) {
        Object handle = match.getCombatLog();
        if (handle == null) {
            return;
        }
        match.setCombatLog(null);
        try {
            ArenasBridge.cancel(server, handle);
        } catch (RuntimeException e) {
            DuelsLdMod.LOGGER.warn("[Duels] Couldn't cancel the combat log for match {}", match.getMatchId(), e);
        }
    }

    /**
     * Sends every online fighter the "Fight details" link. It goes out on the next tick, so it lands after the
     * win/loss and rating lines.
     */
    static void announce(MinecraftServer server, ActiveMatch match, List<UUID> fighters) {
        String record = match.getCombatRecord();
        if (record.isEmpty()) {
            return;
        }
        List<UUID> ids = List.copyOf(fighters);
        server.tell(new TickTask(server.getTickCount() + 1, () -> {
            for (UUID id : ids) {
                ServerPlayer player = server.getPlayerList().getPlayer(id);
                if (player != null) {
                    player.sendSystemMessage(detailsLink(record));
                }
            }
        }));
    }

    /** "[Fight details]", clicking it runs {@code /duel log <record>}. */
    public static Component detailsLink(String record) {
        return Component.translatable("duels_ld.combat_log.details").withStyle(style -> style
            .withColor(ChatFormatting.AQUA)
            .withUnderlined(true)
            .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/duel log " + record))
            .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                Component.translatable("duels_ld.combat_log.details_hover"))));
    }

    /** Opens a stored record for the viewer. Staff (permission level 2) may open anyone's. */
    public static boolean open(ServerPlayer viewer, String record) {
        try {
            return ArenasBridge.openDetails(viewer, record, viewer.hasPermissions(2));
        } catch (RuntimeException e) {
            DuelsLdMod.LOGGER.warn("[Duels] Couldn't open combat log {}", record, e);
            return false;
        }
    }
}
