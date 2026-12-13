package net.ledok.duels_ld.tournament;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.ledok.duels_ld.tournament.net.AdminActionPayload;
import net.ledok.duels_ld.tournament.net.AdminSyncPayload;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Server side of the tournament admin panel (spec §2's settings, shown in Eden's Moderation window or Duels' own
 * admin screen): who has it open, building {@link AdminView}, and the panel's actions. Staff only (permission 2).
 */
public final class AdminSync {
    /** Eden Moderation section id (same on the client). */
    public static final String SECTION_ID = "duels_ld:tournaments";
    private static final Set<UUID> WATCHERS = new HashSet<>();

    private AdminSync() {
    }

    public static void registerPayloads() {
        PayloadTypeRegistry.playS2C().register(AdminSyncPayload.TYPE, AdminSyncPayload.CODEC);
        PayloadTypeRegistry.playC2S().register(AdminActionPayload.TYPE, AdminActionPayload.CODEC);
    }

    static void init() {
        ServerPlayNetworking.registerGlobalReceiver(AdminActionPayload.TYPE, (payload, context) ->
                onAction(context.player(), payload));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> WATCHERS.remove(handler.getPlayer().getUUID()));
    }

    static void clear() {
        WATCHERS.clear();
    }

    public static boolean isStaff(ServerPlayer player) {
        return StaffRights.isStaff(player);
    }

    /** {@code /duel tournament admin}: opens Duels' own admin screen; false = the client can't show it. */
    public static boolean open(ServerPlayer player) {
        if (!ServerPlayNetworking.canSend(player, AdminSyncPayload.TYPE)) return false;
        WATCHERS.add(player.getUUID());
        send(player, true);
        return true;
    }

    /** Something changed: every open panel gets the new state. */
    static void changed(MinecraftServer server) {
        for (UUID id : new ArrayList<>(WATCHERS)) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p == null || !isStaff(p)) {
                WATCHERS.remove(id);
            } else {
                send(p, false);
            }
        }
    }

    private static void send(ServerPlayer player, boolean open) {
        ServerPlayNetworking.send(player, new AdminSyncPayload(open, build().toJson()));
    }

    private static void onAction(ServerPlayer player, AdminActionPayload p) {
        if (!isStaff(player)) return;
        MinecraftServer server = player.server;
        TournamentManager.Result result = switch (p.action()) {
            case "subscribe" -> {
                WATCHERS.add(player.getUUID());
                send(player, false);
                yield null;
            }
            case "unsubscribe" -> {
                WATCHERS.remove(player.getUUID());
                yield null;
            }
            case "create" -> TournamentManager.create(player, p.value());
            case "open" -> TournamentManager.open(server);
            case "close" -> TournamentManager.close(server);
            case "cancel" -> TournamentManager.cancel(server);
            case "pause" -> TournamentManager.pause(server, player, true);
            case "resume" -> TournamentManager.pause(server, player, false);
            case "set" -> TournamentManager.set(player, p.key(), p.value());
            case "save_defaults" -> saveDefaults();
            case "bracket" -> {
                Tournament t = TournamentManager.latest();
                if (t != null) BracketSync.open(player, t);
                yield null;
            }
            default -> null;
        };
        if (result != null) {
            player.sendSystemMessage(result.message().copy().withStyle(result.ok() ? ChatFormatting.GREEN : ChatFormatting.RED));
            // A refused change still resends, so the panel's field snaps back to the real value.
            if (!result.ok() && WATCHERS.contains(player.getUUID())) send(player, false);
        }
    }

    private static TournamentManager.Result saveDefaults() {
        Tournament t = TournamentManager.active();
        if (t == null) return new TournamentManager.Result(false, Component.translatable("duels_ld.tournament.error.none"));
        TournamentConfig.setDefaults(t.settings.copy());
        return new TournamentManager.Result(true, Component.translatable("duels_ld.tournament.admin.defaults_saved"));
    }

    static AdminView build() {
        AdminView v = new AdminView();
        Tournament t = TournamentManager.active();
        if (t != null) {
            v.active = true;
            v.id = t.id;
            v.name = t.displayName();
            v.state = t.state.name();
            for (Tournament.Entrant e : t.entrants) {
                if (!t.withdrawn.contains(e.id)) v.entrants.add(e.name);
            }
            v.kitCount = TournamentManager.kitCount(t.settings);
            v.problems.addAll(t.settings.validate(v.kitCount));
            fields(t, v);
            List<Tournament.AuditEntry> audit = new ArrayList<>(t.audit);
            audit.sort(Comparator.comparingLong((Tournament.AuditEntry a) -> a.at).reversed());
            for (Tournament.AuditEntry a : audit.subList(0, Math.min(50, audit.size()))) {
                AdminView.Audit out = new AdminView.Audit();
                out.at = a.at;
                out.admin = a.adminName == null ? "" : a.adminName;
                out.series = a.series == null ? "" : a.series;
                out.action = a.action == null ? "" : a.action;
                out.reason = a.reason == null ? "" : a.reason;
                v.audit.add(out);
            }
        } else {
            // No open tournament: show the defaults new ones start with, read-only.
            Tournament preview = new Tournament("");
            preview.settings = TournamentConfig.defaults();
            preview.state = Tournament.State.FINISHED;
            fields(preview, v);
            for (AdminView.Field f : v.fields) f.lockedReason = "duels_ld.tournament.admin.locked.preview";
        }
        List<Tournament> past = new ArrayList<>(TournamentManager.all());
        past.removeIf(x -> !x.state.isOver());
        past.sort(Comparator.comparingLong((Tournament x) -> x.finishedAt).reversed());
        for (Tournament x : past.subList(0, Math.min(20, past.size()))) {
            AdminView.Past out = new AdminView.Past();
            out.id = x.id;
            out.name = x.displayName();
            out.state = x.state.name();
            out.champion = x.champion == null ? "" : x.nameOf(x.champion);
            out.finishedAt = x.finishedAt;
            out.entrants = x.entrants.size();
            v.history.add(out);
        }
        return v;
    }

    private static void fields(Tournament t, AdminView v) {
        Map<String, String> values = SettingsEditor.values(t.settings);
        boolean draft = t.state == Tournament.State.DRAFT || t.state == Tournament.State.REGISTRATION;
        boolean running = t.state == Tournament.State.RUNNING || t.state == Tournament.State.PAUSED;
        for (Map.Entry<String, String> e : values.entrySet()) {
            AdminView.Field f = new AdminView.Field();
            f.key = e.getKey();
            f.value = e.getValue();
            f.type = typeOf(e.getKey());
            f.choices = SettingsEditor.choices(e.getKey());
            String locked = lockedReason(t, e.getKey(), draft, running);
            f.editable = locked == null;
            f.lockedReason = locked == null ? "" : "duels_ld.tournament.admin.locked." + locked;
            v.fields.add(f);
        }
    }

    @Nullable
    private static String lockedReason(Tournament t, String key, boolean draft, boolean running) {
        boolean live = TournamentManager.isLiveKey(key);
        if (!draft && !(running && live)) return t.state.isOver() ? "over" : "running";
        TournamentSettings s = t.settings;
        if (s.progression == TournamentSettings.Progression.NONE && (key.equals("includeSkillTree") || key.equals("hpMode"))) {
            return "no_progression";
        }
        if (s.ownGear && (key.equals("bans") || key.equals("bansPerPlayer") || key.equals("banSeconds"))) {
            return "own_gear";
        }
        if (s.launchMode != TournamentSettings.LaunchMode.AUTO && (key.equals("breakSeconds") || key.equals("activeArenas"))) {
            return "manual";
        }
        if (!s.bans && (key.equals("bansPerPlayer") || key.equals("banSeconds"))) return "no_bans";
        if (s.disconnect != TournamentSettings.Disconnect.RECONNECT && key.equals("reconnectSeconds")) return "instant_dq";
        return null;
    }

    private static String typeOf(String key) {
        try {
            Field f = TournamentSettings.class.getField(key);
            Class<?> c = f.getType();
            if (c == int.class) return "int";
            if (c == double.class) return "double";
            if (c == boolean.class) return "bool";
            if (c.isEnum()) return "enum";
            if (c == List.class) return "list";
        } catch (NoSuchFieldException ignored) {
        }
        return "string";
    }
}
