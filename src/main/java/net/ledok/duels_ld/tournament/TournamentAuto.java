package net.ledok.duels_ld.tournament;

import net.ledok.duels_ld.DuelsLdMod;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Scheduled tournaments (LeDok 2026-12-13): opens registration from {@link TournamentSchedule}, and at the start time
 * draws the bracket when at least {@code minPlayers} registered players are online. Too few: postponed 15 min once,
 * then cancelled and the registered players are told.
 */
final class TournamentAuto {
    static final long POSTPONE_MS = 15 * 60_000L;

    private TournamentAuto() {
    }

    /** Every 5 s on the server thread. */
    static void tick(MinecraftServer server) {
        long now = System.currentTimeMillis();
        Tournament active = TournamentManager.active();
        if (active != null && active.startsAt > 0 && active.state == Tournament.State.REGISTRATION && now >= active.startsAt) {
            startOrPostpone(server, active);
            return;
        }
        if (active != null) return;
        for (TournamentSchedule.Occurrence o : TournamentSchedule.upcoming(now)) {
            if (now < o.opensAt() || alreadyMade(o)) continue;
            openScheduled(server, o);
            return;
        }
    }

    /** A tournament for this occurrence was made before (also one that was cancelled): don't make it again. */
    private static boolean alreadyMade(TournamentSchedule.Occurrence o) {
        for (Tournament t : TournamentManager.all()) {
            if (o.entry().id().equals(t.scheduleId) && t.scheduledFor == o.startsAt()) {
                return true;
            }
        }
        return false;
    }

    private static void openScheduled(MinecraftServer server, TournamentSchedule.Occurrence o) {
        TournamentSettings settings = TournamentSchedule.settingsOf(o.entry());
        if (settings == null) return;
        TournamentManager.Result created = TournamentManager.create(null, o.entry().name());
        Tournament t = TournamentManager.active();
        if (!created.ok() || t == null) {
            DuelsLdMod.LOGGER.warn("[Duels] Scheduled tournament '{}' not created: {}", o.entry().id(), created.message().getString());
            return;
        }
        t.settings = settings;
        t.scheduleId = o.entry().id();
        t.startsAt = o.startsAt();
        t.scheduledFor = o.startsAt();
        TournamentManager.saveNow(t);
        TournamentManager.Result opened = TournamentManager.open(server);
        DuelsLdMod.LOGGER.info("[Duels] Scheduled tournament '{}' ({}) opened: {}", o.entry().id(), t.id, opened.message().getString());
        if (!opened.ok()) {
            TournamentManager.cancel(server);
        }
    }

    private static void startOrPostpone(MinecraftServer server, Tournament t) {
        List<UUID> online = new ArrayList<>();
        List<UUID> offline = new ArrayList<>();
        for (Tournament.Entrant e : t.entrants) {
            (server.getPlayerList().getPlayer(e.id) != null ? online : offline).add(e.id);
        }
        int needed = Math.max(2, t.settings.minPlayers);
        if (online.size() >= needed) {
            // Offline entrants couldn't play their first match: they're taken out before the draw.
            if (!offline.isEmpty()) {
                t.entrants.removeIf(e -> offline.contains(e.id));
                DuelsLdMod.LOGGER.info("[Duels] Tournament {}: {} offline entrant(s) left out of the draw.", t.id, offline.size());
            }
            t.startsAt = 0;
            TournamentManager.saveNow(t);
            TournamentManager.Result closed = TournamentManager.close(server);
            DuelsLdMod.LOGGER.info("[Duels] Scheduled tournament {} started: {}", t.id, closed.message().getString());
            return;
        }
        if (!t.postponed) {
            t.postponed = true;
            t.startsAt = System.currentTimeMillis() + POSTPONE_MS;
            TournamentManager.saveNow(t);
            server.getPlayerList().broadcastSystemMessage(Component.translatable("duels_ld.tournament.auto.postponed",
                    t.displayName(), online.size(), needed, POSTPONE_MS / 60_000L).withStyle(ChatFormatting.YELLOW), false);
            return;
        }
        List<UUID> registered = new ArrayList<>(online);
        TournamentManager.cancel(server);
        Component line = Component.translatable("duels_ld.tournament.auto.cancelled_few", t.displayName(), online.size(), needed)
                .withStyle(ChatFormatting.RED);
        for (UUID id : registered) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p != null) p.sendSystemMessage(line);
        }
        TournamentManager.noteCancelledForFew(t, offline);
    }
}
