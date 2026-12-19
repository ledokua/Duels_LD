package net.ledok.duels_ld.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.ledok.duels_ld.tournament.Series;
import net.ledok.duels_ld.tournament.SettingsEditor;
import net.ledok.duels_ld.tournament.Tournament;
import net.ledok.duels_ld.tournament.TournamentManager;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.GameProfileArgument;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * {@code /duel tournament …}. Players: join [id], leave, bracket [id], chat [id], ready accept|decline, watch &lt;match&gt;
 * [id], unwatch. Staff
 * (permission 2 or the staff node): create, admin, and the tournament commands (settings, set, rewarditem, open, close,
 * cancel, pause, resume, start [force], award, restart, dq, kick &lt;player&gt; [block] [reason], unblock &lt;player&gt;). Several tournaments may be open: a staff command takes the
 * tournament id first ({@code /duel tournament t3 open}); without it, it works when exactly one is open. Brigadier
 * merges this into the existing {@code /duel} node.
 */
public final class TournamentCommand {
    private TournamentCommand() {
    }

    /** Where a staff command finds its tournament: the id argument, or the only open one. */
    private interface Target {
        /** The tournament, or null after a failure message was sent. */
        @Nullable
        Tournament get(CommandContext<CommandSourceStack> ctx);
    }

    private static final Target BY_ID = ctx -> {
        String id = StringArgumentType.getString(ctx, "id");
        Tournament t = TournamentManager.get(id);
        if (t == null) ctx.getSource().sendFailure(Component.translatable("duels_ld.tournament.error.unknown_id", id));
        return t;
    };

    private static final Target ONLY_OPEN = ctx -> {
        List<Tournament> open = TournamentManager.open();
        if (open.size() == 1) return open.get(0);
        if (open.isEmpty()) {
            ctx.getSource().sendFailure(Component.translatable("duels_ld.tournament.error.none"));
        } else {
            ctx.getSource().sendFailure(Component.translatable("duels_ld.tournament.error.which",
                    String.join(", ", open.stream().map(t -> t.id + " (" + t.displayName() + ")").toList())));
        }
        return null;
    };

    /** Ids of open tournaments (staff), or of those in registration (players' join). */
    private static final SuggestionProvider<CommandSourceStack> OPEN_IDS = (ctx, builder) ->
            SharedSuggestionProvider.suggest(TournamentManager.open().stream().map(t -> t.id).toList(), builder);

    private static final SuggestionProvider<CommandSourceStack> REGISTRATION_IDS = (ctx, builder) ->
            SharedSuggestionProvider.suggest(TournamentManager.inRegistration().stream().map(t -> t.id).toList(), builder);

    private static final SuggestionProvider<CommandSourceStack> ALL_IDS = (ctx, builder) ->
            SharedSuggestionProvider.suggest(TournamentManager.all().stream().map(t -> t.id).toList(), builder);

    private static SuggestionProvider<CommandSourceStack> series(boolean scoped) {
        return (ctx, builder) -> {
            Tournament t = scoped ? TournamentManager.get(StringArgumentType.getString(ctx, "id")) : TournamentManager.single();
            List<String> ids = new ArrayList<>();
            if (t != null && t.bracket != null) {
                for (List<Series> round : t.bracket.roundsWithThird()) {
                    for (Series s : round) ids.add(s.id);
                }
            }
            return SharedSuggestionProvider.suggest(ids, builder);
        };
    }

    /** Entrant names (offline ones too) of the id's tournament, or of every open one without an id. */
    private static SuggestionProvider<CommandSourceStack> entrantNames(boolean scoped) {
        return (ctx, builder) -> {
            List<String> names = new ArrayList<>();
            for (Tournament t : scopeOf(ctx, scoped)) {
                for (Tournament.Entrant e : t.entrants) {
                    if (!names.contains(e.name)) names.add(e.name);
                }
            }
            return SharedSuggestionProvider.suggest(names, builder);
        };
    }

    /** Blocked players' names, as {@link #entrantNames}. */
    private static SuggestionProvider<CommandSourceStack> blockedNames(boolean scoped) {
        return (ctx, builder) -> {
            List<String> names = new ArrayList<>();
            for (Tournament t : scopeOf(ctx, scoped)) {
                for (Tournament.Ban b : t.banned) {
                    if (!names.contains(b.name)) names.add(b.name);
                }
            }
            return SharedSuggestionProvider.suggest(names, builder);
        };
    }

    private static List<Tournament> scopeOf(CommandContext<CommandSourceStack> ctx, boolean scoped) {
        if (!scoped) return TournamentManager.open();
        Tournament t = TournamentManager.get(StringArgumentType.getString(ctx, "id"));
        return t == null ? List.of() : List.of(t);
    }

    /** Matches being fought now, in every open tournament. */
    private static final SuggestionProvider<CommandSourceStack> LIVE_MATCHES = (ctx, builder) -> {
        List<String> ids = new ArrayList<>();
        for (Tournament t : TournamentManager.open()) {
            for (Series s : liveSeries(t)) {
                if (!ids.contains(s.id)) ids.add(s.id);
            }
        }
        return SharedSuggestionProvider.suggest(ids, builder);
    };

    private static List<Series> liveSeries(Tournament t) {
        List<Series> out = new ArrayList<>();
        if (t.bracket == null) return out;
        for (List<Series> round : t.bracket.roundsWithThird()) {
            for (Series s : round) {
                if (s.status == Series.Status.IN_PROGRESS || s.status == Series.Status.PICKING) out.add(s);
            }
        }
        return out;
    }

    private static final SuggestionProvider<CommandSourceStack> KEYS =
            (ctx, builder) -> SharedSuggestionProvider.suggest(SettingsEditor.keys(), builder);

    private static final SuggestionProvider<CommandSourceStack> VALUES = (ctx, builder) ->
            SharedSuggestionProvider.suggest(SettingsEditor.choices(StringArgumentType.getString(ctx, "key")), builder);

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("tournament")
                .then(Commands.literal("join")
                        .executes(TournamentCommand::joinDefault)
                        .then(Commands.argument("id", StringArgumentType.word()).suggests(REGISTRATION_IDS).executes(ctx -> {
                            String id = StringArgumentType.getString(ctx, "id");
                            Tournament t = TournamentManager.get(id);
                            if (t == null) {
                                ctx.getSource().sendFailure(Component.translatable("duels_ld.tournament.error.unknown_id", id));
                                return 0;
                            }
                            return reply(ctx, TournamentManager.join(ctx.getSource().getPlayerOrException(), t));
                        })))
                .then(Commands.literal("leave").executes(ctx ->
                        reply(ctx, TournamentManager.leave(ctx.getSource().getServer(), ctx.getSource().getPlayerOrException()))))
                .then(Commands.literal("bracket")
                        .executes(ctx -> bracket(ctx, null))
                        .then(Commands.argument("id", StringArgumentType.word()).suggests(ALL_IDS).executes(ctx ->
                                bracket(ctx, StringArgumentType.getString(ctx, "id")))))
                .then(Commands.literal("chat")
                        .executes(ctx -> chatBracket(ctx, null))
                        .then(Commands.argument("id", StringArgumentType.word()).suggests(ALL_IDS).executes(ctx ->
                                chatBracket(ctx, StringArgumentType.getString(ctx, "id")))))
                .then(Commands.literal("watch")
                        .then(Commands.argument("match", StringArgumentType.word()).suggests(LIVE_MATCHES)
                                .executes(ctx -> watch(ctx, null))
                                .then(Commands.argument("id", StringArgumentType.word()).suggests(OPEN_IDS)
                                        .executes(ctx -> watch(ctx, StringArgumentType.getString(ctx, "id"))))))
                .then(Commands.literal("unwatch").executes(ctx ->
                        reply(ctx, net.ledok.duels_ld.tournament.TournamentSpectate.unwatch(ctx.getSource().getPlayerOrException()))))
                .then(Commands.literal("ready")
                        .then(Commands.literal("accept").executes(ctx ->
                                reply(ctx, TournamentManager.ready(ctx.getSource().getPlayerOrException(), true))))
                        .then(Commands.literal("decline").executes(ctx ->
                                reply(ctx, TournamentManager.ready(ctx.getSource().getPlayerOrException(), false)))))
                .then(staff("create")
                        .executes(ctx -> reply(ctx, TournamentManager.create(ctx.getSource().getPlayer(), "")))
                        .then(Commands.argument("name", StringArgumentType.greedyString()).executes(ctx ->
                                reply(ctx, TournamentManager.create(ctx.getSource().getPlayer(), StringArgumentType.getString(ctx, "name"))))))
                .then(staff("list").executes(TournamentCommand::list))
                .then(staff("admin").executes(ctx -> {
                    ServerPlayer player = ctx.getSource().getPlayerOrException();
                    if (net.ledok.duels_ld.tournament.AdminSync.open(player)) return 1;
                    ctx.getSource().sendFailure(Component.translatable("duels_ld.tournament.admin.no_client"));
                    return 0;
                }));
        // The tournament commands twice: without an id (exactly one open) and after the id ("/duel tournament t3 open").
        tournamentCommands(root, ONLY_OPEN, false);
        tournamentCommands(root, BY_ID, true);
        dispatcher.register(Commands.literal("duel").then(root));
    }

    /**
     * Adds the staff commands that act on one tournament: straight under {@code parent} (exactly one open), or with
     * {@code scoped} under an {@code <id>} argument, so they read the id from their context.
     */
    private static void tournamentCommands(ArgumentBuilder<CommandSourceStack, ?> parent, Target target, boolean scoped) {
        ArgumentBuilder<CommandSourceStack, ?> node = scoped
                ? Commands.argument("id", StringArgumentType.word()).requires(TournamentCommand::isStaff).suggests(OPEN_IDS)
                : parent;
        SuggestionProvider<CommandSourceStack> series = series(scoped);
        node.then(staff("start")
                        .then(Commands.argument("series", StringArgumentType.word()).suggests(series)
                                .executes(ctx -> start(ctx, target, false, ""))
                                .then(Commands.literal("force")
                                        .executes(ctx -> start(ctx, target, true, ""))
                                        .then(Commands.argument("reason", StringArgumentType.greedyString())
                                                .executes(ctx -> start(ctx, target, true, StringArgumentType.getString(ctx, "reason")))))))
                .then(staff("pause").executes(ctx -> withTarget(ctx, target, t ->
                        TournamentManager.pause(ctx.getSource().getServer(), ctx.getSource().getPlayer(), t, true))))
                .then(staff("resume").executes(ctx -> withTarget(ctx, target, t ->
                        TournamentManager.pause(ctx.getSource().getServer(), ctx.getSource().getPlayer(), t, false))))
                .then(staff("settings").executes(ctx -> settings(ctx, target)))
                .then(staff("set")
                        .then(Commands.argument("key", StringArgumentType.word()).suggests(KEYS)
                                .then(Commands.argument("value", StringArgumentType.greedyString()).suggests(VALUES)
                                        .executes(ctx -> withTarget(ctx, target, t -> {
                                            String key = StringArgumentType.getString(ctx, "key");
                                            // Reward settings from a non-player source (console, command block): op 4 only (audit H-1).
                                            if (ctx.getSource().getPlayer() == null && !ctx.getSource().hasPermission(4)
                                                    && (net.ledok.duels_ld.tournament.StaffRights.isRewardCommandKey(key)
                                                    || net.ledok.duels_ld.tournament.StaffRights.isRewardKey(key))) {
                                                return new TournamentManager.Result(false,
                                                        net.minecraft.network.chat.Component.translatable("duels_ld.tournament.error.reward_rights"));
                                            }
                                            return TournamentManager.set(ctx.getSource().getPlayer(), t, key,
                                                    StringArgumentType.getString(ctx, "value"));
                                        })))))
                .then(staff("rewarditem")
                        .then(Commands.argument("place", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 4))
                                .then(Commands.literal("add").executes(ctx -> withTarget(ctx, target, t ->
                                        TournamentManager.rewardItemAdd(ctx.getSource().getPlayer(), t,
                                                com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "place")))))
                                .then(Commands.literal("clear").executes(ctx -> withTarget(ctx, target, t ->
                                        TournamentManager.rewardItemClear(ctx.getSource().getPlayer(), t,
                                                com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "place")))))))
                .then(staff("open").executes(ctx -> withTarget(ctx, target, t ->
                        TournamentManager.openRegistration(ctx.getSource().getServer(), t))))
                .then(staff("close").executes(ctx -> withTarget(ctx, target, t ->
                        TournamentManager.close(ctx.getSource().getServer(), t))))
                .then(staff("cancel").executes(ctx -> withTarget(ctx, target, t ->
                        TournamentManager.cancel(ctx.getSource().getServer(), t))))
                .then(staff("award")
                        .then(Commands.argument("series", StringArgumentType.word()).suggests(series)
                                .then(Commands.argument("side", StringArgumentType.word())
                                        .suggests((ctx, b) -> SharedSuggestionProvider.suggest(List.of("a", "b"), b))
                                        .executes(ctx -> award(ctx, target, ""))
                                        .then(Commands.argument("reason", StringArgumentType.greedyString())
                                                .executes(ctx -> award(ctx, target, StringArgumentType.getString(ctx, "reason")))))))
                .then(staff("restart")
                        .then(Commands.argument("series", StringArgumentType.word()).suggests(series)
                                .executes(ctx -> restart(ctx, target, ""))
                                .then(Commands.argument("reason", StringArgumentType.greedyString())
                                        .executes(ctx -> restart(ctx, target, StringArgumentType.getString(ctx, "reason"))))))
                .then(staff("kick")
                        .then(Commands.argument("player", StringArgumentType.word()).suggests(entrantNames(scoped))
                                .executes(ctx -> kick(ctx, scoped ? target : null, false, ""))
                                .then(Commands.literal("block")
                                        .executes(ctx -> kick(ctx, scoped ? target : null, true, ""))
                                        .then(Commands.argument("reason", StringArgumentType.greedyString())
                                                .executes(ctx -> kick(ctx, scoped ? target : null, true,
                                                        StringArgumentType.getString(ctx, "reason")))))
                                .then(Commands.argument("reason", StringArgumentType.greedyString())
                                        .executes(ctx -> kick(ctx, scoped ? target : null, false,
                                                StringArgumentType.getString(ctx, "reason"))))))
                .then(staff("unblock")
                        .then(Commands.argument("player", StringArgumentType.word()).suggests(blockedNames(scoped))
                                .executes(ctx -> unblock(ctx, scoped ? target : null))))
                .then(staff("dq")
                        .then(Commands.argument("player", GameProfileArgument.gameProfile())
                                .executes(ctx -> disqualify(ctx, scoped ? target : null, ""))
                                .then(Commands.argument("reason", StringArgumentType.greedyString())
                                        .executes(ctx -> disqualify(ctx, scoped ? target : null, StringArgumentType.getString(ctx, "reason"))))));
        if (scoped) {
            parent.then(node); // after its children: then() builds the node now
        }
    }

    private static boolean isStaff(CommandSourceStack source) {
        return source.hasPermission(2)
                || (source.getPlayer() != null && net.ledok.duels_ld.tournament.StaffRights.isStaff(source.getPlayer()));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> staff(String name) {
        return Commands.literal(name).requires(TournamentCommand::isStaff);
    }

    private static int reply(CommandContext<CommandSourceStack> ctx, TournamentManager.Result result) {
        if (result.ok()) {
            ctx.getSource().sendSuccess(() -> result.message().copy().withStyle(ChatFormatting.GREEN), false);
            return 1;
        }
        ctx.getSource().sendFailure(result.message());
        return 0;
    }

    private static int withTarget(CommandContext<CommandSourceStack> ctx, Target target,
                                  java.util.function.Function<Tournament, TournamentManager.Result> action) {
        Tournament t = target.get(ctx);
        return t == null ? 0 : reply(ctx, action.apply(t));
    }

    // ---- players ----

    /** {@code join} without an id: joins the only tournament in registration; with several, lists them with [Join]. */
    private static int joinDefault(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        List<Tournament> open = TournamentManager.inRegistration();
        if (open.size() <= 1) {
            return reply(ctx, TournamentManager.join(player, open.isEmpty() ? null : open.get(0)));
        }
        ctx.getSource().sendSystemMessage(Component.translatable("duels_ld.tournament.join.choose").withStyle(ChatFormatting.GOLD));
        for (Tournament t : open) {
            int max = t.settings.maxParticipants;
            MutableComponent line = Component.literal(" ").append(Component.translatable("duels_ld.tournament.join.line",
                    t.displayName(), "Bo" + t.settings.bestOf, t.entrants.size(),
                    max == 0 ? Component.translatable("duels_ld.tournament.limit.unlimited") : Component.literal(String.valueOf(max)))
                    .withStyle(ChatFormatting.YELLOW));
            line.append(" ").append(TournamentManager.joinButton(t));
            ctx.getSource().sendSystemMessage(line);
        }
        return 1;
    }

    /**
     * {@code watch <match> [id]}: anyone not busy. Without an id, the open tournament where that match is being fought
     * (if several, the id is needed).
     */
    private static int watch(CommandContext<CommandSourceStack> ctx, @Nullable String id) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        String match = StringArgumentType.getString(ctx, "match");
        Tournament t;
        if (id != null) {
            t = TournamentManager.get(id);
            if (t == null) {
                ctx.getSource().sendFailure(Component.translatable("duels_ld.tournament.error.unknown_id", id));
                return 0;
            }
        } else {
            List<Tournament> found = new ArrayList<>();
            for (Tournament x : TournamentManager.open()) {
                if (liveSeries(x).stream().anyMatch(s -> s.id.equalsIgnoreCase(match))) found.add(x);
            }
            if (found.size() > 1) {
                ctx.getSource().sendFailure(Component.translatable("duels_ld.tournament.error.which",
                        String.join(", ", found.stream().map(x -> x.id + " (" + x.displayName() + ")").toList())));
                return 0;
            }
            t = found.isEmpty() ? TournamentManager.single() : found.get(0);
        }
        return reply(ctx, net.ledok.duels_ld.tournament.TournamentSpectate.watch(player, t, match));
    }

    /** No id: the player's own tournament, else the newest. */
    private static int bracket(CommandContext<CommandSourceStack> ctx, @Nullable String id) {
        ServerPlayer viewer = ctx.getSource().getPlayer();
        Tournament t = id == null ? TournamentManager.defaultFor(viewer == null ? null : viewer.getUUID()) : TournamentManager.get(id);
        if (t == null) {
            ctx.getSource().sendFailure(Component.translatable(id == null ? "duels_ld.tournament.error.none"
                    : "duels_ld.tournament.error.unknown_id", id));
            return 0;
        }
        if (viewer != null && net.ledok.duels_ld.tournament.BracketSync.open(viewer, t)) {
            return 1;
        }
        for (Component line : TournamentManager.describe(t)) {
            ctx.getSource().sendSystemMessage(line);
        }
        return 1;
    }

    /** The chat view of the bracket (also what clients without the screen get). */
    private static int chatBracket(CommandContext<CommandSourceStack> ctx, @Nullable String id) {
        ServerPlayer viewer = ctx.getSource().getPlayer();
        Tournament t = id == null ? TournamentManager.defaultFor(viewer == null ? null : viewer.getUUID()) : TournamentManager.get(id);
        if (t == null) {
            ctx.getSource().sendFailure(Component.translatable(id == null ? "duels_ld.tournament.error.none"
                    : "duels_ld.tournament.error.unknown_id", id));
            return 0;
        }
        for (Component line : TournamentManager.describe(t)) {
            ctx.getSource().sendSystemMessage(line);
        }
        return 1;
    }

    // ---- staff ----

    /** Every open tournament: id, name, state, players; the id runs the scoped commands. */
    private static int list(CommandContext<CommandSourceStack> ctx) {
        List<Tournament> open = TournamentManager.open();
        if (open.isEmpty()) {
            ctx.getSource().sendFailure(Component.translatable("duels_ld.tournament.error.none"));
            return 0;
        }
        ctx.getSource().sendSystemMessage(Component.translatable("duels_ld.tournament.list.header", open.size())
                .withStyle(ChatFormatting.GOLD));
        for (Tournament t : open) {
            MutableComponent id = Component.literal(t.id).withStyle(style -> style.withColor(ChatFormatting.AQUA)
                    .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, "/duel tournament " + t.id + " ")));
            ctx.getSource().sendSystemMessage(Component.literal(" ").append(id).append(" ")
                    .append(Component.literal(t.displayName()).withStyle(ChatFormatting.WHITE)).append(" · ")
                    .append(Component.translatable("duels_ld.tournament.state." + t.state.name().toLowerCase(java.util.Locale.ROOT)))
                    .append(" · ").append(Component.translatable("duels_ld.tournament.admin.entrants", t.entrants.size()))
                    .withStyle(ChatFormatting.GRAY));
        }
        return 1;
    }

    private static int settings(CommandContext<CommandSourceStack> ctx, Target target) {
        Tournament t = target.get(ctx);
        if (t == null) return 0;
        ctx.getSource().sendSystemMessage(Component.translatable("duels_ld.tournament.settings_header", t.displayName())
                .withStyle(ChatFormatting.GOLD));
        for (Map.Entry<String, String> e : SettingsEditor.values(t.settings).entrySet()) {
            ctx.getSource().sendSystemMessage(Component.literal(" " + e.getKey() + ": ").withStyle(ChatFormatting.GRAY)
                    .append(Component.literal(e.getValue()).withStyle(ChatFormatting.WHITE)));
        }
        return 1;
    }

    private static int start(CommandContext<CommandSourceStack> ctx, Target target, boolean force, String reason) {
        return withTarget(ctx, target, t -> TournamentManager.start(ctx.getSource().getServer(), ctx.getSource().getPlayer(), t,
                StringArgumentType.getString(ctx, "series"), force, reason));
    }

    private static int award(CommandContext<CommandSourceStack> ctx, Target target, String reason) {
        String side = StringArgumentType.getString(ctx, "side");
        int s = side.equalsIgnoreCase("a") || side.equals("1") ? Series.SIDE_A
                : side.equalsIgnoreCase("b") || side.equals("2") ? Series.SIDE_B : Series.NONE;
        if (s == Series.NONE) {
            ctx.getSource().sendFailure(Component.translatable("duels_ld.tournament.error.bad_side", side));
            return 0;
        }
        return withTarget(ctx, target, t -> TournamentManager.award(ctx.getSource().getServer(), ctx.getSource().getPlayer(), t,
                StringArgumentType.getString(ctx, "series"), s, reason));
    }

    private static int restart(CommandContext<CommandSourceStack> ctx, Target target, String reason) {
        return withTarget(ctx, target, t -> TournamentManager.restart(ctx.getSource().getPlayer(), t,
                StringArgumentType.getString(ctx, "series"), reason));
    }

    /**
     * {@code kick <player> [block] [reason]}: the player by entrant name (offline too). {@code target} null (no id):
     * the open tournament they are signed up for; in several, staff must give the id.
     */
    private static int kick(CommandContext<CommandSourceStack> ctx, @Nullable Target target, boolean block, String reason) {
        String name = StringArgumentType.getString(ctx, "player");
        Tournament t = target != null ? target.get(ctx) : byPlayer(ctx, name, false);
        if (t == null) return 0;
        Tournament.Entrant e = net.ledok.duels_ld.tournament.KickRule.entrantByName(t, name);
        if (e == null) {
            ctx.getSource().sendFailure(Component.translatable("duels_ld.tournament.error.kick_not_entered", name, t.displayName()));
            return 0;
        }
        return reply(ctx, TournamentManager.kick(ctx.getSource().getServer(), ctx.getSource().getPlayer(), t, e.id, reason, block));
    }

    private static int unblock(CommandContext<CommandSourceStack> ctx, @Nullable Target target) {
        String name = StringArgumentType.getString(ctx, "player");
        Tournament t = target != null ? target.get(ctx) : byPlayer(ctx, name, true);
        if (t == null) return 0;
        Tournament.Ban b = net.ledok.duels_ld.tournament.KickRule.bannedByName(t, name);
        if (b == null) {
            ctx.getSource().sendFailure(Component.translatable("duels_ld.tournament.error.not_blocked", name));
            return 0;
        }
        return reply(ctx, TournamentManager.unblock(ctx.getSource().getPlayer(), t, b.id));
    }

    /** No id: the one open tournament that lists the name (as an entrant, or blocked); none: the only open one. */
    @Nullable
    private static Tournament byPlayer(CommandContext<CommandSourceStack> ctx, String name, boolean blocked) {
        List<Tournament> found = new ArrayList<>();
        for (Tournament t : TournamentManager.open()) {
            boolean listed = blocked ? net.ledok.duels_ld.tournament.KickRule.bannedByName(t, name) != null
                    : net.ledok.duels_ld.tournament.KickRule.entrantByName(t, name) != null;
            if (listed) found.add(t);
        }
        if (found.size() == 1) return found.get(0);
        if (found.isEmpty()) return ONLY_OPEN.get(ctx);
        ctx.getSource().sendFailure(Component.translatable("duels_ld.tournament.error.which",
                String.join(", ", found.stream().map(t -> t.id + " (" + t.displayName() + ")").toList())));
        return null;
    }

    /** {@code target} null (no id given): each player's own tournament, else the only open one. */
    private static int disqualify(CommandContext<CommandSourceStack> ctx, @Nullable Target target, String reason)
            throws CommandSyntaxException {
        Collection<com.mojang.authlib.GameProfile> profiles = GameProfileArgument.getGameProfiles(ctx, "player");
        int done = 0;
        ServerPlayer admin = ctx.getSource().getPlayer();
        for (com.mojang.authlib.GameProfile profile : profiles) {
            UUID id = profile.getId();
            Tournament t;
            if (target != null) {
                t = target.get(ctx);
            } else {
                t = TournamentManager.of(id);
                if (t == null) t = ONLY_OPEN.get(ctx);
            }
            if (t == null) continue;
            done += reply(ctx, TournamentManager.disqualify(ctx.getSource().getServer(), admin, t, id, reason));
        }
        return done;
    }
}
