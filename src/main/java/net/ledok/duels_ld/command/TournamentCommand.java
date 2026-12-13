package net.ledok.duels_ld.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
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
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * {@code /duel tournament …}. Players: join, leave, bracket, ready accept|decline. Staff (permission 2): create,
 * settings, set, open, close, cancel, start [force], award, restart, dq. Brigadier merges this into the existing {@code /duel} node.
 */
public final class TournamentCommand {
    private TournamentCommand() {
    }

    private static final SuggestionProvider<CommandSourceStack> SERIES = (ctx, builder) -> {
        Tournament t = TournamentManager.active();
        List<String> ids = new ArrayList<>();
        if (t != null && t.bracket != null) {
            for (List<Series> round : t.bracket.rounds) {
                for (Series s : round) ids.add(s.id);
            }
        }
        return SharedSuggestionProvider.suggest(ids, builder);
    };

    private static final SuggestionProvider<CommandSourceStack> KEYS =
            (ctx, builder) -> SharedSuggestionProvider.suggest(SettingsEditor.keys(), builder);

    private static final SuggestionProvider<CommandSourceStack> VALUES = (ctx, builder) ->
            SharedSuggestionProvider.suggest(SettingsEditor.choices(StringArgumentType.getString(ctx, "key")), builder);

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("tournament")
                .then(Commands.literal("join").executes(ctx -> reply(ctx, TournamentManager.join(ctx.getSource().getPlayerOrException()))))
                .then(Commands.literal("leave").executes(ctx ->
                        reply(ctx, TournamentManager.leave(ctx.getSource().getServer(), ctx.getSource().getPlayerOrException()))))
                .then(Commands.literal("bracket")
                        .executes(ctx -> bracket(ctx, null))
                        .then(Commands.argument("id", StringArgumentType.word()).executes(ctx ->
                                bracket(ctx, StringArgumentType.getString(ctx, "id")))))
                .then(Commands.literal("ready")
                        .then(Commands.literal("accept").executes(ctx ->
                                reply(ctx, TournamentManager.ready(ctx.getSource().getPlayerOrException(), true))))
                        .then(Commands.literal("decline").executes(ctx ->
                                reply(ctx, TournamentManager.ready(ctx.getSource().getPlayerOrException(), false)))))
                .then(staff("start")
                        .then(Commands.argument("series", StringArgumentType.word()).suggests(SERIES)
                                .executes(ctx -> reply(ctx, TournamentManager.start(ctx.getSource().getServer(),
                                        ctx.getSource().getPlayer(), StringArgumentType.getString(ctx, "series"), false, "")))
                                .then(Commands.literal("force")
                                        .executes(ctx -> reply(ctx, TournamentManager.start(ctx.getSource().getServer(),
                                                ctx.getSource().getPlayer(), StringArgumentType.getString(ctx, "series"), true, "")))
                                        .then(Commands.argument("reason", StringArgumentType.greedyString())
                                                .executes(ctx -> reply(ctx, TournamentManager.start(ctx.getSource().getServer(),
                                                        ctx.getSource().getPlayer(), StringArgumentType.getString(ctx, "series"), true,
                                                        StringArgumentType.getString(ctx, "reason"))))))))
                .then(staff("pause").executes(ctx -> reply(ctx,
                        TournamentManager.pause(ctx.getSource().getServer(), ctx.getSource().getPlayer(), true))))
                .then(staff("resume").executes(ctx -> reply(ctx,
                        TournamentManager.pause(ctx.getSource().getServer(), ctx.getSource().getPlayer(), false))))
                .then(Commands.literal("chat").executes(ctx -> chatBracket(ctx)))
                .then(staff("create")
                        .executes(ctx -> reply(ctx, TournamentManager.create(ctx.getSource().getPlayer(), "")))
                        .then(Commands.argument("name", StringArgumentType.greedyString()).executes(ctx ->
                                reply(ctx, TournamentManager.create(ctx.getSource().getPlayer(), StringArgumentType.getString(ctx, "name"))))))
                .then(staff("settings").executes(TournamentCommand::settings))
                .then(staff("set")
                        .then(Commands.argument("key", StringArgumentType.word()).suggests(KEYS)
                                .then(Commands.argument("value", StringArgumentType.greedyString()).suggests(VALUES)
                                        .executes(ctx -> reply(ctx, TournamentManager.set(ctx.getSource().getPlayer(),
                                                StringArgumentType.getString(ctx, "key"), StringArgumentType.getString(ctx, "value")))))))
                .then(staff("admin").executes(ctx -> {
                    net.minecraft.server.level.ServerPlayer player = ctx.getSource().getPlayerOrException();
                    if (net.ledok.duels_ld.tournament.AdminSync.open(player)) return 1;
                    ctx.getSource().sendFailure(Component.translatable("duels_ld.tournament.admin.no_client"));
                    return 0;
                }))
                .then(staff("open").executes(ctx -> reply(ctx, TournamentManager.open(ctx.getSource().getServer()))))
                .then(staff("close").executes(ctx -> reply(ctx, TournamentManager.close(ctx.getSource().getServer()))))
                .then(staff("cancel").executes(ctx -> reply(ctx, TournamentManager.cancel(ctx.getSource().getServer()))))
                .then(staff("award")
                        .then(Commands.argument("series", StringArgumentType.word()).suggests(SERIES)
                                .then(Commands.argument("side", StringArgumentType.word())
                                        .suggests((ctx, b) -> SharedSuggestionProvider.suggest(List.of("a", "b"), b))
                                        .executes(ctx -> award(ctx, ""))
                                        .then(Commands.argument("reason", StringArgumentType.greedyString())
                                                .executes(ctx -> award(ctx, StringArgumentType.getString(ctx, "reason")))))))
                .then(staff("restart")
                        .then(Commands.argument("series", StringArgumentType.word()).suggests(SERIES)
                                .executes(ctx -> restart(ctx, ""))
                                .then(Commands.argument("reason", StringArgumentType.greedyString())
                                        .executes(ctx -> restart(ctx, StringArgumentType.getString(ctx, "reason"))))))
                .then(staff("dq")
                        .then(Commands.argument("player", GameProfileArgument.gameProfile())
                                .executes(ctx -> disqualify(ctx, ""))
                                .then(Commands.argument("reason", StringArgumentType.greedyString())
                                        .executes(ctx -> disqualify(ctx, StringArgumentType.getString(ctx, "reason"))))));
        dispatcher.register(Commands.literal("duel").then(root));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> staff(String name) {
        return Commands.literal(name).requires(source -> source.hasPermission(2)
                || (source.getPlayer() != null && net.ledok.duels_ld.tournament.StaffRights.isStaff(source.getPlayer())));
    }

    private static int reply(CommandContext<CommandSourceStack> ctx, TournamentManager.Result result) {
        if (result.ok()) {
            ctx.getSource().sendSuccess(() -> result.message().copy().withStyle(ChatFormatting.GREEN), false);
            return 1;
        }
        ctx.getSource().sendFailure(result.message());
        return 0;
    }

    private static int bracket(CommandContext<CommandSourceStack> ctx, String id) {
        Tournament t = id == null ? TournamentManager.latest() : TournamentManager.get(id);
        if (t == null) {
            ctx.getSource().sendFailure(Component.translatable("duels_ld.tournament.error.none"));
            return 0;
        }
        ServerPlayer viewer = ctx.getSource().getPlayer();
        if (viewer != null && net.ledok.duels_ld.tournament.BracketSync.open(viewer, t)) {
            return 1;
        }
        for (Component line : TournamentManager.describe(t)) {
            ctx.getSource().sendSystemMessage(line);
        }
        return 1;
    }

    /** The chat view of the bracket (also what clients without the screen get). */
    private static int chatBracket(CommandContext<CommandSourceStack> ctx) {
        Tournament t = TournamentManager.latest();
        if (t == null) {
            ctx.getSource().sendFailure(Component.translatable("duels_ld.tournament.error.none"));
            return 0;
        }
        for (Component line : TournamentManager.describe(t)) {
            ctx.getSource().sendSystemMessage(line);
        }
        return 1;
    }

    private static int settings(CommandContext<CommandSourceStack> ctx) {
        Tournament t = TournamentManager.active();
        if (t == null) {
            ctx.getSource().sendFailure(Component.translatable("duels_ld.tournament.error.none"));
            return 0;
        }
        ctx.getSource().sendSystemMessage(Component.translatable("duels_ld.tournament.settings_header", t.displayName())
                .withStyle(ChatFormatting.GOLD));
        for (Map.Entry<String, String> e : SettingsEditor.values(t.settings).entrySet()) {
            ctx.getSource().sendSystemMessage(Component.literal(" " + e.getKey() + ": ").withStyle(ChatFormatting.GRAY)
                    .append(Component.literal(e.getValue()).withStyle(ChatFormatting.WHITE)));
        }
        return 1;
    }

    private static int award(CommandContext<CommandSourceStack> ctx, String reason) {
        String side = StringArgumentType.getString(ctx, "side");
        int s = side.equalsIgnoreCase("a") || side.equals("1") ? Series.SIDE_A
                : side.equalsIgnoreCase("b") || side.equals("2") ? Series.SIDE_B : Series.NONE;
        if (s == Series.NONE) {
            ctx.getSource().sendFailure(Component.translatable("duels_ld.tournament.error.bad_side", side));
            return 0;
        }
        return reply(ctx, TournamentManager.award(ctx.getSource().getServer(), ctx.getSource().getPlayer(),
                StringArgumentType.getString(ctx, "series"), s, reason));
    }

    private static int restart(CommandContext<CommandSourceStack> ctx, String reason) {
        return reply(ctx, TournamentManager.restart(ctx.getSource().getPlayer(), StringArgumentType.getString(ctx, "series"), reason));
    }

    private static int disqualify(CommandContext<CommandSourceStack> ctx, String reason) throws CommandSyntaxException {
        Collection<com.mojang.authlib.GameProfile> profiles = GameProfileArgument.getGameProfiles(ctx, "player");
        int done = 0;
        ServerPlayer admin = ctx.getSource().getPlayer();
        for (com.mojang.authlib.GameProfile profile : profiles) {
            done += reply(ctx, TournamentManager.disqualify(ctx.getSource().getServer(), admin, profile.getId(), reason));
        }
        return done;
    }
}
