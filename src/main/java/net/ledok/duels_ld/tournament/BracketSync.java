package net.ledok.duels_ld.tournament;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.ledok.duels_ld.tournament.net.BracketActionPayload;
import net.ledok.duels_ld.tournament.net.BracketSyncPayload;
import net.ledok.duels_ld.tournament.net.BracketViewPayload;
import net.ledok.duels_ld.tournament.net.BracketWarningPayload;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Server side of the bracket screen: who watches it, building {@link BracketView}, live pushes, and the staff actions
 * with spec §4's double warning for Start Match.
 */
public final class BracketSync {
    /** Players with the bracket screen open. */
    private static final Set<UUID> WATCHERS = new HashSet<>();
    /** Kits and round of running series (series id → live info), for the match boxes. */
    private static final Map<String, Live> LIVE = new HashMap<>();
    /** Staff member → the series their last check_start warned about, and when (the second step must follow). */
    private static final Map<UUID, Pending> PENDING = new HashMap<>();
    private static final long CONFIRM_WINDOW_MS = 120_000L;
    /** Something changed that didn't go through a save (kits lent): push at the next second. */
    private static boolean dirty;

    private record Live(int round, String kitA, String iconA, String kitB, String iconB) {
    }

    private record Pending(String series, long at, List<String> options) {
    }

    private BracketSync() {
    }

    public static void registerPayloads() {
        PayloadTypeRegistry.playS2C().register(BracketSyncPayload.TYPE, BracketSyncPayload.CODEC);
        PayloadTypeRegistry.playS2C().register(BracketWarningPayload.TYPE, BracketWarningPayload.CODEC);
        PayloadTypeRegistry.playC2S().register(BracketViewPayload.TYPE, BracketViewPayload.CODEC);
        PayloadTypeRegistry.playC2S().register(BracketActionPayload.TYPE, BracketActionPayload.CODEC);
    }

    public static void init() {
        ServerPlayNetworking.registerGlobalReceiver(BracketViewPayload.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            if (payload.subscribe()) {
                WATCHERS.add(player.getUUID());
                Tournament t = TournamentManager.latest();
                if (t != null) send(player, t, false);
            } else {
                WATCHERS.remove(player.getUUID());
            }
        });
        ServerPlayNetworking.registerGlobalReceiver(BracketActionPayload.TYPE, (payload, context) ->
                onAction(context.player(), payload));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            WATCHERS.remove(handler.getPlayer().getUUID());
            PENDING.remove(handler.getPlayer().getUUID());
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (server.getTickCount() % 20 == 0 && !WATCHERS.isEmpty() && (dirty || hasTimers())) {
                dirty = false;
                Tournament t = TournamentManager.latest();
                if (t != null) pushAll(server, t);
            }
        });
    }

    public static void clear() {
        WATCHERS.clear();
        LIVE.clear();
        PENDING.clear();
    }

    private static boolean hasTimers() {
        if (!SeriesRunner.breaks().isEmpty()) return true;
        Tournament t = TournamentManager.active();
        if (t == null || t.bracket == null) return false;
        for (List<Series> round : t.bracket.rounds) {
            for (Series s : round) {
                if (s.status == Series.Status.CONFIRMING) return true;
            }
        }
        return false;
    }

    /** Opens the screen for a player whose client has Duels 1.11.0+; false = use the chat view. */
    public static boolean open(ServerPlayer player, Tournament t) {
        if (!ServerPlayNetworking.canSend(player, BracketSyncPayload.TYPE)) return false;
        WATCHERS.add(player.getUUID());
        send(player, t, true);
        return true;
    }

    /** Something changed: every watcher gets the new bracket. */
    static void changed(MinecraftServer server, Tournament t) {
        if (!WATCHERS.isEmpty()) pushAll(server, t);
    }

    private static void pushAll(MinecraftServer server, Tournament t) {
        for (UUID id : new ArrayList<>(WATCHERS)) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p == null) {
                WATCHERS.remove(id);
            } else {
                send(p, t, false);
            }
        }
    }

    private static void send(ServerPlayer player, Tournament t, boolean open) {
        ServerPlayNetworking.send(player, new BracketSyncPayload(open, build(t, player).toJson()));
    }

    /** A round's kits were lent: the match box shows them. */
    public static void onRoundLive(TournamentRound run, String kitA, String iconA, String kitB, String iconB) {
        LIVE.put(run.seriesId, new Live(run.round, kitA, iconA, kitB, iconB));
        dirty = true;
    }

    static void onSeriesOver(String seriesId) {
        LIVE.remove(seriesId);
    }

    static BracketView build(Tournament t, ServerPlayer viewer) {
        BracketView v = new BracketView();
        v.tournamentId = t.id;
        v.name = t.displayName();
        v.state = t.state.name();
        v.bestOf = t.settings.bestOf;
        v.auto = t.settings.launchMode == TournamentSettings.LaunchMode.AUTO;
        v.paused = t.state == Tournament.State.PAUSED;
        v.staff = StaffRights.isStaff(viewer);
        v.viewer = viewer.getUUID().toString();
        v.champion = t.champion == null ? "" : t.nameOf(t.champion);
        v.entrants = t.entrants.size();
        long now = System.currentTimeMillis();
        for (Map.Entry<String, SeriesRunner.Break> e : SeriesRunner.breaks().entrySet()) {
            if (!e.getValue().tournamentId().equals(t.id)) continue;
            BracketView.ArenaBreak b = new BracketView.ArenaBreak();
            b.arena = e.getKey();
            b.secondsLeft = (int) Math.max(0, (e.getValue().endsAt() - now + 999) / 1000);
            b.nextSeries = e.getValue().nextSeries();
            v.breaks.add(b);
        }
        if (t.bracket == null) return v;
        for (List<Series> round : t.bracket.rounds) {
            List<BracketView.Match> out = new ArrayList<>();
            for (Series s : round) {
                BracketView.Match m = new BracketView.Match();
                m.id = s.id;
                m.round = s.round;
                m.index = s.index;
                m.status = s.status.name();
                m.winner = s.winner;
                m.reason = s.reason;
                m.arena = s.arena == null ? "" : s.arena;
                m.canRestart = !t.state.isOver() && t.bracket.canReopen(s) && (s.isStarted() || s.isCompleted());
                Live live = LIVE.get(s.id);
                if (s.status == Series.Status.IN_PROGRESS) {
                    m.liveRound = live != null ? live.round : Math.max(1, s.rounds.size() + 1);
                }
                if (s.status == Series.Status.CONFIRMING) {
                    m.readySecondsLeft = (int) Math.max(0, (SeriesRunner.readyDeadline(s.id) - now + 999) / 1000);
                }
                m.a = side(t, s, Series.SIDE_A, live);
                m.b = side(t, s, Series.SIDE_B, live);
                out.add(m);
            }
            v.rounds.add(out);
        }
        return v;
    }

    private static BracketView.Side side(Tournament t, Series s, int side, @Nullable Live live) {
        BracketView.Side out = new BracketView.Side();
        out.bye = s.isBye(side);
        UUID id = s.player(side);
        if (id != null) {
            out.name = t.nameOf(id);
            out.uuid = id.toString();
        }
        out.out = s.isForfeit(side) || t.withdrawn.contains(id);
        out.score = side == Series.SIDE_A ? s.scoreA : s.scoreB;
        if (live != null && s.status == Series.Status.IN_PROGRESS) {
            out.kit = side == Series.SIDE_A ? live.kitA : live.kitB;
            out.kitIcon = side == Series.SIDE_A ? live.iconA : live.iconB;
        }
        return out;
    }

    // ---- staff actions ----

    private static void onAction(ServerPlayer player, BracketActionPayload p) {
        if (!StaffRights.isStaff(player)) return;
        MinecraftServer server = player.server;
        TournamentManager.Result result = switch (p.action()) {
            case "check_start" -> checkStart(server, player, p.series());
            case "start" -> confirmedStart(server, player, p.series(), p.arg());
            case "award" -> TournamentManager.award(server, player, p.series(), p.side(), "bracket");
            case "restart" -> TournamentManager.restart(player, p.series(), "bracket");
            case "dq" -> disqualify(server, player, p.series(), p.side());
            case "pause" -> TournamentManager.pause(server, player, true);
            case "resume" -> TournamentManager.pause(server, player, false);
            default -> null;
        };
        if (result != null) {
            player.sendSystemMessage(result.message().copy().withStyle(result.ok() ? ChatFormatting.GREEN : ChatFormatting.RED));
        }
    }

    private static TournamentManager.Result disqualify(MinecraftServer server, ServerPlayer admin, String seriesId, int side) {
        Tournament t = TournamentManager.active();
        Series s = t == null || t.bracket == null ? null : t.bracket.find(seriesId);
        UUID id = s == null ? null : s.player(side);
        if (id == null) return TournamentManager.Result.fail(Component.translatable("duels_ld.tournament.error.side_empty", seriesId));
        return TournamentManager.disqualify(server, admin, id, "bracket");
    }

    /** Start Match: start now when nothing is wrong, else send the warning (step 1 of 2) and wait for the choice. */
    @Nullable
    private static TournamentManager.Result checkStart(MinecraftServer server, ServerPlayer admin, String seriesId) {
        Tournament t = TournamentManager.active();
        Series s = t == null || t.bracket == null ? null : t.bracket.find(seriesId);
        if (s == null) return TournamentManager.Result.fail(Component.translatable("duels_ld.tournament.error.no_series", seriesId));
        List<SeriesRunner.Problem> problems = SeriesRunner.check(server, t, s);
        if (problems.isEmpty()) {
            return TournamentManager.start(server, admin, seriesId, false, "");
        }
        List<Component> reasons = new ArrayList<>();
        for (SeriesRunner.Problem problem : problems) {
            reasons.add(reason(t, s, problem));
        }
        List<String> options = new ArrayList<>();
        String present = "";
        boolean onlyOne = problems.contains(SeriesRunner.Problem.INCOMPLETE) && !s.isCompleted()
                && ((s.a != null) != (s.b != null)) && !s.isKnown(s.a == null ? Series.SIDE_A : Series.SIDE_B);
        if (onlyOne) {
            options.add("bye");
            options.add("assign");
            present = t.nameOf(s.a != null ? s.a : s.b);
        } else if (problems.stream().allMatch(pr -> pr.forceable)) {
            options.add("force");
        }
        PENDING.put(admin.getUUID(), new Pending(seriesId, System.currentTimeMillis(), List.copyOf(options)));
        ServerPlayNetworking.send(admin, new BracketWarningPayload(seriesId, reasons, options, present));
        return null;
    }

    /** The exact reason for warning 1/2 (spec §4 example: "Only Player 1 is present…"). */
    private static Component reason(Tournament t, Series s, SeriesRunner.Problem problem) {
        String key = "duels_ld.tournament.warn." + problem.name().toLowerCase(Locale.ROOT);
        if (problem == SeriesRunner.Problem.INCOMPLETE) {
            if (s.a == null && s.b == null) return Component.translatable(key + ".empty");
            if (s.isBye(Series.SIDE_A) || s.isBye(Series.SIDE_B)) return Component.translatable(key + ".bye");
            return Component.translatable(key + ".one", t.nameOf(s.a != null ? s.a : s.b));
        }
        return Component.translatable(key, t.nameOf(s.a), t.nameOf(s.b));
    }

    private static TournamentManager.Result confirmedStart(MinecraftServer server, ServerPlayer admin, String seriesId, String arg) {
        Pending pending = PENDING.remove(admin.getUUID());
        String choice = arg.startsWith("assign:") ? "assign" : arg;
        if (pending == null || !pending.series().equals(seriesId)
                || System.currentTimeMillis() - pending.at() > CONFIRM_WINDOW_MS || !pending.options().contains(choice)) {
            return TournamentManager.Result.fail(Component.translatable("duels_ld.tournament.warn.expired"));
        }
        return switch (choice) {
            case "force" -> TournamentManager.start(server, admin, seriesId, true, "bracket: forced after 2 warnings");
            case "bye" -> TournamentManager.fillSlot(server, admin, seriesId, null);
            case "assign" -> TournamentManager.fillSlot(server, admin, seriesId, arg.substring("assign:".length()).trim());
            default -> TournamentManager.Result.fail(Component.translatable("duels_ld.tournament.warn.expired"));
        };
    }
}
