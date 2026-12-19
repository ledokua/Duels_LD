package net.ledok.duels_ld.tournament;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.ledok.duels_ld.DuelsLdMod;
import net.ledok.duels_ld.integration.EdenBridge;
import net.ledok.duels_ld.manager.DuelManager;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Server side of tournaments: create, settings, registration, seeding, staff results, the end.
 *
 * <p>Several tournaments may be open at once (LeDok 2026-12-13), each with its own settings; a player is in at most
 * one of them ({@link EntryRule}). Every staff action names its tournament. Every change is saved at once
 * ({@link TournamentStore}).
 */
public final class TournamentManager {
    private static final Map<String, Tournament> TOURNAMENTS = new LinkedHashMap<>();
    @Nullable private static TournamentStore store;
    @Nullable private static MinecraftServer server;

    private TournamentManager() {
    }

    public static void init() {
        net.ledok.duels_ld.Later.init();
        ServerLifecycleEvents.SERVER_STARTING.register(srv -> {
            server = srv;
            TournamentConfig.load();
            store = new TournamentStore(srv.getWorldPath(LevelResource.ROOT).normalize()
                    .resolve("data").resolve(DuelsLdMod.MOD_ID).resolve("tournaments"));
            TOURNAMENTS.clear();
            TournamentSchedule.load();
            for (Tournament t : store.loadAll()) {
                TOURNAMENTS.put(t.id, t);
                if (resetStale(t)) store.save(t);
            }
        });
        SeriesRunner.init();
        BracketSync.init();
        TournamentNotices.init();
        TournamentMail.init();
        TournamentSpectate.init();
        AdminSync.init();
        EdenBridge.registerModerationSection(AdminSync.SECTION_ID, StaffRights.NODE);
        ServerLifecycleEvents.SERVER_STOPPED.register(srv -> {
            SeriesRunner.clear();
            BracketSync.clear();
            AdminSync.clear();
            TournamentNotices.clear();
            TournamentMail.clear();
            TOURNAMENTS.clear();
            store = null;
            server = null;
        });
        ServerPlayConnectionEvents.JOIN.register((handler, sender, srv) -> onJoin(handler.getPlayer()));
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.END_SERVER_TICK.register(srv -> {
            if (srv.getTickCount() % 100 == 0 && store != null) TournamentAuto.tick(srv);
            if (eventsDirty && srv.getTickCount() % 20 == 0) {
                eventsDirty = false;
                EdenBridge.eventsChanged(srv);
            }
        });
        EdenBridge.registerEvents(new TournamentEvents());
    }

    // ---- lookups ----

    @Nullable
    public static Tournament get(@Nullable String id) {
        if (id == null) return null;
        Tournament t = TOURNAMENTS.get(id);
        if (t != null) return t;
        for (Tournament x : TOURNAMENTS.values()) {
            if (x.id.equalsIgnoreCase(id)) return x;
        }
        return null;
    }

    /** Every tournament that isn't finished or cancelled, oldest first. */
    public static List<Tournament> open() {
        List<Tournament> out = new ArrayList<>();
        for (Tournament t : TOURNAMENTS.values()) {
            if (!t.state.isOver()) out.add(t);
        }
        out.sort(java.util.Comparator.comparingLong(t -> t.createdAt));
        return out;
    }

    /** Open tournaments taking sign-ups, oldest first. */
    public static List<Tournament> inRegistration() {
        List<Tournament> out = open();
        out.removeIf(t -> t.state != Tournament.State.REGISTRATION);
        return out;
    }

    /** The tournament (not over) the player is entered in and still in, or null. */
    @Nullable
    public static Tournament of(UUID player) {
        return EntryRule.holding(TOURNAMENTS.values(), player);
    }

    /** The only open tournament, or null when there are none or several. */
    @Nullable
    public static Tournament single() {
        List<Tournament> open = open();
        return open.size() == 1 ? open.get(0) : null;
    }

    /** The newest tournament: the newest open one, else the last one made (for the read-only bracket). */
    @Nullable
    public static Tournament newest() {
        Tournament best = null;
        for (Tournament t : open()) {
            if (best == null || t.createdAt >= best.createdAt) best = t;
        }
        if (best != null) return best;
        for (Tournament t : TOURNAMENTS.values()) {
            if (best == null || t.createdAt >= best.createdAt) best = t;
        }
        return best;
    }

    /** What a player's bracket shows by default: their own tournament, else the newest. */
    @Nullable
    public static Tournament defaultFor(@Nullable UUID player) {
        Tournament own = player == null ? null : of(player);
        return own != null ? own : newest();
    }

    public static List<Tournament> all() {
        return new ArrayList<>(TOURNAMENTS.values());
    }

    /** The player is signed up for an open tournament and still has a pairing (not out, not withdrawn). */
    public static boolean isCompeting(UUID player) {
        for (Tournament t : TOURNAMENTS.values()) {
            if (t.state.isOver() || !t.isEntered(player) || t.withdrawn.contains(player)) continue;
            if (t.bracket == null || t.bracket.current(player) != null) return true;
        }
        return false;
    }

    /** Eden's hub event cards need a resend (at most once a second). */
    private static boolean eventsDirty;

    static void eventsChanged() {
        eventsDirty = true;
    }

    /** Scheduled tournament cancelled for too few players: the offline registered players hear it at login. */
    static void noteCancelledForFew(Tournament t, List<UUID> offline) {
        t.notifyCancelled.clear();
        t.notifyCancelled.addAll(offline);
        save(t);
    }

    private static void save(Tournament t) {
        eventsDirty = true;
        if (store != null) store.save(t);
        if (server != null) {
            BracketSync.changed(server, t);
            AdminSync.changed(server);
        }
    }

    public static void saveNow(Tournament t) {
        save(t);
    }

    /**
     * After a crash, series that were confirming or being fought have no result: they go back to PENDING (the
     * players are restored from their backups at login). True when something changed.
     */
    private static boolean resetStale(Tournament t) {
        if (t.bracket == null || t.state.isOver()) return false;
        boolean changed = false;
        for (List<Series> round : t.bracket.roundsWithThird()) {
            for (Series s : round) {
                if (s.status == Series.Status.CONFIRMING || s.status == Series.Status.PICKING
                        || s.status == Series.Status.IN_PROGRESS) {
                    s.status = Series.Status.PENDING;
                    s.scoreA = 0;
                    s.scoreB = 0;
                    s.rounds.clear();
                    s.arena = "";
                    changed = true;
                    DuelsLdMod.LOGGER.warn("[Duels] Tournament {} {}: was running when the server stopped; back to pending.", t.id, s.id);
                }
            }
        }
        return changed;
    }

    public static String nameOf(String tournamentId, UUID player) {
        Tournament t = TOURNAMENTS.get(tournamentId);
        return t == null ? String.valueOf(player).substring(0, 8) : t.nameOf(player);
    }

    private static String nextId() {
        int max = 0;
        for (String id : TOURNAMENTS.keySet()) {
            if (id.startsWith("t")) {
                try {
                    max = Math.max(max, Integer.parseInt(id.substring(1)));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return "t" + (max + 1);
    }

    // ---- staff ----

    public record Result(boolean ok, Component message) {
        static Result ok(Component message) {
            return new Result(true, message);
        }

        static Result fail(Component message) {
            return new Result(false, message);
        }
    }

    private static MutableComponent tr(String key, Object... args) {
        return Component.translatable("duels_ld.tournament." + key, args);
    }

    public static Result create(@Nullable ServerPlayer admin, String name) {
        Tournament t = createNew(admin, name);
        return Result.ok(tr("created", t.displayName(), t.id));
    }

    /** A new draft with the default settings (other tournaments may be open). */
    public static Tournament createNew(@Nullable ServerPlayer admin, String name) {
        Tournament t = new Tournament(nextId());
        t.name = name == null ? "" : name.trim();
        t.settings = TournamentConfig.defaults();
        t.createdAt = System.currentTimeMillis();
        if (admin != null) {
            t.createdBy = admin.getUUID();
            t.createdByName = admin.getGameProfile().getName();
        }
        TOURNAMENTS.put(t.id, t);
        save(t);
        return t;
    }

    /** Kits at the tournament's level, or -1 when Eden's presets aren't available (the ban rule is then skipped). */
    public static int kitCount(TournamentSettings settings) {
        return EdenBridge.rentalAvailable() ? EdenBridge.rentalPresets(settings.level).size() : -1;
    }

    /** One setting, as {@code /duel tournament set}; a change while the tournament runs goes to the audit list. */
    public static Result set(@Nullable ServerPlayer admin, @Nullable Tournament t, String key, String value) {
        if (t == null || t.state.isOver()) return Result.fail(tr("error.none"));
        if (!StaffRights.mayEditSetting(admin, key)) return Result.fail(tr("error.reward_rights"));
        boolean live = LIVE_KEYS.stream().anyMatch(k -> k.equalsIgnoreCase(key));
        if (t.state != Tournament.State.DRAFT && t.state != Tournament.State.REGISTRATION && !live) {
            return Result.fail(tr("error.settings_locked"));
        }
        TournamentSettings edited = t.settings.copy();
        String error = SettingsEditor.set(edited, key, value);
        if (error != null) return Result.fail(tr("error." + error, key, value));
        edited.normalize();
        List<String> problems = edited.validate(kitCount(edited));
        if (!problems.isEmpty()) {
            return Result.fail(tr("invalid." + problems.get(0)));
        }
        if (t.state == Tournament.State.REGISTRATION && edited.maxParticipants != 0
                && t.entrants.size() > edited.maxParticipants) {
            return Result.fail(tr("error.below_entrants", t.entrants.size()));
        }
        t.settings = edited;
        if ((StaffRights.isRewardCommandKey(key) || StaffRights.isRewardKey(key)) && admin != null) {
            EdenBridge.staffAudit(admin.server, admin, "tournament.reward_edit", null,
                    t.id + " set " + key + " = " + SettingsEditor.values(edited).getOrDefault(key, value));
        }
        if (t.state == Tournament.State.RUNNING || t.state == Tournament.State.PAUSED) {
            audit(t, admin, "-", "", "set " + key + " = " + SettingsEditor.values(edited).getOrDefault(key, value));
            if (key.equalsIgnoreCase("arenas") || key.equalsIgnoreCase("activeArenas")) rentArenas(t);
        }
        save(t);
        return Result.ok(tr("set", key, SettingsEditor.values(edited).getOrDefault(key, value)));
    }

    /** Settings that can change while the tournament runs (Auto-Mode, arenas, and the mail rewards given at the end). */
    private static final List<String> LIVE_KEYS = List.of("launchMode", "breakSeconds", "activeArenas", "arenas",
            "rewardCoins1", "rewardCoins2", "rewardCoins3", "rewardCoins4");

    // ---- reward items (panel: [+ Held item], chips; command: rewarditem <place> add|clear) ----

    /** Adds a copy of the staff member's main-hand stack to a place's reward items (nothing is taken from them). */
    public static Result rewardItemAdd(@Nullable ServerPlayer admin, @Nullable Tournament t, int place) {
        if (admin == null) return Result.fail(tr("error.reward_no_item"));
        net.minecraft.world.item.ItemStack held = admin.getMainHandItem().copy();
        if (held.isEmpty()) return Result.fail(tr("error.reward_no_item"));
        String text = RewardItems.encode(held, admin.server.registryAccess());
        if (text == null) return Result.fail(tr("error.reward_no_item"));
        return editRewardItems(admin, t, place, items -> {
            if (items.size() >= TournamentSettings.MAX_REWARD_ITEMS) {
                return tr("error.reward_full");
            }
            items.add(text);
            return null;
        }, "add " + held.getCount() + "x " + held.getItem(), tr("reward_item.added", held.getHoverName(), place));
    }

    public static Result rewardItemRemove(@Nullable ServerPlayer admin, @Nullable Tournament t, int place, int index) {
        return editRewardItems(admin, t, place, items -> {
            if (index < 0 || index >= items.size()) return tr("error.reward_index");
            items.remove(index);
            return null;
        }, "remove #" + (index + 1), tr("reward_item.removed", place));
    }

    public static Result rewardItemClear(@Nullable ServerPlayer admin, @Nullable Tournament t, int place) {
        return editRewardItems(admin, t, place, items -> {
            items.clear();
            return null;
        }, "clear", tr("reward_item.cleared", place));
    }

    /** Editable until the tournament is over; a change while it runs goes to the audit list. */
    private static Result editRewardItems(@Nullable ServerPlayer admin, @Nullable Tournament t, int place,
                                          java.util.function.Function<List<String>, Component> edit, String what, Component done) {
        if (t == null || t.state.isOver()) return Result.fail(tr("error.none"));
        if (!StaffRights.mayEditRewards(admin)) return Result.fail(tr("error.reward_rights"));
        if (place < 1 || place > 4) return Result.fail(tr("error.reward_place"));
        List<String> items = new ArrayList<>(t.settings.rewardItems(place));
        Component error = edit.apply(items);
        if (error != null) return Result.fail(error);
        t.settings.setRewardItems(place, items);
        if (admin != null) {
            EdenBridge.staffAudit(admin.server, admin, "tournament.reward_edit", null, t.id + " reward items place " + place + ": " + what);
        }
        if (t.state == Tournament.State.RUNNING || t.state == Tournament.State.PAUSED) {
            audit(t, admin, "-", "", "reward items place " + place + ": " + what);
        }
        save(t);
        return Result.ok(done);
    }

    static boolean isLiveKey(String key) {
        return LIVE_KEYS.stream().anyMatch(k -> k.equalsIgnoreCase(key));
    }

    /** Staff: pause or resume Auto-Mode (series already running finish). */
    public static Result pause(MinecraftServer srv, @Nullable ServerPlayer admin, @Nullable Tournament t, boolean pause) {
        if (t == null || (t.state != Tournament.State.RUNNING && t.state != Tournament.State.PAUSED)) {
            return Result.fail(tr("error.not_running"));
        }
        t.state = pause ? Tournament.State.PAUSED : Tournament.State.RUNNING;
        audit(t, admin, "-", "", pause ? "pause auto-mode" : "resume auto-mode");
        save(t);
        srv.getPlayerList().broadcastSystemMessage(tr(pause ? "auto.paused" : "auto.resumed", t.displayName())
                .withStyle(ChatFormatting.YELLOW), false);
        return Result.ok(tr(pause ? "auto.paused" : "auto.resumed", t.displayName()));
    }

    /**
     * Opens registration. With {@code registrationMinutes} > 0 (and no start set by the schedule) the start is that
     * many minutes from now; then the scheduled start/postpone/cancel rules apply ({@link TournamentAuto}).
     */
    public static Result openRegistration(MinecraftServer srv, @Nullable Tournament t) {
        if (t == null || t.state.isOver()) return Result.fail(tr("error.none"));
        if (t.state != Tournament.State.DRAFT) return Result.fail(tr("error.not_draft"));
        List<String> problems = t.settings.validate(kitCount(t.settings));
        if (!problems.isEmpty()) return Result.fail(tr("invalid." + problems.get(0)));
        long now = System.currentTimeMillis();
        t.state = Tournament.State.REGISTRATION;
        if (t.startsAt <= 0 && t.settings.registrationMinutes > 0) {
            t.startsAt = now + t.settings.registrationMinutes * 60_000L;
        }
        t.remindersSent.clear();
        t.remindersSent.addAll(NoticeTimes.passedAtOpen(t.startsAt, now));
        save(t);
        TournamentNotices.opened(srv, t);
        return Result.ok(tr("opened", t.displayName()));
    }

    /** [Join] for this tournament (runs {@code /duel tournament join <id>}). */
    public static MutableComponent joinButton(Tournament t) {
        return tr("button.join").withStyle(style -> style.withColor(ChatFormatting.GREEN).withBold(true)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/duel tournament join " + t.id))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, tr("button.join.hover.named", t.displayName()))));
    }

    // ---- arena rent (1.16.0, LeDok: the list, else activeArenas arenas; from the draw to the finish) ----

    /**
     * Picks the arenas the tournament rents: the staff list when there is one, else {@code activeArenas} ready 1v1
     * arenas, idle ones first. Arenas another running tournament rents are skipped. A normal duel already on a rented
     * arena finishes; the tournament waits for it.
     */
    static void rentArenas(Tournament t) {
        List<String> picked = new ArrayList<>();
        List<String> busy = new ArrayList<>();
        boolean list = t.settings.arenas != null && !t.settings.arenas.isEmpty();
        for (net.ledok.duels_ld.manager.ArenaManager.Arena arena : net.ledok.duels_ld.manager.ArenaManager.listArenas()) {
            if (!net.ledok.duels_ld.manager.ArenaManager.isReadyFor(arena, 1)) continue;
            if (list && !t.settings.arenas.contains(arena.name)) continue;
            Tournament other = rentedBy(arena.name);
            if (other != null && other != t) continue;
            (net.ledok.duels_ld.manager.ArenaManager.isActive(arena.name) ? busy : picked).add(arena.name);
        }
        picked.addAll(busy);
        if (!list) picked = new ArrayList<>(picked.subList(0, Math.min(picked.size(), Math.max(1, t.settings.activeArenas))));
        t.rentedArenas = picked;
        DuelsLdMod.LOGGER.info("[Duels] Tournament {} rents arenas {}", t.id, picked);
    }

    /** The running tournament renting this arena, or null. Normal duels must not use a rented arena. */
    @Nullable
    public static Tournament rentedBy(String arena) {
        for (Tournament t : TOURNAMENTS.values()) {
            if ((t.state == Tournament.State.RUNNING || t.state == Tournament.State.PAUSED) && t.rentedArenas.contains(arena)) {
                return t;
            }
        }
        return null;
    }

    /** "Saturday Cup r1s1": which match, in broadcasts (series ids repeat in every tournament). */
    static String matchLabel(Tournament t, Series s) {
        return t.displayName() + " " + s.id;
    }

    public static Result close(MinecraftServer srv, @Nullable Tournament t) {
        if (t == null || t.state.isOver()) return Result.fail(tr("error.none"));
        if (t.state != Tournament.State.REGISTRATION) return Result.fail(tr("error.not_registration"));
        if (t.entrants.size() < 2) return Result.fail(tr("error.too_few", t.entrants.size()));
        if (t.settings.minPlayers > 0 && t.entrants.size() < t.settings.minPlayers) {
            return Result.fail(tr("error.below_min", t.entrants.size(), t.settings.minPlayers));
        }
        t.seed = System.nanoTime() ^ t.createdAt;
        t.bracket = Bracket.seed(t.entrantIds(), t.seed);
        t.state = Tournament.State.RUNNING;
        rentArenas(t);
        save(t);
        srv.getPlayerList().broadcastSystemMessage(
                tr("announce.closed", t.displayName(), t.entrants.size(), t.bracket.size).withStyle(ChatFormatting.GOLD)
                        .append(" ").append(bracketButton(t)), false);
        if (!t.rentedArenas.isEmpty()) {
            srv.getPlayerList().broadcastSystemMessage(tr("announce.arenas_rented", t.displayName(),
                    String.join(", ", t.rentedArenas)).withStyle(ChatFormatting.GRAY), false);
        }
        announceReady(srv, t);
        checkFinished(srv, t);
        return Result.ok(tr("seeded", t.bracket.size, t.bracket.roundCount()));
    }

    public static Result cancel(MinecraftServer srv, @Nullable Tournament t) {
        if (t == null || t.state.isOver()) return Result.fail(tr("error.none"));
        if (t.bracket != null) {
            for (List<Series> round : t.bracket.roundsWithThird()) {
                for (Series s : round) {
                    if (!s.isCompleted()) stopSeries(srv, t, s);
                }
            }
        }
        t.state = Tournament.State.CANCELLED;
        t.finishedAt = System.currentTimeMillis();
        save(t);
        srv.getPlayerList().broadcastSystemMessage(tr("announce.cancelled", t.displayName()).withStyle(ChatFormatting.RED), false);
        return Result.ok(tr("cancelled", t.displayName()));
    }

    /** Staff: decide a pairing for side A or B (a completed one is reopened first, if the bracket allows it). */
    public static Result award(MinecraftServer srv, @Nullable ServerPlayer admin, @Nullable Tournament target, String seriesId,
                               int side, String reason) {
        Tournament t = running(target);
        if (t == null) return Result.fail(tr("error.not_running"));
        Series s = t.bracket.find(seriesId);
        if (s == null) return Result.fail(tr("error.no_series", seriesId));
        if (s.player(side) == null) return Result.fail(tr("error.side_empty", seriesId));
        stopSeries(srv, t, s);
        if (!s.isCompleted() && s.isForfeit(side)) return Result.fail(tr("error.side_empty", seriesId));
        // A decided pairing is reopened first (this also clears its forfeits); the award then decides it.
        if (s.isCompleted() && !t.bracket.reopen(s)) return Result.fail(tr("error.locked", seriesId));
        t.bracket.complete(s, side, "award");
        audit(t, admin, s.id, reason, "award " + t.nameOf(s.player(side)));
        save(t);
        announceResult(srv, t, s);
        announceReady(srv, t);
        checkFinished(srv, t);
        return Result.ok(tr("awarded", s.id, t.nameOf(s.player(side))));
    }

    /** Staff: put a pairing back to PENDING (only while its winner hasn't started the next one). */
    public static Result restart(@Nullable ServerPlayer admin, @Nullable Tournament target, String seriesId, String reason) {
        Tournament t = running(target);
        if (t == null) return Result.fail(tr("error.not_running"));
        Series s = t.bracket.find(seriesId);
        if (s == null) return Result.fail(tr("error.no_series", seriesId));
        if (!t.bracket.canReopen(s)) return Result.fail(tr("error.locked", seriesId));
        if (server != null) stopSeries(server, t, s);
        t.bracket.reopen(s);
        audit(t, admin, s.id, reason, "restart");
        save(t);
        return Result.ok(tr("restarted", s.id));
    }

    /** Staff: disqualify a player (they lose their current pairing). */
    public static Result disqualify(MinecraftServer srv, @Nullable ServerPlayer admin, @Nullable Tournament target, UUID player,
                                    String reason) {
        Tournament t = running(target);
        if (t == null) return Result.fail(tr("error.not_running"));
        Series current = t.bracket.current(player);
        if (current != null) stopSeries(srv, t, current);
        Series s = t.bracket.forfeit(player);
        if (s == null) return Result.fail(tr("error.not_in", t.nameOf(player)));
        audit(t, admin, s.id, reason, "disqualify " + t.nameOf(player));
        save(t);
        if (s.isCompleted()) announceResult(srv, t, s);
        announceReady(srv, t);
        checkFinished(srv, t);
        return Result.ok(tr("disqualified", t.nameOf(player), s.id));
    }

    @Nullable
    private static Tournament running(@Nullable Tournament t) {
        return t != null && t.bracket != null
                && (t.state == Tournament.State.RUNNING || t.state == Tournament.State.PAUSED) ? t : null;
    }

    private static void audit(Tournament t, @Nullable ServerPlayer admin, String series, String reason, String action) {
        audit(t, admin, series, reason, action, null);
    }

    /** {@code target}: the player the action is about, for Eden's staff log. */
    private static void audit(Tournament t, @Nullable ServerPlayer admin, String series, String reason, String action,
                              @Nullable UUID target) {
        UUID id = admin != null ? admin.getUUID() : new UUID(0, 0);
        String name = admin != null ? admin.getGameProfile().getName() : "console";
        t.audit.add(new Tournament.AuditEntry(System.currentTimeMillis(), id, name, series, reason, action));
        DuelsLdMod.LOGGER.info("[Duels] Tournament {} audit: {} {} on {} ({})", t.id, name, action, series, reason);
        if (server != null) {
            String verb = action.split(" ", 2)[0].toLowerCase(java.util.Locale.ROOT);
            String where = series == null || series.isEmpty() || series.equals("-") ? t.id : t.id + " " + series;
            String detail = where + ": " + action + (reason == null || reason.isEmpty() ? "" : " (" + reason + ")");
            EdenBridge.staffAudit(server, admin, "tournament." + verb, target, detail);
        }
    }

    // ---- removing players (1.15.0) ----

    /**
     * Staff: removes a player, online or not. DRAFT/REGISTRATION: the entry goes (as {@code leave}). After
     * registration closed: withdrawn with a technical loss of the current pairing (as {@code dq}). Over: refused.
     * {@code block}: they can't join again until unblocked. The player is told now, or at their next login.
     */
    public static Result kick(MinecraftServer srv, @Nullable ServerPlayer admin, @Nullable Tournament t, UUID player,
                              @Nullable String reason, boolean block) {
        if (t == null) return Result.fail(tr("error.none"));
        String why = reason == null ? "" : reason.trim();
        String name = t.nameOf(player);
        KickRule.Outcome outcome = KickRule.decide(t, player, block);
        switch (outcome) {
            case OVER -> {
                return Result.fail(tr("error.kick_over", t.displayName()));
            }
            case NOT_ENTERED -> {
                return Result.fail(tr("error.kick_not_entered", name, t.displayName()));
            }
            case ALREADY_OUT -> {
                return Result.fail(tr(block ? "error.already_blocked" : "error.kick_out", name));
            }
            default -> {
            }
        }
        String by = admin != null ? admin.getGameProfile().getName() : "console";
        boolean blocked = block && KickRule.block(t, player, name, System.currentTimeMillis(), by, why);
        Series s = null;
        if (outcome == KickRule.Outcome.REMOVE) {
            t.entrants.removeIf(e -> e.id.equals(player));
        } else if (outcome == KickRule.Outcome.FORFEIT) {
            t.withdrawn.add(player);
            Series current = t.bracket == null ? null : t.bracket.current(player);
            if (current != null) stopSeries(srv, t, current);
            s = t.bracket == null ? null : t.bracket.forfeit(player);
        }
        String action = (outcome == KickRule.Outcome.BLOCK_ONLY ? "block " : "kick ") + name
                + (blocked && outcome != KickRule.Outcome.BLOCK_ONLY ? " (blocked)" : "");
        audit(t, admin, s != null ? s.id : "", why, action, player);
        if (outcome != KickRule.Outcome.BLOCK_ONLY) tellKicked(srv, t, player, why);
        save(t);
        if (outcome == KickRule.Outcome.FORFEIT) {
            if (s != null && s.isCompleted()) announceResult(srv, t, s);
            announceReady(srv, t);
            checkFinished(srv, t);
        }
        if (outcome == KickRule.Outcome.BLOCK_ONLY) return Result.ok(tr("blocked", name, t.displayName()));
        return Result.ok(tr(blocked ? "kicked.blocked" : "kicked", name, t.displayName()));
    }

    /** Staff: lets a blocked player join again. */
    public static Result unblock(@Nullable ServerPlayer admin, @Nullable Tournament t, UUID player) {
        if (t == null) return Result.fail(tr("error.none"));
        Tournament.Ban ban = KickRule.ban(t, player);
        if (ban == null) return Result.fail(tr("error.not_blocked", t.nameOf(player)));
        if (t.state.isOver()) return Result.fail(tr("error.kick_over", t.displayName()));
        KickRule.unblock(t, player);
        audit(t, admin, "", "", "unblock " + ban.name, player);
        save(t);
        return Result.ok(tr("unblocked", ban.name, t.displayName()));
    }

    /** Online: the line now. Offline: kept for their next login ({@link #deliverKickNotices}). */
    private static void tellKicked(MinecraftServer srv, Tournament t, UUID player, String reason) {
        ServerPlayer p = srv.getPlayerList().getPlayer(player);
        if (p == null) {
            KickRule.queueNotice(t, player, reason);
        } else {
            sendKicked(p, t, reason);
        }
    }

    private static void sendKicked(ServerPlayer p, Tournament t, String reason) {
        MutableComponent line = tr("kicked.you", t.displayName()).withStyle(ChatFormatting.RED);
        if (!reason.isEmpty()) line.append(" ").append(tr("kicked.reason", reason).withStyle(ChatFormatting.GRAY));
        p.sendSystemMessage(line);
    }

    /** The delayed login step: "you were removed" lines kept while the player was offline. */
    static void deliverKickNotices(ServerPlayer player) {
        for (Tournament t : TOURNAMENTS.values()) {
            Tournament.KickNotice n = KickRule.takeNotice(t, player.getUUID());
            if (n == null) continue;
            sendKicked(player, t, n.reason == null ? "" : n.reason);
            save(t);
        }
    }

    // ---- series in the arena ----

    /** Staff: start a series (the ready check). {@code force} skips the problems that can be overridden (audited). */
    public static Result start(MinecraftServer srv, @Nullable ServerPlayer admin, @Nullable Tournament target, String seriesId,
                               boolean force, String reason) {
        Tournament t = running(target);
        if (t == null) return Result.fail(tr("error.not_running"));
        Series s = t.bracket.find(seriesId);
        if (s == null) return Result.fail(tr("error.no_series", seriesId));
        List<SeriesRunner.Problem> problems = SeriesRunner.check(srv, t, s);
        List<SeriesRunner.Problem> blocking = problems.stream().filter(p -> !p.forceable || !force).toList();
        if (!blocking.isEmpty()) {
            MutableComponent msg = tr("start.refused", s.id);
            for (SeriesRunner.Problem p : blocking) {
                msg.append(" ").append(tr("problem." + p.name().toLowerCase(java.util.Locale.ROOT),
                        t.nameOf(s.a), t.nameOf(s.b)));
            }
            if (blocking.stream().allMatch(p -> p.forceable)) msg.append(" ").append(tr("start.force_hint", s.id));
            return Result.fail(msg);
        }
        if (!problems.isEmpty()) {
            audit(t, admin, s.id, reason, "force start (" + String.join(", ", problems.stream().map(Enum::name).toList()) + ")");
        }
        if (!SeriesRunner.startReadyCheck(srv, t, s, true)) {
            return Result.fail(tr("start.refused", s.id).append(" ").append(tr("problem.no_arena")));
        }
        save(t);
        return Result.ok(tr("start.ok", s.id));
    }

    /**
     * Staff, after both warnings: fill a pairing's empty side with a BYE ({@code playerName} null: the present player
     * advances) or with a player (by name, online, not in the bracket any more). Pairings that would have fed that
     * side are voided and stopped.
     */
    public static Result fillSlot(MinecraftServer srv, @Nullable ServerPlayer admin, @Nullable Tournament tournament, String seriesId,
                                  @Nullable String playerName) {
        Tournament t = running(tournament);
        if (t == null) return Result.fail(tr("error.not_running"));
        Series s = t.bracket.find(seriesId);
        if (s == null) return Result.fail(tr("error.no_series", seriesId));
        int empty = s.a == null && !s.byeA ? Series.SIDE_A : s.b == null && !s.byeB ? Series.SIDE_B : Series.NONE;
        if (empty == Series.NONE || s.isCompleted()) return Result.fail(tr("error.no_empty_side", seriesId));
        UUID player = null;
        if (playerName != null) {
            ServerPlayer target = srv.getPlayerList().getPlayerByName(playerName);
            if (target == null) return Result.fail(tr("error.player_offline", playerName));
            player = target.getUUID();
            if (KickRule.isBanned(t, player)) return Result.fail(tr("error.player_blocked", playerName));
            if (t.bracket.current(player) != null || DuelManager.isInDuel(target)) {
                return Result.fail(tr("error.player_competing", playerName));
            }
            Tournament other = EntryRule.blocking(TOURNAMENTS.values(), player, t);
            if (other != null) return Result.fail(tr("error.player_in_other", playerName, other.displayName()));
            if (!t.isEntered(player)) {
                t.entrants.add(new Tournament.Entrant(player, target.getGameProfile().getName(), System.currentTimeMillis()));
            }
            t.withdrawn.remove(player);
        }
        // Stop what was feeding that side first (it gets voided).
        if (s.round > 0) {
            stopTree(srv, t, t.bracket.feeders(s).get(empty == Series.SIDE_A ? 0 : 1));
        }
        t.bracket.fillEmpty(s, empty, player);
        audit(t, admin, s.id, "2 warnings confirmed", player == null ? "auto-advance (BYE)" : "assign " + playerName);
        save(t);
        if (s.isCompleted()) announceResult(srv, t, s);
        announceReady(srv, t);
        checkFinished(srv, t);
        return Result.ok(tr(player == null ? "filled_bye" : "filled_player", s.id, playerName == null ? "" : playerName));
    }

    private static void stopTree(MinecraftServer srv, Tournament t, Series s) {
        if (s.isCompleted()) return;
        for (Series f : t.bracket.feeders(s)) stopTree(srv, t, f);
        stopSeries(srv, t, s);
    }

    public static Result ready(ServerPlayer player, boolean accept) {
        return SeriesRunner.respond(player, accept);
    }

    /** Both answered or the time ran out without both accepting (spec §6). */
    static void onReadyCheckFailed(MinecraftServer srv, Tournament t, Series s, boolean acceptedA, boolean acceptedB) {
        if (!acceptedA && !acceptedB) {
            t.bracket.forfeitBoth(s);
            for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
                if (p.hasPermissions(2)) {
                    p.sendSystemMessage(tr("staff.double_out", t.displayName(), s.id).withStyle(ChatFormatting.RED));
                }
            }
        } else {
            t.bracket.complete(s, acceptedA ? Series.SIDE_A : Series.SIDE_B, "forfeit");
        }
        save(t);
        announceResult(srv, t, s);
        announceReady(srv, t);
        checkFinished(srv, t);
    }

    /** A round of a running series was decided: the bracket shows the score at once. */
    public static void onRoundRecorded(TournamentRound run) {
        Tournament t = TOURNAMENTS.get(run.tournamentId);
        Series s = t == null || t.bracket == null ? null : t.bracket.find(run.seriesId);
        if (s == null) return;
        s.scoreA = run.scoreA;
        s.scoreB = run.scoreB;
        s.rounds = new ArrayList<>(run.records);
        save(t);
    }

    /** The series' duel ended, after the players were restored. {@code cancelled}: no result, back to PENDING. */
    public static void onSeriesEnd(MinecraftServer srv, TournamentRound run, boolean cancelled) {
        BracketSync.onSeriesOver(SeriesKey.of(run.tournamentId, run.seriesId));
        Tournament t = TOURNAMENTS.get(run.tournamentId);
        Series s = t == null || t.bracket == null ? null : t.bracket.find(run.seriesId);
        if (s == null) return;
        if (cancelled || !run.finishing) {
            if (!s.isCompleted()) {
                s.status = Series.Status.PENDING;
                s.scoreA = 0;
                s.scoreB = 0;
                s.rounds.clear();
                s.arena = "";
            }
            save(t);
            for (UUID id : List.of(run.sideA, run.sideB)) {
                ServerPlayer p = srv.getPlayerList().getPlayer(id);
                if (p != null) p.sendSystemMessage(tr("series_cancelled", s.id).withStyle(ChatFormatting.YELLOW));
            }
            return;
        }
        s.scoreA = run.scoreA;
        s.scoreB = run.scoreB;
        s.rounds = new ArrayList<>(run.records);
        if (!s.isCompleted()) {
            t.bracket.complete(s, run.resultSide, run.resultReason);
        }
        save(t);
        announceResult(srv, t, s);
        srv.getPlayerList().broadcastSystemMessage(bracketButton(t), false);
        announceReady(srv, t);
        checkFinished(srv, t);
        SeriesRunner.onSeriesFinished(srv, t, s);
    }

    /** Stops whatever a series is doing (ready check or fight), without a result. */
    private static void stopSeries(MinecraftServer srv, Tournament t, Series s) {
        SeriesRunner.dropCheck(srv, t, s);
        if (s.status == Series.Status.CONFIRMING) {
            s.status = Series.Status.PENDING;
        }
        if (s.status == Series.Status.IN_PROGRESS || s.status == Series.Status.PICKING) {
            DuelManager.abortTournamentSeries(srv, t.id, s.id);
        }
    }

    // ---- players ----

    /** Signs the player up for {@code t}; refused while they are still in another tournament ({@link EntryRule}). */
    public static Result join(ServerPlayer player, @Nullable Tournament t) {
        if (t == null || t.state.isOver()) return Result.fail(tr("error.no_registration"));
        if (t.state != Tournament.State.REGISTRATION) return Result.fail(tr("error.not_taking", t.displayName()));
        if (t.isEntered(player.getUUID())) return Result.fail(tr("error.already_in"));
        if (KickRule.isBanned(t, player.getUUID())) return Result.fail(tr("error.blocked", t.displayName()));
        if (TournamentSpectate.isWatching(player.getUUID())) return Result.fail(tr("watch.busy.joining"));
        Tournament other = EntryRule.blocking(TOURNAMENTS.values(), player.getUUID(), t);
        if (other != null) return Result.fail(tr("error.in_other", other.displayName()));
        int max = t.settings.maxParticipants;
        if (max != 0 && t.entrants.size() >= max) return Result.fail(tr("error.full", max));
        t.entrants.add(new Tournament.Entrant(player.getUUID(), player.getGameProfile().getName(), System.currentTimeMillis()));
        save(t);
        return Result.ok(tr("joined", t.displayName(), t.entrants.size()));
    }

    /** Leaves the player's own tournament. */
    public static Result leave(MinecraftServer srv, ServerPlayer player) {
        return leave(srv, player, of(player.getUUID()));
    }

    public static Result leave(MinecraftServer srv, ServerPlayer player, @Nullable Tournament t) {
        UUID id = player.getUUID();
        if (t == null || t.state.isOver() || !t.isEntered(id) || t.withdrawn.contains(id)) return Result.fail(tr("error.not_entered"));
        if (t.state == Tournament.State.REGISTRATION || t.state == Tournament.State.DRAFT) {
            t.entrants.removeIf(e -> e.id.equals(id));
            save(t);
            return Result.ok(tr("left", t.displayName()));
        }
        // After registration closed, leaving is a technical loss of the current pairing (spec §2).
        t.withdrawn.add(id);
        Series current = t.bracket == null ? null : t.bracket.current(id);
        if (current != null) stopSeries(srv, t, current);
        Series s = t.bracket == null ? null : t.bracket.forfeit(id);
        save(t);
        if (s != null) {
            if (s.isCompleted()) announceResult(srv, t, s);
            announceReady(srv, t);
            checkFinished(srv, t);
        }
        return Result.ok(tr("withdrew", t.displayName()));
    }

    // ---- results and announcements ----

    private static void announceResult(MinecraftServer srv, Tournament t, Series s) {
        if (!s.isCompleted() || s.reason.equals("bye")) return;
        Component line = s.winner == Series.NOBODY
                ? tr("announce.double_out", matchLabel(t, s), t.nameOf(s.a), t.nameOf(s.b))
                : tr("announce.result." + (s.reason.isEmpty() ? "win" : s.reason), matchLabel(t, s),
                        t.nameOf(s.winnerPlayer()), t.nameOf(s.player(Series.other(s.winner))), s.scoreA, s.scoreB);
        srv.getPlayerList().broadcastSystemMessage(line.copy().withStyle(ChatFormatting.YELLOW), false);
    }

    /** Tells the players of every newly playable pairing who they meet next. */
    private static void announceReady(MinecraftServer srv, Tournament t) {
        if (t.bracket == null) return;
        for (Series s : t.bracket.ready()) {
            for (int side : new int[]{Series.SIDE_A, Series.SIDE_B}) {
                ServerPlayer p = srv.getPlayerList().getPlayer(s.player(side));
                if (p != null) {
                    p.sendSystemMessage(tr("next_match", s.id, t.nameOf(s.player(Series.other(side)))).withStyle(ChatFormatting.AQUA));
                }
            }
        }
    }

    private static void checkFinished(MinecraftServer srv, Tournament t) {
        if (t.bracket == null || t.state.isOver()) return;
        Placings.Third third = Placings.third(t.bracket, t.withdrawn, t.settings.thirdPlace);
        // Rounds were tied (or the setting says always): the two semifinal losers play for 3rd.
        if (third.ready() && third.needsMatch() && t.bracket.third == null) {
            Series m = t.bracket.openThird(third.matchA(), third.matchB());
            save(t);
            Placings.Record ra = Placings.record(t.bracket, m.a);
            Placings.Record rb = Placings.record(t.bracket, m.b);
            srv.getPlayerList().broadcastSystemMessage(tr("announce.third_match", t.displayName(), t.nameOf(m.a),
                    ra.toString(), t.nameOf(m.b), rb.toString()).withStyle(ChatFormatting.GOLD).append(" ").append(bracketButton(t)), false);
            announceReady(srv, t);
        } else if (third.ready() && !third.needsMatch() && t.bracket.third != null && !t.bracket.third.isStarted()
                && !t.bracket.third.isCompleted() && !"match".equals(third.how())) {
            t.bracket.third = null;
            save(t);
        }
        if (!t.bracket.isFinished() || !third.ready() || third.needsMatch()) return;
        t.state = Tournament.State.FINISHED;
        t.finishedAt = System.currentTimeMillis();
        t.champion = t.bracket.champion();
        t.second = Placings.second(t.bracket, t.withdrawn);
        t.third = third.third();
        t.fourth = third.fourth();
        t.thirdShared = third.shared();
        t.thirdHow = third.how();
        save(t);
        for (Component line : results(t)) {
            srv.getPlayerList().broadcastSystemMessage(line, false);
        }
        srv.getPlayerList().broadcastSystemMessage(bracketButton(t), false);
        auditPlaces(srv, t);
        for (UUID id : places(t)) {
            ServerPlayer p = srv.getPlayerList().getPlayer(id);
            if (p != null) giveRewards(srv, t, p);
        }
        TournamentMail.deliver(srv, t);
    }

    /** The players with a place (champion, 2nd, 3rd, 4th), without nulls. */
    private static List<UUID> places(Tournament t) {
        List<UUID> out = new ArrayList<>();
        for (UUID id : new UUID[]{t.champion, t.second, t.third, t.fourth}) {
            if (id != null && !out.contains(id)) out.add(id);
        }
        return out;
    }

    /** 1 for the champion, 2–4, or 0. A shared 3rd counts as 3 for both. */
    static int placeOf(Tournament t, UUID id) {
        return RewardMail.placeOf(t, id);
    }

    /** The finish announcement: a title line, then places 1–4 with their round records. */
    public static List<Component> results(Tournament t) {
        List<Component> lines = new ArrayList<>();
        if (t.champion == null) {
            lines.add(tr("announce.no_champion", t.displayName()).withStyle(ChatFormatting.GOLD));
        } else {
            lines.add(tr("announce.champion", t.nameOf(t.champion), t.displayName()).withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
        }
        UUID[] who = {t.champion, t.second, t.third, t.fourth};
        for (int i = 0; i < who.length; i++) {
            if (who[i] == null) continue;
            int place = i == 3 && t.thirdShared ? 3 : i + 1;
            Placings.Record r = t.bracket == null ? new Placings.Record(0, 0) : Placings.record(t.bracket, who[i]);
            MutableComponent line = tr("results.place." + place, t.nameOf(who[i]), r.toString());
            if (place == 3 && !t.thirdHow.isEmpty()) line.append(" ").append(tr("results.how." + t.thirdHow));
            lines.add(line.withStyle(place == 1 ? ChatFormatting.YELLOW : ChatFormatting.GRAY));
        }
        return lines;
    }

    private static void auditPlaces(MinecraftServer srv, Tournament t) {
        StringBuilder sb = new StringBuilder();
        UUID[] who = {t.champion, t.second, t.third, t.fourth};
        for (int i = 0; i < who.length; i++) {
            if (who[i] == null) continue;
            if (sb.length() > 0) sb.append(", ");
            sb.append(i == 3 && t.thirdShared ? 3 : i + 1).append(": ").append(t.nameOf(who[i]));
        }
        EdenBridge.staffAudit(srv, null, "tournament.result", t.champion, t.id + " finished; " + sb
                + (t.thirdHow.isEmpty() ? "" : " (3rd by " + t.thirdHow + ")"));
    }

    private static void onJoin(ServerPlayer player) {
        MinecraftServer srv = server;
        if (srv == null) return;
        SeriesRunner.onJoin(player);
        for (Tournament t : TOURNAMENTS.values()) {
            if (t.state == Tournament.State.FINISHED && placeOf(t, player.getUUID()) > 0) {
                giveRewards(srv, t, player);
            }
            if (t.notifyCancelled.remove(player.getUUID())) {
                player.sendSystemMessage(tr("auto.cancelled_login", t.displayName())
                        .withStyle(ChatFormatting.RED));
                save(t);
            }
        }
        for (Tournament t : open()) {
            if (t.bracket == null || t.withdrawn.contains(player.getUUID())) continue;
            Series s = t.bracket.current(player.getUUID());
            if (s != null && s.status == Series.Status.PENDING) {
                player.sendSystemMessage(tr("next_match", s.id, t.nameOf(s.player(Series.other(s.sideOf(player.getUUID()))))).withStyle(ChatFormatting.AQUA));
            }
        }
        // Registration notices come a few seconds later, not from inside the join event.
        TournamentNotices.queueLogin(player);
    }

    /** The player's place reward ({@code rewardCommand}, {@code rewardCommand2..4}), once. Offline: at their next login. */
    private static void giveRewards(MinecraftServer srv, Tournament t, ServerPlayer player) {
        UUID id = player.getUUID();
        int place = placeOf(t, id);
        if (place == 0) return;
        if (place == 1 ? t.rewardGiven : t.rewarded.contains(id)) return;
        String command = switch (place) {
            case 1 -> t.settings.rewardCommand;
            case 2 -> t.settings.rewardCommand2;
            case 3 -> t.settings.rewardCommand3;
            default -> t.settings.rewardCommand4;
        };
        if (command != null && !command.isBlank()) {
            String name = player.getGameProfile().getName();
            if (!SAFE_NAME.matcher(name).matches() && command.contains("{player}")) {
                // A name that isn't a plain Mojang name could change the command (selectors, quotes): audit H-2.
                DuelsLdMod.LOGGER.warn("[Duels] Tournament {} place {} reward command skipped: unsafe player name {} ({})",
                        t.id, place, name, id);
                EdenBridge.staffAudit(srv, null, "tournament.reward_skipped", id, t.id + " place " + place
                        + ": reward command not run, unsafe player name; give it by hand");
                markRewarded(t, place, id);
                return;
            }
            String line = command.replace("{player}", name).replace("{uuid}", id.toString());
            if (line.startsWith("/")) line = line.substring(1);
            try {
                srv.getCommands().performPrefixedCommand(srv.createCommandSourceStack().withSuppressedOutput(), line);
                DuelsLdMod.LOGGER.info("[Duels] Tournament {} place {} reward for {}: /{}", t.id, place,
                        player.getGameProfile().getName(), line);
            } catch (RuntimeException e) {
                DuelsLdMod.LOGGER.error("[Duels] Tournament {} reward command failed: /{}", t.id, line, e);
            }
        }
        markRewarded(t, place, id);
    }

    /** Plain Mojang player names only; anything else never goes into a console command. */
    private static final java.util.regex.Pattern SAFE_NAME = java.util.regex.Pattern.compile("[A-Za-z0-9_]{1,16}");

    private static void markRewarded(Tournament t, int place, UUID id) {
        if (place == 1) {
            t.rewardGiven = true;
        } else {
            t.rewarded.add(id);
        }
        save(t);
    }

    // ---- chat view of the bracket (the screen comes in T6) ----

    /** [Bracket] for this tournament (runs {@code /duel tournament bracket <id>}). */
    public static Component bracketButton(Tournament t) {
        return tr("button.bracket").withStyle(style -> style.withColor(ChatFormatting.AQUA)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/duel tournament bracket " + t.id))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(t.displayName()))));
    }

    public static List<Component> describe(Tournament t) {
        List<Component> lines = new ArrayList<>();
        lines.add(tr("header", t.displayName(), tr("state." + t.state.name().toLowerCase(java.util.Locale.ROOT)),
                t.entrants.size()).withStyle(ChatFormatting.GOLD));
        if (t.bracket == null) {
            if (!t.entrants.isEmpty()) {
                lines.add(Component.literal(String.join(", ", t.entrants.stream().map(e -> e.name).toList()))
                        .withStyle(ChatFormatting.GRAY));
            }
            return lines;
        }
        int rounds = t.bracket.roundCount();
        for (int r = 0; r < rounds; r++) {
            lines.add(roundName(r, rounds).withStyle(ChatFormatting.YELLOW));
            for (Series s : t.bracket.rounds.get(r)) {
                lines.add(seriesLine(t, s));
            }
        }
        if (t.champion != null) {
            lines.add(tr("champion_line", t.nameOf(t.champion)).withStyle(ChatFormatting.GOLD));
        }
        return lines;
    }

    public static MutableComponent roundName(int round, int rounds) {
        int fromEnd = rounds - 1 - round;
        if (fromEnd == 0) return tr("round.final");
        if (fromEnd == 1) return tr("round.semifinal");
        if (fromEnd == 2) return tr("round.quarterfinal");
        return tr("round.n", round + 1);
    }

    private static Component seriesLine(Tournament t, Series s) {
        MutableComponent line = Component.literal(" " + s.id + "  ").withStyle(ChatFormatting.DARK_GRAY);
        line.append(sideName(t, s, Series.SIDE_A));
        line.append(Component.literal(" " + s.scoreA + " : " + s.scoreB + " ").withStyle(ChatFormatting.WHITE));
        line.append(sideName(t, s, Series.SIDE_B));
        line.append(Component.literal("  "));
        line.append(tr("status." + s.status.name().toLowerCase(java.util.Locale.ROOT)).withStyle(ChatFormatting.GRAY));
        return line;
    }

    private static Component sideName(Tournament t, Series s, int side) {
        if (s.isBye(side)) return tr("bye").withStyle(ChatFormatting.DARK_GRAY);
        UUID id = s.player(side);
        if (id == null) return tr("tbd").withStyle(ChatFormatting.DARK_GRAY);
        MutableComponent name = Component.literal(t.nameOf(id));
        if (s.winner == side) {
            return Component.literal("✓ ").withStyle(ChatFormatting.GREEN).append(name.withStyle(ChatFormatting.GREEN));
        }
        if (s.isForfeit(side) || (s.isCompleted() && s.winner != side)) {
            return name.withStyle(ChatFormatting.GRAY, ChatFormatting.STRIKETHROUGH);
        }
        return name.withStyle(ChatFormatting.WHITE);
    }
}
