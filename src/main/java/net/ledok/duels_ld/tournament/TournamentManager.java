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
 * Server side of tournaments (phase T1): create, settings, registration, seeding, staff results, the end.
 *
 * <p>Only one tournament is open (not finished or cancelled) at a time. Every change is saved at once
 * ({@link TournamentStore}). Fights come in T3; until then results are set by staff ({@code award}).
 */
public final class TournamentManager {
    private static final Map<String, Tournament> TOURNAMENTS = new LinkedHashMap<>();
    @Nullable private static TournamentStore store;
    @Nullable private static MinecraftServer server;

    private TournamentManager() {
    }

    public static void init() {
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
        AdminSync.init();
        EdenBridge.registerModerationSection(AdminSync.SECTION_ID, StaffRights.NODE);
        ServerLifecycleEvents.SERVER_STOPPED.register(srv -> {
            SeriesRunner.clear();
            BracketSync.clear();
            AdminSync.clear();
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

    /** The tournament that isn't finished or cancelled, or null. */
    @Nullable
    public static Tournament active() {
        for (Tournament t : TOURNAMENTS.values()) {
            if (!t.state.isOver()) return t;
        }
        return null;
    }

    @Nullable
    public static Tournament get(String id) {
        return TOURNAMENTS.get(id);
    }

    /** The newest tournament (active, else the last finished one), for the read-only bracket. */
    @Nullable
    public static Tournament latest() {
        Tournament active = active();
        if (active != null) return active;
        Tournament last = null;
        for (Tournament t : TOURNAMENTS.values()) {
            if (last == null || t.createdAt >= last.createdAt) last = t;
        }
        return last;
    }

    public static List<Tournament> all() {
        return new ArrayList<>(TOURNAMENTS.values());
    }

    /** The player is signed up for the open tournament and still in it (not out, not withdrawn). */
    public static boolean isCompeting(UUID player) {
        Tournament t = active();
        if (t == null || !t.isEntered(player) || t.withdrawn.contains(player)) return false;
        return t.bracket == null || t.bracket.current(player) != null;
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
        for (List<Series> round : t.bracket.rounds) {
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
        Tournament open = active();
        if (open != null) return Result.fail(tr("error.already_open", open.displayName()));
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
        return Result.ok(tr("created", t.displayName(), t.id));
    }

    /** Kits at the tournament's level, or -1 when Eden's presets aren't available (the ban rule is then skipped). */
    public static int kitCount(TournamentSettings settings) {
        return EdenBridge.rentalAvailable() ? EdenBridge.rentalPresets(settings.level).size() : -1;
    }

    public static Result set(String key, String value) {
        return set(null, key, value);
    }

    /** As {@link #set(String, String)}; a change while the tournament runs goes to the audit list. */
    public static Result set(@Nullable ServerPlayer admin, String key, String value) {
        Tournament t = active();
        if (t == null) return Result.fail(tr("error.none"));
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
        if (t.state == Tournament.State.RUNNING || t.state == Tournament.State.PAUSED) {
            audit(t, admin, "-", "", "set " + key + " = " + SettingsEditor.values(edited).getOrDefault(key, value));
        }
        save(t);
        return Result.ok(tr("set", key, SettingsEditor.values(edited).getOrDefault(key, value)));
    }

    /** Settings that can change while the tournament runs (Auto-Mode and arenas). */
    private static final List<String> LIVE_KEYS = List.of("launchMode", "breakSeconds", "activeArenas", "arenas");

    static boolean isLiveKey(String key) {
        return LIVE_KEYS.stream().anyMatch(k -> k.equalsIgnoreCase(key));
    }

    /** Staff: pause or resume Auto-Mode (series already running finish). */
    public static Result pause(MinecraftServer srv, @Nullable ServerPlayer admin, boolean pause) {
        Tournament t = active();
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

    public static Result open(MinecraftServer srv) {
        Tournament t = active();
        if (t == null) return Result.fail(tr("error.none"));
        if (t.state != Tournament.State.DRAFT) return Result.fail(tr("error.not_draft"));
        List<String> problems = t.settings.validate(kitCount(t.settings));
        if (!problems.isEmpty()) return Result.fail(tr("invalid." + problems.get(0)));
        t.state = Tournament.State.REGISTRATION;
        save(t);
        srv.getPlayerList().broadcastSystemMessage(registrationAnnouncement(t), false);
        return Result.ok(tr("opened", t.displayName()));
    }

    private static Component registrationAnnouncement(Tournament t) {
        TournamentSettings s = t.settings;
        MutableComponent limit = s.maxParticipants == 0 ? tr("limit.unlimited") : Component.literal(String.valueOf(s.maxParticipants));
        MutableComponent join = tr("button.join").withStyle(style -> style.withColor(ChatFormatting.GREEN).withBold(true)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/duel tournament join"))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, tr("button.join.hover"))));
        return tr("announce.open", t.displayName(), "Bo" + s.bestOf, limit)
                .withStyle(ChatFormatting.GOLD).append(" ").append(join);
    }

    public static Result close(MinecraftServer srv) {
        Tournament t = active();
        if (t == null) return Result.fail(tr("error.none"));
        if (t.state != Tournament.State.REGISTRATION) return Result.fail(tr("error.not_registration"));
        if (t.entrants.size() < 2) return Result.fail(tr("error.too_few", t.entrants.size()));
        if (t.settings.minPlayers > 0 && t.entrants.size() < t.settings.minPlayers) {
            return Result.fail(tr("error.below_min", t.entrants.size(), t.settings.minPlayers));
        }
        t.seed = System.nanoTime() ^ t.createdAt;
        t.bracket = Bracket.seed(t.entrantIds(), t.seed);
        t.state = Tournament.State.RUNNING;
        save(t);
        srv.getPlayerList().broadcastSystemMessage(
                tr("announce.closed", t.displayName(), t.entrants.size(), t.bracket.size).withStyle(ChatFormatting.GOLD)
                        .append(" ").append(bracketButton()), false);
        announceReady(srv, t);
        checkFinished(srv, t);
        return Result.ok(tr("seeded", t.bracket.size, t.bracket.roundCount()));
    }

    public static Result cancel(MinecraftServer srv) {
        Tournament t = active();
        if (t == null) return Result.fail(tr("error.none"));
        if (t.bracket != null) {
            for (List<Series> round : t.bracket.rounds) {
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
    public static Result award(MinecraftServer srv, @Nullable ServerPlayer admin, String seriesId, int side, String reason) {
        Tournament t = running();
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
    public static Result restart(@Nullable ServerPlayer admin, String seriesId, String reason) {
        Tournament t = running();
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
    public static Result disqualify(MinecraftServer srv, @Nullable ServerPlayer admin, UUID player, String reason) {
        Tournament t = running();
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
    private static Tournament running() {
        Tournament t = active();
        return t != null && t.bracket != null
                && (t.state == Tournament.State.RUNNING || t.state == Tournament.State.PAUSED) ? t : null;
    }

    private static void audit(Tournament t, @Nullable ServerPlayer admin, String series, String reason, String action) {
        UUID id = admin != null ? admin.getUUID() : new UUID(0, 0);
        String name = admin != null ? admin.getGameProfile().getName() : "console";
        t.audit.add(new Tournament.AuditEntry(System.currentTimeMillis(), id, name, series, reason, action));
        DuelsLdMod.LOGGER.info("[Duels] Tournament {} audit: {} {} on {} ({})", t.id, name, action, series, reason);
        if (server != null) {
            String verb = action.split(" ", 2)[0].toLowerCase(java.util.Locale.ROOT);
            String detail = t.id + " " + series + ": " + action + (reason == null || reason.isEmpty() ? "" : " (" + reason + ")");
            EdenBridge.staffAudit(server, admin, "tournament." + verb, null, detail);
        }
    }

    // ---- series in the arena ----

    /** Staff: start a series (the ready check). {@code force} skips the problems that can be overridden (audited). */
    public static Result start(MinecraftServer srv, @Nullable ServerPlayer admin, String seriesId, boolean force, String reason) {
        Tournament t = running();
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
    public static Result fillSlot(MinecraftServer srv, @Nullable ServerPlayer admin, String seriesId, @Nullable String playerName) {
        Tournament t = running();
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
            if (t.bracket.current(player) != null || DuelManager.isInDuel(target)) {
                return Result.fail(tr("error.player_competing", playerName));
            }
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
        BracketSync.onSeriesOver(run.seriesId);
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
        srv.getPlayerList().broadcastSystemMessage(bracketButton(), false);
        announceReady(srv, t);
        checkFinished(srv, t);
        SeriesRunner.onSeriesFinished(srv, t, s);
    }

    /** Stops whatever a series is doing (ready check or fight), without a result. */
    private static void stopSeries(MinecraftServer srv, Tournament t, Series s) {
        SeriesRunner.dropCheck(srv, s);
        if (s.status == Series.Status.CONFIRMING) {
            s.status = Series.Status.PENDING;
        }
        if (s.status == Series.Status.IN_PROGRESS || s.status == Series.Status.PICKING) {
            DuelManager.abortTournamentSeries(srv, t.id, s.id);
        }
    }

    // ---- players ----

    public static Result join(ServerPlayer player) {
        Tournament t = active();
        if (t == null || t.state != Tournament.State.REGISTRATION) return Result.fail(tr("error.no_registration"));
        if (t.isEntered(player.getUUID())) return Result.fail(tr("error.already_in"));
        int max = t.settings.maxParticipants;
        if (max != 0 && t.entrants.size() >= max) return Result.fail(tr("error.full", max));
        t.entrants.add(new Tournament.Entrant(player.getUUID(), player.getGameProfile().getName(), System.currentTimeMillis()));
        save(t);
        return Result.ok(tr("joined", t.displayName(), t.entrants.size()));
    }

    public static Result leave(MinecraftServer srv, ServerPlayer player) {
        Tournament t = active();
        UUID id = player.getUUID();
        if (t == null || !t.isEntered(id) || t.withdrawn.contains(id)) return Result.fail(tr("error.not_entered"));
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
                ? tr("announce.double_out", s.id, t.nameOf(s.a), t.nameOf(s.b))
                : tr("announce.result." + (s.reason.isEmpty() ? "win" : s.reason), s.id,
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
        if (t.bracket == null || !t.bracket.isFinished() || t.state.isOver()) return;
        t.state = Tournament.State.FINISHED;
        t.finishedAt = System.currentTimeMillis();
        t.champion = t.bracket.champion();
        save(t);
        if (t.champion == null) {
            srv.getPlayerList().broadcastSystemMessage(tr("announce.no_champion", t.displayName()).withStyle(ChatFormatting.GOLD), false);
            return;
        }
        srv.getPlayerList().broadcastSystemMessage(
                tr("announce.champion", t.nameOf(t.champion), t.displayName()).withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD), false);
        ServerPlayer champion = srv.getPlayerList().getPlayer(t.champion);
        if (champion != null) giveReward(srv, t, champion);
    }

    private static void onJoin(ServerPlayer player) {
        MinecraftServer srv = server;
        if (srv == null) return;
        SeriesRunner.onJoin(player);
        for (Tournament t : TOURNAMENTS.values()) {
            if (t.state == Tournament.State.FINISHED && player.getUUID().equals(t.champion) && !t.rewardGiven) {
                giveReward(srv, t, player);
            }
            if (t.notifyCancelled.remove(player.getUUID())) {
                player.sendSystemMessage(tr("auto.cancelled_login", t.displayName())
                        .withStyle(ChatFormatting.RED));
                save(t);
            }
        }
        Tournament t = active();
        if (t != null && t.bracket != null) {
            Series s = t.bracket.current(player.getUUID());
            if (s != null && s.status == Series.Status.PENDING) {
                player.sendSystemMessage(tr("next_match", s.id, t.nameOf(s.player(Series.other(s.sideOf(player.getUUID()))))).withStyle(ChatFormatting.AQUA));
            }
        }
    }

    private static void giveReward(MinecraftServer srv, Tournament t, ServerPlayer champion) {
        String command = t.settings.rewardCommand;
        if (command == null || command.isBlank()) {
            t.rewardGiven = true;
            save(t);
            return;
        }
        String line = command.replace("{player}", champion.getGameProfile().getName());
        if (line.startsWith("/")) line = line.substring(1);
        try {
            srv.getCommands().performPrefixedCommand(srv.createCommandSourceStack().withSuppressedOutput(), line);
            DuelsLdMod.LOGGER.info("[Duels] Tournament {} reward for {}: /{}", t.id, champion.getGameProfile().getName(), line);
        } catch (RuntimeException e) {
            DuelsLdMod.LOGGER.error("[Duels] Tournament {} reward command failed: /{}", t.id, line, e);
        }
        t.rewardGiven = true;
        save(t);
    }

    // ---- chat view of the bracket (the screen comes in T6) ----

    public static Component bracketButton() {
        return tr("button.bracket").withStyle(style -> style.withColor(ChatFormatting.AQUA)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/duel tournament bracket")));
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
