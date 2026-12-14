package net.ledok.duels_ld.tournament;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.ledok.duels_ld.DuelsLdMod;
import net.ledok.duels_ld.integration.EdenBridge;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Place rewards by Eden mail (LeDok 2026-12-13: coins plus items set in the panel). At the finish every placed player
 * whose place has coins or items gets one reward mail, online or not. When Eden's mail can't send (no Eden, no
 * Economy, id -1) the reward stays pending (id -2, Eden 1.3.170 PARTIAL: some parts arrived → counted as mailed,
 * staff-log line, never resent): retried at the player's login and every 5 minutes while they are online,
 * with one console + staff-log warning. Reward commands are separate and keep their own tracking.
 */
final class TournamentMail {
    /** Every 5 minutes. */
    private static final int RETRY_TICKS = 6000;
    /** A send with no answer for this long is treated as lost (may be tried again). */
    private static final long IN_FLIGHT_MS = 10 * 60_000L;
    /** "tournament/player" → when its send started: never two sends at once. */
    private static final Map<String, Long> IN_FLIGHT = new HashMap<>();
    /** "tournament/player" already warned about this run. */
    private static final Set<String> WARNED = new HashSet<>();

    private TournamentMail() {
    }

    static void init() {
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (server.getTickCount() % RETRY_TICKS == 0) retryOnline(server);
        });
    }

    static void clear() {
        IN_FLIGHT.clear();
        WARNED.clear();
    }

    private static String key(Tournament t, UUID player) {
        return t.id + "/" + player;
    }

    /** At the finish: every pending reward, online or not (mail reaches offline players too). */
    static void deliver(MinecraftServer server, Tournament t) {
        for (RewardMail.Due d : RewardMail.pending(t)) send(server, t, d);
    }

    /** Login (a few seconds after joining): the player's pending rewards. */
    static void onLogin(MinecraftServer server, ServerPlayer player) {
        for (Tournament t : TournamentManager.all()) {
            for (RewardMail.Due d : RewardMail.pending(t)) {
                if (d.player().equals(player.getUUID())) send(server, t, d);
            }
        }
    }

    private static void retryOnline(MinecraftServer server) {
        for (Tournament t : TournamentManager.all()) {
            for (RewardMail.Due d : RewardMail.pending(t)) {
                if (server.getPlayerList().getPlayer(d.player()) != null) send(server, t, d);
            }
        }
    }

    private static void send(MinecraftServer server, Tournament t, RewardMail.Due d) {
        String key = key(t, d.player());
        long now = System.currentTimeMillis();
        Long started = IN_FLIGHT.get(key);
        if (started != null && now - started < IN_FLIGHT_MS) return;
        if (!EdenBridge.mailAvailable()) {
            warn(server, t, d, "Eden mail isn't available (no Eden 1.3.165+ or Economy_LD)");
            return;
        }
        int place = d.place();
        List<ItemStack> items = RewardItems.decodeAll(t.settings.rewardItems(place), server.registryAccess(),
                "Tournament " + t.id + " place " + place);
        long coins = Math.max(0, t.settings.rewardCoins(place));
        if (items.isEmpty() && coins == 0) return; // only unreadable items: nothing to send
        String record = t.bracket == null ? "0–0" : Placings.record(t.bracket, d.player()).toString();
        IN_FLIGHT.put(key, now);
        String tournamentId = t.id;
        UUID player = d.player();
        EdenBridge.sendRewardMail(player, t.displayName(), "duels_ld.tournament.mail.title", "duels_ld.tournament.mail.body",
                List.of(t.displayName(), String.valueOf(place), record), items, coins, 0,
                "duels_ld:tournament " + t.id + " place " + place)
            .whenComplete((id, error) -> server.execute(() -> {
                IN_FLIGHT.remove(key);
                Tournament current = TournamentManager.get(tournamentId);
                if (current == null) return;
                if (error == null && id != null && id > 0) {
                    onSent(server, current, player, place, id);
                } else if (error == null && id != null && id == EdenBridge.MAIL_PARTIAL) {
                    onPartial(server, current, player, place);
                } else {
                    warn(server, current, new RewardMail.Due(player, place), error != null ? error.toString() : "mail id -1");
                }
            }));
    }

    private static void onSent(MinecraftServer server, Tournament t, UUID player, int place, long mailId) {
        if (!RewardMail.markMailed(t, player)) return;
        WARNED.remove(key(t, player));
        TournamentManager.saveNow(t);
        DuelsLdMod.LOGGER.info("[Duels] Tournament {} place {} reward mailed to {} (mail {}).", t.id, place, t.nameOf(player), mailId);
        ServerPlayer online = server.getPlayerList().getPlayer(player);
        if (online != null) {
            online.sendSystemMessage(Component.translatable("duels_ld.tournament.mail.sent." + Math.min(4, Math.max(1, place)),
                    t.displayName()).withStyle(ChatFormatting.GREEN));
        }
    }

    /**
     * Eden 1.3.170: some parts of the reward arrived, a later one failed (Eden logs which). Counted as mailed so the
     * parts that arrived are never sent twice; staff finish the rest by hand from the staff-log line.
     */
    private static void onPartial(MinecraftServer server, Tournament t, UUID player, int place) {
        if (!RewardMail.markMailed(t, player)) return;
        WARNED.remove(key(t, player));
        TournamentManager.saveNow(t);
        String detail = t.id + " place " + place + " reward for " + t.nameOf(player)
                + " was only partly delivered; Eden's console log lists the missing parts; not retried, send the rest by hand";
        DuelsLdMod.LOGGER.warn("[Duels] Tournament {}", detail);
        EdenBridge.staffAudit(server, null, "tournament.mail_partial", player, detail);
        ServerPlayer online = server.getPlayerList().getPlayer(player);
        if (online != null) {
            online.sendSystemMessage(Component.translatable("duels_ld.tournament.mail.partial", t.displayName())
                    .withStyle(ChatFormatting.YELLOW));
        }
    }

    /** One console and staff-log line per reward per server run; it stays pending. */
    private static void warn(MinecraftServer server, Tournament t, RewardMail.Due d, String why) {
        if (!WARNED.add(key(t, d.player()))) return;
        String detail = t.id + " place " + d.place() + " reward for " + t.nameOf(d.player()) + " is pending: " + why
                + "; retried at login and every 5 min while online";
        DuelsLdMod.LOGGER.warn("[Duels] Tournament {}", detail);
        EdenBridge.staffAudit(server, null, "tournament.mail_pending", d.player(), detail);
    }
}
