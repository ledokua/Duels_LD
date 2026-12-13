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
import net.minecraft.world.item.ItemStack;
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
 * Server side of the bracket screen: who watches which tournament, building {@link BracketView}, live pushes, and the
 * staff actions with spec §4's double warning for Start Match.
 */
public final class BracketSync {
    /** Players with the bracket screen open → the tournament id they watch. */
    private static final Map<UUID, String> WATCHERS = new HashMap<>();
    /** Kits and round of running series ({@link SeriesKey} → live info), for the match boxes. */
    private static final Map<String, Live> LIVE = new HashMap<>();
    /** Staff member → the series their last check_start warned about, and when (the second step must follow). */
    private static final Map<UUID, Pending> PENDING = new HashMap<>();
    private static final long CONFIRM_WINDOW_MS = 120_000L;
    /** Something changed that didn't go through a save (kits lent): push at the next second. */
    private static boolean dirty;

    /** icon: item id (older clients); stack: the icon stack as JSON ({@link RewardItems}), so its look survives. */
    private record Live(int round, String kitA, String iconA, String stackA, String kitB, String iconB, String stackB) {
    }

    private record Pending(String tournament, String series, long at, List<String> options) {
    }

    private BracketSync() {
    }

    public static void registerPayloads() {
        PayloadTypeRegistry.playS2C().register(BracketSyncPayload.TYPE, BracketSyncPayload.CODEC);
        PayloadTypeRegistry.playS2C().register(BracketWarningPayload.TYPE, BracketWarningPayload.CODEC);
        PayloadTypeRegistry.playC2S().register(BracketViewPayload.TYPE, BracketViewPayload.CODEC);
        PayloadTypeRegistry.playC2S().register(BracketActionPayload.TYPE, BracketActionPayload.CODEC);
        PayloadTypeRegistry.playS2C().register(net.ledok.duels_ld.tournament.net.TournamentToastPayload.TYPE,
                net.ledok.duels_ld.tournament.net.TournamentToastPayload.CODEC);
    }

    public static void init() {
        ServerPlayNetworking.registerGlobalReceiver(BracketViewPayload.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            if (payload.subscribe()) {
                // A named tournament (the header switcher), else the one already watched, else own / newest.
                Tournament t = TournamentManager.get(payload.tournament());
                if (t == null) t = TournamentManager.get(WATCHERS.get(player.getUUID()));
                if (t == null) t = TournamentManager.defaultFor(player.getUUID());
                if (t != null) {
                    WATCHERS.put(player.getUUID(), t.id);
                    send(player, t, false);
                }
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
            if (server.getTickCount() % 20 == 0 && !WATCHERS.isEmpty()) {
                boolean all = dirty;
                dirty = false;
                for (String id : new HashSet<>(WATCHERS.values())) {
                    Tournament t = TournamentManager.get(id);
                    if (t != null && (all || hasTimers(t))) pushAll(server, t);
                }
            }
        });
    }

    public static void clear() {
        WATCHERS.clear();
        LIVE.clear();
        PENDING.clear();
    }

    private static boolean hasTimers(Tournament t) {
        for (SeriesRunner.Break b : SeriesRunner.breaks().values()) {
            if (b.tournamentId().equals(t.id)) return true;
        }
        if (t.bracket == null || t.state.isOver()) return false;
        for (List<Series> round : t.bracket.roundsWithThird()) {
            for (Series s : round) {
                if (s.status == Series.Status.CONFIRMING) return true;
            }
        }
        return false;
    }

    /** Opens the screen for a player whose client has Duels 1.11.0+; false = use the chat view. */
    public static boolean open(ServerPlayer player, Tournament t) {
        if (!ServerPlayNetworking.canSend(player, BracketSyncPayload.TYPE)) return false;
        WATCHERS.put(player.getUUID(), t.id);
        send(player, t, true);
        return true;
    }

    /** Something changed: the watchers of that tournament get the new bracket (everyone: the switcher lists change). */
    static void changed(MinecraftServer server, Tournament t) {
        if (WATCHERS.isEmpty()) return;
        pushAll(server, t);
        // Another tournament's state or name changed: the others' switchers show it on the next second.
        if (WATCHERS.values().stream().anyMatch(id -> !id.equals(t.id))) dirty = true;
    }

    private static void pushAll(MinecraftServer server, Tournament t) {
        for (Map.Entry<UUID, String> e : new ArrayList<>(WATCHERS.entrySet())) {
            if (!e.getValue().equals(t.id)) continue;
            ServerPlayer p = server.getPlayerList().getPlayer(e.getKey());
            if (p == null) {
                WATCHERS.remove(e.getKey());
            } else {
                send(p, t, false);
            }
        }
    }

    private static void send(ServerPlayer player, Tournament t, boolean open) {
        ServerPlayNetworking.send(player, new BracketSyncPayload(open, build(t, player).toJson()));
    }

    /** Something shown changed without a save (spectator counts): push at the next second. */
    static void markDirty() {
        dirty = true;
    }

    /** A round's kits were lent: the match box shows them. */
    public static void onRoundLive(MinecraftServer server, TournamentRound run, String kitA, ItemStack iconA, String kitB,
                                   ItemStack iconB) {
        LIVE.put(SeriesKey.of(run.tournamentId, run.seriesId), new Live(run.round, kitA, itemId(iconA),
                stackJson(server, iconA), kitB, itemId(iconB), stackJson(server, iconB)));
        dirty = true;
    }

    private static String itemId(ItemStack stack) {
        return stack.isEmpty() ? "" : net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }

    private static String stackJson(MinecraftServer server, ItemStack stack) {
        String json = RewardItems.encode(stack, server.registryAccess());
        return json == null ? "" : json;
    }

    static void onSeriesOver(String seriesKey) {
        LIVE.remove(seriesKey);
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
        // The header switcher: every open tournament players can see (drafts only for staff), plus this one.
        for (Tournament x : TournamentManager.open()) {
            if (x.state == Tournament.State.DRAFT && !v.staff && !x.id.equals(t.id)) continue;
            v.tournaments.add(choice(x));
        }
        if (v.tournaments.stream().noneMatch(c -> c.id.equals(t.id))) v.tournaments.add(0, choice(t));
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
            for (Series s : round) out.add(match(t, s, now));
            v.rounds.add(out);
        }
        if (t.bracket.third != null) v.thirdPlace = match(t, t.bracket.third, now);
        if (t.state == Tournament.State.FINISHED) {
            UUID[] who = {t.champion, t.second, t.third, t.fourth};
            for (int i = 0; i < who.length; i++) {
                if (who[i] == null) continue;
                BracketView.Placing p = new BracketView.Placing();
                p.place = i == 3 && t.thirdShared ? 3 : i + 1;
                p.name = t.nameOf(who[i]);
                p.uuid = who[i].toString();
                p.record = Placings.record(t.bracket, who[i]).toString();
                v.placings.add(p);
            }
            v.thirdHow = t.thirdHow;
        }
        return v;
    }

    private static BracketView.Choice choice(Tournament t) {
        BracketView.Choice c = new BracketView.Choice();
        c.id = t.id;
        c.name = t.displayName();
        c.state = t.state.name();
        return c;
    }

    private static BracketView.Match match(Tournament t, Series s, long now) {
        BracketView.Match m = new BracketView.Match();
        m.id = s.id;
        m.round = s.round;
        m.index = s.index;
        m.status = s.status.name();
        m.winner = s.winner;
        m.reason = s.reason;
        m.arena = s.arena == null ? "" : s.arena;
        m.canRestart = !t.state.isOver() && t.bracket.canReopen(s) && (s.isStarted() || s.isCompleted());
        Live live = LIVE.get(SeriesKey.of(t, s));
        if (s.status == Series.Status.IN_PROGRESS || s.status == Series.Status.PICKING) {
            m.spectators = TournamentSpectate.count(t.id, s.id);
        }
        if (s.status == Series.Status.IN_PROGRESS) {
            m.liveRound = live != null ? live.round : Math.max(1, s.rounds.size() + 1);
        }
        if (s.status == Series.Status.CONFIRMING) {
            m.readySecondsLeft = (int) Math.max(0, (SeriesRunner.readyDeadline(SeriesKey.of(t, s)) - now + 999) / 1000);
        }
        m.a = side(t, s, Series.SIDE_A, live);
        m.b = side(t, s, Series.SIDE_B, live);
        return m;
    }

    private static BracketView.Side side(Tournament t, Series s, int side, @Nullable Live live) {
        BracketView.Side out = new BracketView.Side();
        out.bye = s.isBye(side);
        UUID id = s.player(side);
        if (id != null) {
            out.name = t.nameOf(id);
            out.uuid = id.toString();
            if (t.bracket != null) out.record = Placings.record(t.bracket, id).toString();
        }
        out.out = s.isForfeit(side) || t.withdrawn.contains(id);
        out.score = side == Series.SIDE_A ? s.scoreA : s.scoreB;
        if (live != null && s.status == Series.Status.IN_PROGRESS) {
            out.kit = side == Series.SIDE_A ? live.kitA : live.kitB;
            out.kitIcon = side == Series.SIDE_A ? live.iconA : live.iconB;
            out.kitIconStack = side == Series.SIDE_A ? live.stackA : live.stackB;
        }
        return out;
    }

    // ---- staff actions ----

    private static void onAction(ServerPlayer player, BracketActionPayload p) {
        if (p.action().equals("watch")) {
            // Anyone may watch (1.17.0); everything else here is staff only.
            Tournament watched = TournamentManager.get(p.tournament());
            if (watched == null) watched = TournamentManager.get(WATCHERS.get(player.getUUID()));
            TournamentManager.Result r = TournamentSpectate.watch(player, watched, p.series());
            player.sendSystemMessage(r.message().copy().withStyle(r.ok() ? ChatFormatting.GREEN : ChatFormatting.RED));
            if (r.ok()) player.closeContainer();
            return;
        }
        if (!StaffRights.isStaff(player)) return;
        MinecraftServer server = player.server;
        // The tournament on the screen; older clients don't send it: the one this player watches.
        Tournament t = TournamentManager.get(p.tournament());
        if (t == null) t = TournamentManager.get(WATCHERS.get(player.getUUID()));
        if (t == null) t = TournamentManager.single();
        TournamentManager.Result result = switch (p.action()) {
            case "check_start" -> checkStart(server, player, t, p.series());
            case "start" -> confirmedStart(server, player, t, p.series(), p.arg());
            case "award" -> TournamentManager.award(server, player, t, p.series(), p.side(), "bracket");
            case "restart" -> TournamentManager.restart(player, t, p.series(), "bracket");
            case "dq" -> disqualify(server, player, t, p.series(), p.side());
            case "pause" -> TournamentManager.pause(server, player, t, true);
            case "resume" -> TournamentManager.pause(server, player, t, false);
            default -> null;
        };
        if (result != null) {
            player.sendSystemMessage(result.message().copy().withStyle(result.ok() ? ChatFormatting.GREEN : ChatFormatting.RED));
        }
    }

    private static TournamentManager.Result disqualify(MinecraftServer server, ServerPlayer admin, @Nullable Tournament t,
                                                       String seriesId, int side) {
        Series s = t == null || t.bracket == null ? null : t.bracket.find(seriesId);
        UUID id = s == null ? null : s.player(side);
        if (id == null) return TournamentManager.Result.fail(Component.translatable("duels_ld.tournament.error.side_empty", seriesId));
        return TournamentManager.disqualify(server, admin, t, id, "bracket");
    }

    /** Start Match: start now when nothing is wrong, else send the warning (step 1 of 2) and wait for the choice. */
    @Nullable
    private static TournamentManager.Result checkStart(MinecraftServer server, ServerPlayer admin, @Nullable Tournament t,
                                                       String seriesId) {
        Series s = t == null || t.bracket == null ? null : t.bracket.find(seriesId);
        if (s == null) return TournamentManager.Result.fail(Component.translatable("duels_ld.tournament.error.no_series", seriesId));
        List<SeriesRunner.Problem> problems = SeriesRunner.check(server, t, s);
        if (problems.isEmpty()) {
            return TournamentManager.start(server, admin, t, seriesId, false, "");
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
        PENDING.put(admin.getUUID(), new Pending(t.id, seriesId, System.currentTimeMillis(), List.copyOf(options)));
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

    private static TournamentManager.Result confirmedStart(MinecraftServer server, ServerPlayer admin, @Nullable Tournament t,
                                                           String seriesId, String arg) {
        Pending pending = PENDING.remove(admin.getUUID());
        String choice = arg.startsWith("assign:") ? "assign" : arg;
        if (pending == null || t == null || !pending.tournament().equals(t.id) || !pending.series().equals(seriesId)
                || System.currentTimeMillis() - pending.at() > CONFIRM_WINDOW_MS || !pending.options().contains(choice)) {
            return TournamentManager.Result.fail(Component.translatable("duels_ld.tournament.warn.expired"));
        }
        return switch (choice) {
            case "force" -> TournamentManager.start(server, admin, t, seriesId, true, "bracket: forced after 2 warnings");
            case "bye" -> TournamentManager.fillSlot(server, admin, t, seriesId, null);
            case "assign" -> TournamentManager.fillSlot(server, admin, t, seriesId, arg.substring("assign:".length()).trim());
            default -> TournamentManager.Result.fail(Component.translatable("duels_ld.tournament.warn.expired"));
        };
    }
}
