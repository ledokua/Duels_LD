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
    /** Staff member → the tournament their panel shows (kept across rebuilds and reopenings until the server stops). */
    private static final Map<UUID, String> SELECTED = new java.util.HashMap<>();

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
        SELECTED.clear();
    }

    /** The staff member's selected tournament if it is still open, else the newest open one, or null. */
    @Nullable
    static Tournament selected(UUID staff) {
        Tournament t = TournamentManager.get(SELECTED.get(staff));
        if (t != null && !t.state.isOver()) return t;
        List<Tournament> open = TournamentManager.open();
        return open.isEmpty() ? null : open.get(open.size() - 1);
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
        ServerPlayNetworking.send(player, new AdminSyncPayload(open, build(player.server, player.getUUID()).toJson()));
    }

    private static void onAction(ServerPlayer player, AdminActionPayload p) {
        if (!isStaff(player)) return;
        MinecraftServer server = player.server;
        // The action's tournament; older clients don't send it: the one this panel shows.
        Tournament t = TournamentManager.get(p.tournament());
        if (t == null || t.state.isOver()) t = selected(player.getUUID());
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
            case "select" -> {
                Tournament chosen = TournamentManager.get(p.value());
                if (chosen != null) SELECTED.put(player.getUUID(), chosen.id);
                send(player, false);
                yield null;
            }
            case "create" -> {
                Tournament created = TournamentManager.createNew(player, p.value());
                SELECTED.put(player.getUUID(), created.id);
                send(player, false);
                yield new TournamentManager.Result(true, Component.translatable("duels_ld.tournament.created",
                        created.displayName(), created.id));
            }
            case "kick", "kick_block", "unblock" -> {
                // Only the tournament the panel named: never fall back to another one. key = player UUID, value = reason.
                Tournament named = TournamentManager.get(p.tournament());
                UUID target = parseUuid(p.key());
                if (named == null || target == null) {
                    send(player, false);
                    yield new TournamentManager.Result(false, Component.translatable("duels_ld.tournament.error.none"));
                }
                yield p.action().equals("unblock") ? TournamentManager.unblock(player, named, target)
                        : TournamentManager.kick(server, player, named, target, p.value(), p.action().equals("kick_block"));
            }
            case "open" -> TournamentManager.openRegistration(server, t);
            case "close" -> TournamentManager.close(server, t);
            case "cancel" -> TournamentManager.cancel(server, t);
            case "pause" -> TournamentManager.pause(server, player, t, true);
            case "resume" -> TournamentManager.pause(server, player, t, false);
            case "set" -> TournamentManager.set(player, t, p.key(), p.value());
            case "save_defaults" -> saveDefaults(t);
            case "reward_item_add" -> TournamentManager.rewardItemAdd(player, t, parseInt(p.key()));
            case "reward_item_remove" -> TournamentManager.rewardItemRemove(player, t, parseInt(p.key()), parseInt(p.value()));
            case "reward_item_clear" -> TournamentManager.rewardItemClear(player, t, parseInt(p.key()));
            case "schedule_reward_item_add", "schedule_reward_item_remove", "schedule_reward_item_clear" -> {
                // key = "<entry id>:<place>", value = the item's index (remove).
                if (!StaffRights.mayEditRewards(player)) {
                    yield new TournamentManager.Result(false, Component.translatable("duels_ld.tournament.error.reward_rights"));
                }
                int colon = p.key().lastIndexOf(':');
                if (colon < 0) yield null;
                String id = p.key().substring(0, colon);
                int place = parseInt(p.key().substring(colon + 1));
                String op = p.action().substring("schedule_reward_item_".length());
                String text = null;
                if (op.equals("add")) {
                    text = RewardItems.encode(player.getMainHandItem().copy(), server.registryAccess());
                    if (text == null) yield new TournamentManager.Result(false, Component.translatable("duels_ld.tournament.error.reward_no_item"));
                }
                String added = text;
                int index = parseInt(p.value());
                String error = TournamentSchedule.setRewardItems(id, place, items -> switch (op) {
                    case "add" -> {
                        if (items.size() >= TournamentSettings.MAX_REWARD_ITEMS) yield "error.reward_full";
                        items.add(added);
                        yield null;
                    }
                    case "remove" -> {
                        if (index < 0 || index >= items.size()) yield "error.reward_index";
                        items.remove(index);
                        yield null;
                    }
                    default -> {
                        items.clear();
                        yield null;
                    }
                });
                yield schedule(server, player, id + " reward items place " + place + ": " + op, id, error);
            }
            case "schedule_add" -> schedule(server, player, "add", TournamentSchedule.add(), null);
            case "schedule_remove" -> schedule(server, player, "remove " + p.key(), p.key(), TournamentSchedule.remove(p.key()));
            case "schedule_zone" -> schedule(server, player, "zone = " + p.value(), "", TournamentSchedule.setZone(p.value()));
            case "schedule_set" -> {
                // key = "<entry id>:<field>"; meta fields (enabled, name, day, time, registrationHours) or a setting.
                int colon = p.key().indexOf(':');
                if (colon < 0) yield null;
                String id = p.key().substring(0, colon);
                String field = p.key().substring(colon + 1);
                if (!StaffRights.mayEditSetting(player, field)) {
                    yield new TournamentManager.Result(false, Component.translatable("duels_ld.tournament.error.reward_rights"));
                }
                String error = java.util.Set.of("enabled", "name", "day", "time", "registrationHours").contains(field)
                        ? TournamentSchedule.setMeta(id, field, p.value())
                        : TournamentSchedule.setSetting(id, field, p.value());
                yield schedule(server, player, id + " " + field + " = " + p.value(), id, error);
            }
            case "bracket" -> {
                Tournament shown = t != null ? t : TournamentManager.newest();
                if (shown != null) BracketSync.open(player, shown);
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

    /** After a schedule edit: refresh the panels and the hub cards, log it; a refusal resends so the field snaps back. */
    private static TournamentManager.Result schedule(MinecraftServer server, ServerPlayer admin, String what, String id,
                                                     @Nullable String error) {
        if (error != null) {
            send(admin, false);
            return new TournamentManager.Result(false, Component.translatable("duels_ld.tournament." + error));
        }
        net.ledok.duels_ld.integration.EdenBridge.staffAudit(server, admin, "tournament.schedule", null, what);
        changed(server);
        TournamentManager.eventsChanged();
        return null;
    }

    @Nullable
    private static UUID parseUuid(String s) {
        try {
            return UUID.fromString(s.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static TournamentManager.Result saveDefaults(@Nullable Tournament t) {
        if (t == null) return new TournamentManager.Result(false, Component.translatable("duels_ld.tournament.error.none"));
        TournamentConfig.setDefaults(t.settings.copy());
        return new TournamentManager.Result(true, Component.translatable("duels_ld.tournament.admin.defaults_saved"));
    }

    static AdminView build(MinecraftServer server, UUID staff) {
        AdminView v = new AdminView();
        for (Tournament x : TournamentManager.open()) {
            AdminView.Choice c = new AdminView.Choice();
            c.id = x.id;
            c.name = x.displayName();
            c.state = x.state.name();
            for (Tournament.Entrant e : x.entrants) {
                if (!x.withdrawn.contains(e.id)) c.entrants++;
            }
            v.tournaments.add(c);
        }
        Tournament t = selected(staff);
        if (t != null) {
            // Pin what is shown, so a tournament created later doesn't move this panel to it.
            SELECTED.put(staff, t.id);
            v.active = true;
            v.id = t.id;
            v.selected = t.id;
            v.name = t.displayName();
            v.state = t.state.name();
            for (Tournament.Entrant e : t.entrants) {
                boolean online = server.getPlayerList().getPlayer(e.id) != null;
                if (!t.withdrawn.contains(e.id)) {
                    v.entrants.add(e.name);
                    if (online) v.online++;
                }
                AdminView.Player row = new AdminView.Player();
                row.id = e.id.toString();
                row.name = e.name;
                row.online = online;
                row.status = KickRule.status(t, e.id);
                v.players.add(row);
            }
            for (Tournament.Ban b : t.banned) {
                AdminView.Player row = new AdminView.Player();
                row.id = b.id.toString();
                row.name = b.name == null ? "" : b.name;
                row.online = server.getPlayerList().getPlayer(b.id) != null;
                row.status = "blocked";
                row.by = b.by == null ? "" : b.by;
                row.reason = b.reason == null ? "" : b.reason;
                row.at = b.at;
                v.blocked.add(row);
            }
            v.canKick = !t.state.isOver();
            v.kitCount = TournamentManager.kitCount(t.settings);
            v.rewardItems = itemLists(t.settings);
            v.rewardItemsEditable = true;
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
            v.rewardItems = itemLists(preview.settings);
        }
        for (net.ledok.duels_ld.manager.ArenaManager.Arena arena : net.ledok.duels_ld.manager.ArenaManager.listArenas()) {
            AdminView.ArenaOption o = new AdminView.ArenaOption();
            o.id = arena.name;
            o.ready = net.ledok.duels_ld.manager.ArenaManager.isReadyFor(arena, 1);
            v.arenaOptions.add(o);
        }
        v.mailAvailable = net.ledok.duels_ld.integration.EdenBridge.mailAvailable();
        long now = System.currentTimeMillis();
        v.scheduleZone = TournamentSchedule.zone().getId();
        for (TournamentSchedule.Entry e : TournamentSchedule.entries()) {
            AdminView.ScheduleEntry out = new AdminView.ScheduleEntry();
            out.id = e.id();
            out.name = e.name();
            out.enabled = e.enabled();
            out.day = e.day().name();
            out.time = e.time().toString();
            out.registrationHours = e.registrationHours();
            out.nextStart = TournamentSchedule.nextStart(e, now);
            out.opensAt = out.nextStart - e.registrationHours() * 3_600_000L;
            TournamentSettings s = TournamentSchedule.settingsOf(e);
            out.fields = settingFields(s == null ? TournamentConfig.defaults() : s, key -> null);
            // Scheduled tournaments start at their own time: registrationMinutes doesn't apply to them.
            out.fields.removeIf(f -> f.key.equals("registrationMinutes"));
            out.problems = TournamentSchedule.problems(e);
            out.rewardItems = itemLists(s == null ? TournamentConfig.defaults() : s);
            v.schedule.add(out);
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

    private static List<List<String>> itemLists(TournamentSettings s) {
        List<List<String>> out = new ArrayList<>();
        for (int place = 1; place <= 4; place++) out.add(new ArrayList<>(s.rewardItems(place)));
        return out;
    }

    private static void fields(Tournament t, AdminView v) {
        boolean draft = t.state == Tournament.State.DRAFT || t.state == Tournament.State.REGISTRATION;
        boolean running = t.state == Tournament.State.RUNNING || t.state == Tournament.State.PAUSED;
        v.fields.addAll(settingFields(t.settings, key -> {
            boolean live = TournamentManager.isLiveKey(key);
            if (!draft && !(running && live)) return t.state.isOver() ? "over" : "running";
            // The registration clock is set when registration opens; scheduled ones use the schedule's start.
            if (key.equals("registrationMinutes")) {
                if (!t.scheduleId.isEmpty()) return "scheduled";
                if (t.state == Tournament.State.REGISTRATION) return "registration_open";
            }
            return null;
        }));
    }

    /** The settings as panel fields; {@code stateLock} may lock a key first (else the combination rules apply). */
    static List<AdminView.Field> settingFields(TournamentSettings s, java.util.function.Function<String, String> stateLock) {
        List<AdminView.Field> out = new ArrayList<>();
        for (Map.Entry<String, String> e : SettingsEditor.values(s).entrySet()) {
            AdminView.Field f = new AdminView.Field();
            f.key = e.getKey();
            f.value = e.getValue();
            f.type = typeOf(e.getKey());
            f.choices = SettingsEditor.choices(e.getKey());
            String locked = stateLock.apply(e.getKey());
            if (locked == null) locked = comboLock(s, e.getKey());
            f.editable = locked == null;
            f.lockedReason = locked == null ? "" : "duels_ld.tournament.admin.locked." + locked;
            out.add(f);
        }
        return out;
    }

    /** Keys a combination of settings makes meaningless (spec's forced combinations). */
    @Nullable
    private static String comboLock(TournamentSettings s, String key) {
        if (s.progression == TournamentSettings.Progression.NONE && (key.equals("includeSkillTree") || key.equals("hpMode"))) {
            return "no_progression";
        }
        if (s.ownGear && (key.equals("bans") || key.equals("bansPerPlayer") || key.equals("banSeconds")
                || key.equals("bansCarryOver"))) {
            return "own_gear";
        }
        if (s.launchMode != TournamentSettings.LaunchMode.AUTO && key.equals("breakSeconds")) {
            return "manual";
        }
        if (!s.bans && (key.equals("bansPerPlayer") || key.equals("banSeconds") || key.equals("bansCarryOver"))) {
            return "no_bans";
        }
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
