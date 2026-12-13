package net.ledok.duels_ld.tournament;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.ledok.duels_ld.tournament.net.TournamentToastPayload;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Registration notices (LeDok 2026-12-13); the delayed login step also retries pending mail rewards
 * ({@link TournamentMail}) and tells players staff removed while they were offline (1.15.0). Notices: when
 * registration opens, 60/15/5 minutes before it ends, and a few seconds after login. Each is a chat line with [Join]
 * for that tournament plus a toast, and goes only to players who aren't in a tournament yet
 * ({@link TournamentManager#of}) and not blocked from that one ({@link KickRule}).
 */
final class TournamentNotices {
    /** About 5 s after joining (not inside the join event). */
    private static final int LOGIN_DELAY_TICKS = 100;
    /** Player → server tick when their login notice is due. */
    private static final Map<UUID, Integer> LOGIN = new HashMap<>();

    enum Kind { OPEN, REMINDER, LOGIN }

    private TournamentNotices() {
    }

    static void init() {
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (!LOGIN.isEmpty() && server.getTickCount() % 10 == 0) loginTick(server);
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> LOGIN.remove(handler.getPlayer().getUUID()));
    }

    static void clear() {
        LOGIN.clear();
    }

    static void queueLogin(ServerPlayer player) {
        LOGIN.put(player.getUUID(), player.server.getTickCount() + LOGIN_DELAY_TICKS);
    }

    private static void loginTick(MinecraftServer server) {
        int tick = server.getTickCount();
        Iterator<Map.Entry<UUID, Integer>> it = LOGIN.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Integer> e = it.next();
            if (tick < e.getValue()) continue;
            it.remove();
            ServerPlayer player = server.getPlayerList().getPlayer(e.getKey());
            if (player == null) continue;
            TournamentMail.onLogin(server, player); // pending place rewards
            TournamentManager.deliverKickNotices(player); // removed by staff while offline
            if (!eligible(player)) continue;
            for (Tournament t : TournamentManager.inRegistration()) {
                if (!KickRule.isBanned(t, player.getUUID())) notice(player, t, Kind.LOGIN);
            }
        }
    }

    /** Not in any tournament yet, so they may join. */
    private static boolean eligible(ServerPlayer player) {
        return TournamentManager.of(player.getUUID()) == null;
    }

    /** Registration opened: the notice to who may join, the plain announcement (no [Join]) to everyone else. */
    static void opened(MinecraftServer server, Tournament t) {
        Component plain = tr("announce.open", t.displayName(), "Bo" + t.settings.bestOf, limit(t)).withStyle(ChatFormatting.GOLD);
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (eligible(p) && !KickRule.isBanned(t, p.getUUID())) {
                notice(p, t, Kind.OPEN);
            } else {
                p.sendSystemMessage(plain);
            }
        }
    }

    /** Every few seconds for a tournament in registration with an end time: sends the reminder that is due, if any. */
    static void remind(MinecraftServer server, Tournament t, long now) {
        List<Integer> due = NoticeTimes.due(t.remindersSent, t.startsAt, now);
        if (due.isEmpty()) return;
        t.remindersSent.addAll(due);
        TournamentManager.saveNow(t);
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (eligible(p) && !KickRule.isBanned(t, p.getUUID())) notice(p, t, Kind.REMINDER);
        }
    }

    static void notice(ServerPlayer player, Tournament t, Kind kind) {
        long left = t.startsAt > 0 ? t.startsAt - System.currentTimeMillis() : 0;
        @Nullable Component time = left > 0 ? TimeText.of(left) : null;
        String name = t.displayName();
        MutableComponent line = switch (kind) {
            case OPEN -> time != null
                    ? tr("notice.open.ends", name, "Bo" + t.settings.bestOf, limit(t), time)
                    : tr("announce.open", name, "Bo" + t.settings.bestOf, limit(t));
            case REMINDER -> tr("notice.reminder", name, time != null ? time : TimeText.of(0));
            case LOGIN -> time != null ? tr("notice.login.ends", name, time) : tr("notice.login", name);
        };
        player.sendSystemMessage(line.withStyle(ChatFormatting.GOLD).append(" ").append(TournamentManager.joinButton(t)));
        if (ServerPlayNetworking.canSend(player, TournamentToastPayload.TYPE)) {
            Component title = tr(kind == Kind.REMINDER ? "notice.toast.reminder" : "notice.toast.title");
            Component text = time != null ? tr("notice.toast.ends", name, time) : tr("notice.toast.open", name);
            ServerPlayNetworking.send(player, new TournamentToastPayload(title, text));
        }
    }

    private static MutableComponent limit(Tournament t) {
        int max = t.settings.maxParticipants;
        return max == 0 ? tr("limit.unlimited") : Component.literal(String.valueOf(max));
    }

    private static MutableComponent tr(String key, Object... args) {
        return Component.translatable("duels_ld.tournament." + key, args);
    }
}
