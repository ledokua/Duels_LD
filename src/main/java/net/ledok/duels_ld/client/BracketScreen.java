package net.ledok.duels_ld.client;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.ledok.duels_ld.tournament.BracketView;
import net.ledok.duels_ld.tournament.net.BracketActionPayload;
import net.ledok.duels_ld.tournament.net.BracketViewPayload;
import net.ledok.duels_ld.tournament.net.BracketWarningPayload;
import net.ledok.vectorlib.client.canvas.Animation;
import net.ledok.vectorlib.client.canvas.BoxStyle;
import net.ledok.vectorlib.client.canvas.CanvasGroup;
import net.ledok.vectorlib.client.canvas.CanvasRenderContext;
import net.ledok.vectorlib.client.canvas.Easing;
import net.ledok.vectorlib.client.canvas.Icons;
import net.ledok.vectorlib.client.canvas.Interactive;
import net.ledok.vectorlib.client.canvas.ItemStackNode;
import net.ledok.vectorlib.client.canvas.Rect;
import net.ledok.vectorlib.client.canvas.RoundedBox;
import net.ledok.vectorlib.client.canvas.ShapeNode;
import net.ledok.vectorlib.client.canvas.Shapes;
import net.ledok.vectorlib.client.canvas.Stroke;
import net.ledok.vectorlib.client.canvas.TextNode;
import net.ledok.vectorlib.client.canvas.layout.Align;
import net.ledok.vectorlib.client.canvas.layout.Flex;
import net.ledok.vectorlib.client.canvas.layout.Insets;
import net.ledok.vectorlib.client.canvas.layout.Justify;
import net.ledok.vectorlib.client.canvas.layout.Resizable;
import net.ledok.vectorlib.client.canvas.layout.Sizing;
import net.ledok.vectorlib.client.canvas.widget.Button;
import net.ledok.vectorlib.client.canvas.widget.Dropdown;
import net.ledok.vectorlib.client.canvas.widget.Label;
import net.ledok.vectorlib.client.canvas.widget.Modal;
import net.ledok.vectorlib.client.canvas.widget.TextField;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The tournament bracket: a single-elimination tree on a dark board the player pans (drag) and zooms (wheel).
 * Updated live from {@link net.ledok.duels_ld.tournament.net.BracketSyncPayload} while open. Staff click a match for
 * its actions; Start Match may come back with the server's double warning ({@link #showWarning}).
 */
public class BracketScreen extends DuelsScreen {

    // Board palette (the same in every theme: the reference look is dark).
    private static final int BG = 0xFF111111;
    private static final int BOX = 0xFF262626;
    private static final int BOX_BORDER = 0xFF3A3A3A;
    private static final int BOX_HOVER = 0xFF8A8A8A;
    private static final int BOX_MINE = 0xFFD4A640;
    private static final int ROW_WIN = 0xFF2E3A2C;
    private static final int SCORE_BG = 0xFF1A1A1A;
    private static final int DIVIDER = 0xFF1C1C1C;
    private static final int NAME = 0xFFE5484D;
    private static final int NAME_WIN = 0xFFFF6B6F;
    private static final int NAME_DIM = 0xFF7A3335;
    private static final int SLOT_DIM = 0xFF5E5E5E;
    private static final int SCORE = 0xFFCFCFCF;
    private static final int SCORE_WIN = 0xFFFFFFFF;
    private static final int CHECK = 0xFF6FD36F;
    private static final int LINE = 0xFF9A9A9A;
    private static final int CAPTION = 0xFF7D7D7D;
    private static final int ROUND_HEAD = 0xFFBBBBBB;
    private static final int RECORD = 0xFF6E6E6E;
    private static final int RESULTS_BG = 0xEE1A1A1A;
    private static final int GOLD = 0xFFF2C14E;
    private static final int SILVER = 0xFFC4CAD2;
    private static final int BRONZE = 0xFFCD8B52;
    private static final int FOURTH = 0xFF8A8A8A;

    // Dialog palette.
    private static final int DIALOG_BG = 0xFF1B1B1B;
    private static final int DIALOG_BORDER = 0xFF4A4A4A;
    private static final int DIALOG_INK = 0xFFE6E6E6;
    private static final int DIALOG_DIM = 0xFF9A9A9A;
    private static final int WARN_BG = 0xFF221D0C;
    private static final int WARN = 0xFFF0C43A;
    private static final int WARN_DARK = 0xFF5A4A12;
    private static final int CRIT_BG = 0xFF241010;
    private static final int CRIT = 0xFFF05A4E;
    private static final int CRIT_DARK = 0xFF6A1E1E;

    // Board geometry, in board units (1 = 1 GUI px at 100 %).
    private static final float BOX_W = 150;
    private static final float ROW_H = 13;
    private static final float BOX_H = ROW_H * 2;
    private static final float SCORE_W = 16;
    private static final float CAPTION_H = 9;
    private static final float PITCH = 50;
    private static final float GAP = 48;
    private static final float COL_W = BOX_W + GAP;
    private static final float TOP = 22;
    private static final float MARGIN = 16;
    /** From the final's bottom to the 3rd-place box: room for its label and caption. */
    private static final float THIRD_GAP = 34;
    private static final float RECORD_SCALE = 0.65f;
    /** The results panel's distance from the board's top-right corner. */
    private static final float RESULTS_INSET = 6;
    private static final float MIN_ZOOM = 0.5f;
    private static final float MAX_ZOOM = 2f;
    private static final String VIEW_ANIM = "duels_ld:bracket_view";
    private static final long CRITICAL_DELAY_MS = 2000;

    private static final BoxStyle BOX_STYLE = BoxStyle.fill(BOX).withRadius(2).withBorder(BOX_BORDER, 1);
    private static final BoxStyle BOX_STYLE_HOVER = BoxStyle.fill(BOX).withRadius(2).withBorder(BOX_HOVER, 1);
    private static final BoxStyle BOX_STYLE_MINE = BoxStyle.fill(BOX).withRadius(2).withBorder(BOX_MINE, 1);

    private BracketView view;
    private boolean subscribed;

    // Pan and zoom survive rebuilds (every sync rebuilds the board).
    private float panX, panY, zoom = 1;
    private boolean viewPlaced;
    private float viewportW, viewportH;
    private float treeW = 1, treeH = 1;
    private boolean panning;

    /** World rect of each match box (the two rows), by series id. */
    private final Map<String, Rect> boxes = new LinkedHashMap<>();
    private final Map<String, RoundedBox> boxNodes = new HashMap<>();
    private final List<ShapeNode> connectors = new ArrayList<>();
    @Nullable private String hovered;
    @Nullable private String mine;
    @Nullable private Label zoomLabel;
    /** The results panel (screen space, top-right of the board); null before the finish. */
    @Nullable private CanvasGroup results;
    private float resultsW, resultsH;

    // The open warning dialogs.
    @Nullable private Modal warningOne;
    private long criticalOpenedAt;
    private int criticalShown = -1;
    private final List<CountdownButton> criticalButtons = new ArrayList<>();

    private record CountdownButton(Button button, Component label) {
    }

    public BracketScreen(BracketView view) {
        super(Component.translatable("duels_ld.tournament.screen.title"), UiTheme.current(), 440, 1600, 260, 1000, null);
        this.view = view;
    }

    public BracketView view() {
        return view;
    }

    /** A newer bracket from the server: redraw, keeping pan and zoom. */
    public void update(BracketView view) {
        if (!view.tournamentId.equals(this.view.tournamentId)) {
            viewPlaced = false; // another tournament: fit it again
        }
        this.view = view;
        rebuild();
        input.refreshHover();
    }

    // ── Subscription ────────────────────────────────────────────────────────

    @Override
    protected void init() {
        super.init();
        if (!subscribed) {
            subscribed = true;
            sendView(true);
        }
    }

    @Override
    public void removed() {
        super.removed();
        if (subscribed) {
            subscribed = false;
            sendView(false);
        }
    }

    private static void sendView(boolean subscribe) {
        sendView(subscribe, "");
    }

    /** {@code tournament}: watch that one instead ("" = the one the server already shows). */
    private static void sendView(boolean subscribe, String tournament) {
        if (Minecraft.getInstance().getConnection() != null && ClientPlayNetworking.canSend(BracketViewPayload.TYPE)) {
            ClientPlayNetworking.send(new BracketViewPayload(subscribe, tournament));
        }
    }

    /** A staff action on the tournament shown. */
    private void sendAction(String action, String series, int side, String arg) {
        if (Minecraft.getInstance().getConnection() != null && ClientPlayNetworking.canSend(BracketActionPayload.TYPE)) {
            ClientPlayNetworking.send(new BracketActionPayload(action, series, side, arg, view.tournamentId));
        }
    }

    // ── Shell ───────────────────────────────────────────────────────────────

    @Override
    protected void build(Flex shell) {
        layoutBoard();
        mine = myMatchId();

        Flex info = Flex.column().gap(3);
        info.item(text(Component.literal(view.name.isEmpty() ? view.tournamentId : view.name)
            .append(Component.literal("  —  ").withStyle(ChatFormatting.DARK_GRAY))
            .append(Component.translatableWithFallback("duels_ld.tournament.state." + view.state.toLowerCase(Locale.ROOT),
                view.state.toLowerCase(Locale.ROOT))), T.ink));
        info.item(text(subtitle(), T.inkMid));
        Flex header = header(info);
        Dropdown<String> switcher = switcher();
        if (switcher != null) {
            header.item(switcher);
        }
        Button myMatch = button(Component.translatable("duels_ld.tournament.screen.my_match"), 18, T.accentDark, T.accent, T.accent,
            this::centerOnMine);
        myMatch.enabled(mine != null);
        if (mine == null) {
            myMatch.tooltip(Component.translatable("duels_ld.tournament.screen.my_match.none"));
        }
        header.item(myMatch);
        header.item(button(Component.translatable("duels_ld.tournament.screen.reset_view"), 18, T.panel, T.accent, T.hairline,
            () -> resetView(true)));
        if (view.staff && view.auto) {
            boolean paused = view.paused;
            header.item(button(Component.translatable(paused ? "duels_ld.tournament.screen.resume" : "duels_ld.tournament.screen.pause"),
                18, paused ? T.accentDark : T.dangerDark, paused ? T.accent : T.danger, paused ? T.accent : T.danger,
                () -> sendAction(paused ? "resume" : "pause", "", 0, "")));
        }
        header.item(closeButton());
        shell.item(header);

        Flex strip = infoStrip();
        if (strip != null) {
            shell.item(strip);
        }

        Viewport viewport = new Viewport();
        viewport.sizing(Sizing.fill(), Sizing.expand());
        shell.item(viewport);

        Flex footer = Flex.row().gap(6).padding(Insets.of(3, 8, 3, 8)).alignItems(Align.CENTER);
        footer.sizing(Sizing.fill(), Sizing.fixed(16));
        footer.background(T.bar());
        Label hint = Label.of(100, Component.translatable(view.staff
            ? "duels_ld.tournament.screen.hint_staff" : "duels_ld.tournament.screen.hint")).color(T.inkDim);
        hint.sizing(Sizing.expand(), Sizing.content());
        footer.item(hint);
        zoomLabel = Label.of(40, zoomText()).color(T.inkDim).align(TextNode.Align.RIGHT);
        footer.item(zoomLabel);
        shell.item(footer);
    }

    /** With two or more open tournaments: picks the one shown (the server then sends it). Null otherwise. */
    @Nullable
    private Dropdown<String> switcher() {
        if (view.tournaments.size() < 2) {
            return null;
        }
        Map<String, BracketView.Choice> byId = new LinkedHashMap<>();
        for (BracketView.Choice c : view.tournaments) {
            byId.put(c.id, c);
        }
        if (!byId.containsKey(view.tournamentId)) {
            return null;
        }
        Font font = Minecraft.getInstance().font;
        float w = 40;
        for (BracketView.Choice c : byId.values()) {
            w = Math.max(w, font.width(choiceLabel(c)) + 18);
        }
        w = Math.min(w, 150);
        Dropdown<String> d = new Dropdown<>(w, new ArrayList<>(byId.keySet()), view.tournamentId,
            id -> choiceLabel(byId.get(id)), id -> {
                if (!id.equals(view.tournamentId)) {
                    sendView(true, id);
                }
            });
        d.size(w, 18);
        d.sizing(Sizing.fixed(w), Sizing.fixed(18));
        d.tooltip(Component.translatable("duels_ld.tournament.screen.switch"));
        return d;
    }

    private static Component choiceLabel(@Nullable BracketView.Choice c) {
        if (c == null) {
            return Component.empty();
        }
        return Component.literal(c.name.isEmpty() ? c.id : c.name).append(Component.literal(" · ").withStyle(ChatFormatting.DARK_GRAY))
            .append(Component.translatableWithFallback("duels_ld.tournament.state." + c.state.toLowerCase(Locale.ROOT),
                c.state.toLowerCase(Locale.ROOT)));
    }

    private Component subtitle() {
        String auto = !view.auto ? "manual" : view.paused ? "paused" : "running";
        MutableComponent dot = Component.literal("  ·  ");
        return Component.translatable("duels_ld.tournament.screen.best_of", view.bestOf)
            .append(dot.copy())
            .append(Component.translatable("duels_ld.tournament.screen.players", view.entrants))
            .append(dot.copy())
            .append(Component.translatable("duels_ld.tournament.screen.auto",
                Component.translatable("duels_ld.tournament.screen.auto." + auto)));
    }

    /** Champion and arena break timers under the header, or null when there are none. */
    @Nullable
    private Flex infoStrip() {
        if (view.champion.isEmpty() && view.breaks.isEmpty()) {
            return null;
        }
        Flex strip = Flex.column().gap(2).padding(Insets.of(4, 10, 4, 10));
        strip.sizing(Sizing.fill(), Sizing.content());
        strip.background(T.bar());
        if (!view.champion.isEmpty()) {
            strip.item(text(Component.translatable("duels_ld.tournament.champion_line", view.champion), T.gold));
        }
        int shown = 0;
        List<Component> rest = new ArrayList<>();
        for (BracketView.ArenaBreak b : view.breaks) {
            Component line = b.nextSeries.isEmpty()
                ? Component.translatable("duels_ld.tournament.screen.break_unknown", b.arena, b.secondsLeft)
                : Component.translatable("duels_ld.tournament.screen.break", b.arena, b.secondsLeft, b.nextSeries);
            if (shown < 3) {
                strip.item(text(line, T.inkMid));
                shown++;
            } else {
                rest.add(line);
            }
        }
        if (!rest.isEmpty()) {
            TextNode more = text(Component.translatable("duels_ld.tournament.screen.breaks_more", rest.size()), T.inkDim);
            more.tooltip(() -> rest);
            strip.item(more);
        }
        return strip;
    }

    private Component zoomText() {
        return Component.literal(Math.round(zoom * 100) + "%");
    }

    // ── Board layout ────────────────────────────────────────────────────────

    private static float columnX(int round) {
        return round * COL_W;
    }

    /** Places every match box: round 0 evenly, later rounds centered between their two feeders. */
    private void layoutBoard() {
        boxes.clear();
        List<List<BracketView.Match>> rounds = view.rounds;
        List<float[]> centers = new ArrayList<>();
        for (int r = 0; r < rounds.size(); r++) {
            List<BracketView.Match> round = rounds.get(r);
            float[] cy = new float[round.size()];
            for (int i = 0; i < round.size(); i++) {
                float[] prev = r > 0 ? centers.get(r - 1) : null;
                if (prev != null && 2 * i + 1 < prev.length) {
                    cy[i] = (prev[2 * i] + prev[2 * i + 1]) / 2;
                } else if (prev != null && 2 * i < prev.length) {
                    cy[i] = prev[2 * i];
                } else {
                    cy[i] = TOP + PITCH * (1 << Math.min(r, 20)) * (i + 0.5f);
                }
                boxes.put(round.get(i).id, new Rect(columnX(r), cy[i] - BOX_H / 2, BOX_W, BOX_H));
            }
            centers.add(cy);
        }
        // The 3rd-place match: its own box under the final, in the final's column.
        BracketView.Match third = view.thirdPlace;
        if (third != null && !rounds.isEmpty()) {
            int last = rounds.size() - 1;
            Rect fin = rounds.get(last).isEmpty() ? null : boxes.get(rounds.get(last).get(0).id);
            float y = fin != null ? fin.bottom() + THIRD_GAP : TOP + THIRD_GAP;
            boxes.put(third.id, new Rect(columnX(last), y, BOX_W, BOX_H));
        }
        float bottom = TOP + PITCH;
        for (Rect rect : boxes.values()) {
            bottom = Math.max(bottom, rect.bottom() + PITCH / 2 - BOX_H / 2);
        }
        treeW = Math.max(BOX_W, rounds.size() * COL_W - GAP);
        treeH = bottom;
    }

    /** Builds the board's nodes (connectors under the boxes) into {@code world}. */
    private void buildBoard(CanvasGroup world) {
        boxNodes.clear();
        connectors.clear();
        List<List<BracketView.Match>> rounds = view.rounds;
        Stroke stroke = lineStroke();
        // Elbow connectors: feeder pair → vertical bar halfway → next box.
        for (int r = 1; r < rounds.size(); r++) {
            List<BracketView.Match> prev = rounds.get(r - 1);
            List<BracketView.Match> round = rounds.get(r);
            float midX = columnX(r) - GAP / 2;
            for (int i = 0; i < round.size(); i++) {
                Rect target = boxes.get(round.get(i).id);
                Rect f1 = 2 * i < prev.size() ? boxes.get(prev.get(2 * i).id) : null;
                Rect f2 = 2 * i + 1 < prev.size() ? boxes.get(prev.get(2 * i + 1).id) : null;
                if (target == null || f1 == null) {
                    continue;
                }
                ShapeNode feed = f2 != null
                    ? Shapes.polyline(stroke, f1.right(), f1.centerY(), midX, f1.centerY(), midX, f2.centerY(), f2.right(), f2.centerY())
                    : Shapes.polyline(stroke, f1.right(), f1.centerY(), midX, f1.centerY(), midX, target.centerY());
                ShapeNode out = Shapes.line(midX, target.centerY(), target.x(), target.centerY(), stroke);
                feed.pickable(false);
                out.pickable(false);
                connectors.add(feed);
                connectors.add(out);
                world.add(feed);
                world.add(out);
            }
        }
        for (int r = 0; r < rounds.size(); r++) {
            world.add(TextNode.of(roundName(r)).color(ROUND_HEAD).shadow(false).align(TextNode.Align.CENTER)
                .at(columnX(r) + BOX_W / 2, 2));
            for (BracketView.Match m : rounds.get(r)) {
                Rect rect = boxes.get(m.id);
                if (rect != null) {
                    world.add(matchNode(m, rect));
                }
            }
        }
        BracketView.Match third = view.thirdPlace;
        Rect thirdRect = third == null ? null : boxes.get(third.id);
        if (thirdRect != null) {
            world.add(TextNode.of(Component.translatable("duels_ld.tournament.screen.third_place")).color(ROUND_HEAD).shadow(false)
                .align(TextNode.Align.CENTER).at(thirdRect.centerX(), thirdRect.y() - CAPTION_H - 10));
            world.add(matchNode(third, thirdRect));
        }
    }

    private Stroke lineStroke() {
        // One screen pixel at any zoom.
        return Stroke.of(LINE, 1f / zoom);
    }

    private Component roundName(int round) {
        int fromEnd = view.rounds.size() - 1 - round;
        return switch (fromEnd) {
            case 0 -> Component.translatable("duels_ld.tournament.round.final");
            case 1 -> Component.translatable("duels_ld.tournament.round.semifinal");
            case 2 -> Component.translatable("duels_ld.tournament.round.quarterfinal");
            default -> Component.translatable("duels_ld.tournament.round.n", round + 1);
        };
    }

    private CanvasGroup matchNode(BracketView.Match m, Rect r) {
        CanvasGroup group = CanvasGroup.create();
        float x = r.x(), y = r.y();
        group.add(TextNode.of(m.id).color(CAPTION).shadow(false).scale(0.7f).at(x + 1, y - CAPTION_H + 2));
        group.add(TextNode.of(statusLabel(m)).color(isBye(m) ? SLOT_DIM : statusColor(m.status)).shadow(false).scale(0.7f)
            .align(TextNode.Align.RIGHT).at(x + BOX_W - 1, y - CAPTION_H + 2));

        RoundedBox box = RoundedBox.of(x, y, BOX_W, BOX_H).style(styleFor(m.id));
        boxNodes.put(m.id, box);
        group.add(box);
        side(group, m, m.a, 1, x, y);
        side(group, m, m.b, 2, x, y + ROW_H);
        group.add(Shapes.rect(x + 1, y + ROW_H - 0.5f, BOX_W - 2, 1).fill(DIVIDER));
        group.tooltip(() -> panning ? null : matchTooltip(m));
        return group;
    }

    private void side(CanvasGroup group, BracketView.Match m, BracketView.Side s, int index, float x, float rowY) {
        boolean top = index == 1;
        boolean won = m.winner == index;
        boolean lost = m.winner != 0 && !won;
        boolean filled = !s.bye && !s.name.isEmpty();
        float innerY = rowY + (top ? 1 : 0);
        float innerH = ROW_H - 1;
        if (won) {
            group.add(Shapes.rect(x + 1, innerY, BOX_W - SCORE_W - 1, innerH).fill(ROW_WIN));
        }
        group.add(Shapes.rect(x + BOX_W - SCORE_W, innerY, SCORE_W - 1, innerH).fill(SCORE_BG));
        // A BYE pairing was never played: no score and no record, only the ✓ for who goes on.
        boolean byePairing = isBye(m);
        if (filled && !byePairing) {
            group.add(TextNode.of(String.valueOf(s.score)).color(won ? SCORE_WIN : SCORE).shadow(false)
                .align(TextNode.Align.CENTER).at(x + BOX_W - SCORE_W / 2 - 0.5f, rowY + 3));
        }

        float nameX = x + 4;
        ItemStackNode icon = kitIcon(s, x + 3, rowY + 1.5f);
        if (icon != null) {
            group.add(icon);
            nameX = x + 15;
        }
        float nameRight = x + BOX_W - SCORE_W - 3;
        if (won) {
            group.add(Icons.check(8, CHECK).at(nameRight - 8, rowY + 2.5f));
            nameRight -= 10;
        }
        if (filled && !byePairing && !s.record.isEmpty()) {
            // Rounds won–lost over the tournament: tiny and dim, left of the score.
            float recordW = Minecraft.getInstance().font.width(s.record) * RECORD_SCALE;
            group.add(TextNode.of(s.record).color(RECORD).shadow(false).scale(RECORD_SCALE)
                .align(TextNode.Align.RIGHT).at(nameRight, rowY + 4));
            nameRight -= recordW + 3;
        }
        Component name;
        int color;
        if (s.bye) {
            name = Component.translatable("duels_ld.tournament.bye").withStyle(ChatFormatting.ITALIC);
            color = SLOT_DIM;
        } else if (s.name.isEmpty()) {
            name = Component.translatable("duels_ld.tournament.tbd").withStyle(ChatFormatting.ITALIC);
            color = SLOT_DIM;
        } else if (s.out) {
            name = Component.literal(s.name).withStyle(ChatFormatting.STRIKETHROUGH);
            color = NAME_DIM;
        } else {
            name = Component.literal(s.name);
            color = won ? NAME_WIN : lost ? NAME_DIM : NAME;
        }
        group.add(TextNode.of(name).color(color).shadow(false).maxWidth((int) Math.max(10, nameRight - nameX))
            .ellipsis(true).at(nameX, rowY + 3));
    }

    /** Decided by a BYE (nobody played it). */
    private static boolean isBye(BracketView.Match m) {
        return "COMPLETED".equals(m.status) && "bye".equals(m.reason);
    }

    /** Decoded kit icon stacks (the spell book with its look), by their JSON. */
    private static final Map<String, ItemStack> ICON_STACKS = new HashMap<>();

    @Nullable
    private static ItemStackNode kitIcon(BracketView.Side s, float x, float y) {
        ItemStack stack = ItemStack.EMPTY;
        if (s.kitIconStack != null && !s.kitIconStack.isEmpty()) {
            if (ICON_STACKS.size() > 64) {
                ICON_STACKS.clear();
            }
            stack = ICON_STACKS.computeIfAbsent(s.kitIconStack, json -> {
                var connection = Minecraft.getInstance().getConnection();
                return connection == null ? ItemStack.EMPTY
                    : net.ledok.duels_ld.tournament.RewardItems.decode(json, connection.registryAccess());
            });
        }
        if (stack.isEmpty() && !s.kitIcon.isEmpty()) {
            ResourceLocation id = ResourceLocation.tryParse(s.kitIcon);
            Item item = id == null ? null : BuiltInRegistries.ITEM.getOptional(id).orElse(null);
            if (item != null && item != Items.AIR) {
                stack = new ItemStack(item);
            }
        }
        if (stack.isEmpty()) {
            return null;
        }
        ItemStackNode node = ItemStackNode.of(stack, x, y, 10).decorations(false).stackTooltip(false);
        if (!s.kit.isEmpty()) {
            node.tooltip(Component.translatable("duels_ld.tournament.screen.tip.kit", kitName(s.kit)));
        }
        return node;
    }

    /** "paladin_holy" → "Paladin Holy". */
    private static String kitName(String kit) {
        String[] words = kit.replace('-', '_').split("_");
        StringBuilder out = new StringBuilder();
        for (String w : words) {
            if (w.isEmpty()) {
                continue;
            }
            if (!out.isEmpty()) {
                out.append(' ');
            }
            out.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return out.toString();
    }

    private static Component statusLabel(BracketView.Match m) {
        if (isBye(m)) {
            return Component.translatable("duels_ld.tournament.screen.status.bye");
        }
        return switch (m.status) {
            case "CONFIRMING" -> Component.translatable("duels_ld.tournament.screen.status.confirming", m.readySecondsLeft);
            case "IN_PROGRESS" -> Component.translatable("duels_ld.tournament.screen.status.in_progress", Math.max(1, m.liveRound));
            case "WAITING", "PENDING", "PICKING", "COMPLETED" ->
                Component.translatable("duels_ld.tournament.status." + m.status.toLowerCase(Locale.ROOT));
            default -> Component.literal(m.status);
        };
    }

    private static int statusColor(String status) {
        return switch (status) {
            case "PENDING" -> 0xFFB0B0B0;
            case "CONFIRMING" -> 0xFFE8C547;
            case "PICKING" -> 0xFFB18CF0;
            case "IN_PROGRESS" -> 0xFF6FD36F;
            default -> CAPTION;
        };
    }

    private List<Component> matchTooltip(BracketView.Match m) {
        List<Component> lines = new ArrayList<>();
        lines.add(Component.translatable("duels_ld.tournament.screen.menu.title", m.id, matchName(m)));
        for (BracketView.Side s : List.of(m.a, m.b)) {
            if (playable(s) && !isBye(m) && !s.record.isEmpty()) {
                lines.add(Component.translatable("duels_ld.tournament.screen.tip.record", s.name, s.record)
                    .withStyle(ChatFormatting.GRAY));
            }
        }
        if (!m.arena.isEmpty()) {
            lines.add(Component.translatable("duels_ld.tournament.screen.tip.arena", m.arena).withStyle(ChatFormatting.GRAY));
        }
        if (!m.reason.isEmpty()) {
            lines.add(Component.translatable("duels_ld.tournament.screen.tip.reason",
                Component.translatableWithFallback("duels_ld.tournament.screen.reason." + m.reason, m.reason))
                .withStyle(ChatFormatting.GRAY));
        }
        if (!m.a.kit.isEmpty() || !m.b.kit.isEmpty()) {
            lines.add(Component.translatable("duels_ld.tournament.screen.tip.kits",
                m.a.kit.isEmpty() ? "?" : kitName(m.a.kit), m.b.kit.isEmpty() ? "?" : kitName(m.b.kit))
                .withStyle(ChatFormatting.GRAY));
        }
        if (m.spectators > 0) {
            lines.add(Component.translatable("duels_ld.tournament.screen.tip.spectators", m.spectators)
                .withStyle(ChatFormatting.GRAY));
        }
        if (view.staff) {
            lines.add(Component.translatable("duels_ld.tournament.screen.tip.staff").withStyle(ChatFormatting.DARK_GRAY));
        } else if (isLive(m)) {
            lines.add(Component.translatable("duels_ld.tournament.screen.tip.watch").withStyle(ChatFormatting.DARK_GRAY));
        }
        return lines;
    }

    private BoxStyle styleFor(String id) {
        if (id.equals(hovered)) {
            return BOX_STYLE_HOVER;
        }
        return id.equals(mine) ? BOX_STYLE_MINE : BOX_STYLE;
    }

    private void setHovered(@Nullable String id) {
        if (java.util.Objects.equals(id, hovered)) {
            return;
        }
        String old = hovered;
        hovered = id;
        if (old != null && boxNodes.containsKey(old)) {
            boxNodes.get(old).style(styleFor(old));
        }
        if (id != null && boxNodes.containsKey(id)) {
            boxNodes.get(id).style(styleFor(id));
        }
    }

    @Nullable
    private String matchAt(float worldX, float worldY) {
        for (Map.Entry<String, Rect> e : boxes.entrySet()) {
            Rect r = e.getValue();
            if (worldX >= r.x() && worldX <= r.right() && worldY >= r.y() - CAPTION_H && worldY <= r.bottom()) {
                return e.getKey();
            }
        }
        return null;
    }

    /** Every match in play order: round by round, then the 3rd-place match. */
    private List<BracketView.Match> allMatches() {
        List<BracketView.Match> all = new ArrayList<>();
        for (List<BracketView.Match> round : view.rounds) {
            all.addAll(round);
        }
        if (view.thirdPlace != null) {
            all.add(view.thirdPlace);
        }
        return all;
    }

    private boolean isThird(BracketView.Match m) {
        return view.thirdPlace != null && view.thirdPlace.id.equals(m.id);
    }

    /** The round's name, or "3rd place" for the 3rd-place match. */
    private Component matchName(BracketView.Match m) {
        return isThird(m) ? Component.translatable("duels_ld.tournament.screen.third_place") : roundName(m.round);
    }

    @Nullable
    private BracketView.Match match(String id) {
        for (BracketView.Match m : allMatches()) {
            if (m.id.equals(id)) {
                return m;
            }
        }
        return null;
    }

    /** The viewer's current match: the earliest one not completed (3rd place after all rounds), else their last one. */
    @Nullable
    private String myMatchId() {
        if (view.viewer.isEmpty()) {
            return null;
        }
        String last = null;
        for (BracketView.Match m : allMatches()) {
            if (view.viewer.equals(m.a.uuid) || view.viewer.equals(m.b.uuid)) {
                if (!"COMPLETED".equals(m.status)) {
                    return m.id;
                }
                last = m.id;
            }
        }
        return last;
    }

    // ── Results ─────────────────────────────────────────────────────────────

    /** The finished tournament's places 1–4 and how 3rd was decided; null while there are no placings. */
    @Nullable
    private CanvasGroup buildResults() {
        resultsW = 0;
        resultsH = 0;
        if (view.placings == null || view.placings.isEmpty()) {
            return null;
        }
        Font font = Minecraft.getInstance().font;
        float pad = 6, lineH = 10, noteScale = 0.7f;
        Component title = Component.translatable("duels_ld.tournament.screen.results");
        float placeW = 0, nameW = 0, recordW = 0;
        for (BracketView.Placing p : view.placings) {
            placeW = Math.max(placeW, font.width(placeLabel(p.place)));
            nameW = Math.max(nameW, font.width(p.name));
            recordW = Math.max(recordW, font.width(p.record));
        }
        nameW = Math.min(nameW, 110);
        float inner = Math.max(font.width(title), placeW + 5 + nameW + (recordW > 0 ? 6 + recordW : 0));
        Component note = thirdNote();
        if (note != null) {
            inner = Math.max(inner, Math.min(150, font.width(note) * noteScale));
        }

        CanvasGroup group = CanvasGroup.create();
        RoundedBox bg = RoundedBox.of(1, 1).fill(RESULTS_BG).border(BOX_BORDER, 1).radius(3);
        group.add(bg);
        float y = pad;
        group.add(TextNode.of(title).color(ROUND_HEAD).shadow(false).at(pad, y));
        y += 12;
        for (BracketView.Placing p : view.placings) {
            int color = placeColor(p.place);
            group.add(TextNode.of(placeLabel(p.place)).color(color).shadow(false).at(pad, y));
            group.add(TextNode.of(Component.literal(p.name)).color(color).shadow(false)
                .maxWidth((int) Math.max(10, nameW)).ellipsis(true).at(pad + placeW + 5, y));
            if (!p.record.isEmpty()) {
                group.add(TextNode.of(p.record).color(p.place >= 4 ? RECORD : CAPTION).shadow(false)
                    .align(TextNode.Align.RIGHT).at(pad + inner, y));
            }
            y += lineH;
        }
        if (note != null) {
            y += 2;
            TextNode noteNode = TextNode.of(note).color(CAPTION).shadow(false).scale(noteScale)
                .maxWidth((int) (inner / noteScale)).at(pad, y);
            group.add(noteNode);
            y += noteNode.height(font);
        }
        resultsW = inner + 2 * pad;
        resultsH = y + pad - 2;
        bg.size(resultsW, resultsH);
        return group;
    }

    private static Component placeLabel(int place) {
        return Component.translatableWithFallback("duels_ld.tournament.screen.place." + place, place + ".");
    }

    private static int placeColor(int place) {
        return switch (place) {
            case 1 -> GOLD;
            case 2 -> SILVER;
            case 3 -> BRONZE;
            default -> FOURTH;
        };
    }

    /** "3rd decided by rounds" and so on, from {@code thirdHow}; null when unknown. */
    @Nullable
    private Component thirdNote() {
        String how = view.thirdHow == null ? "" : view.thirdHow;
        return switch (how) {
            case "rounds", "match", "walkover", "shared" -> Component.translatable("duels_ld.tournament.screen.results.how." + how);
            default -> null;
        };
    }

    // ── Pan and zoom ────────────────────────────────────────────────────────

    /** Fits the whole tree (zoom 0.5–1), or starts at the left edge when it is wider even then. */
    private void resetView(boolean animate) {
        if (viewportW <= 1 || viewportH <= 1) {
            return;
        }
        // Keep the results panel's strip free so it never covers the tree after a reset.
        float reserve = results != null ? resultsW + RESULTS_INSET : 0;
        float availW = Math.max(60, viewportW - 2 * MARGIN - reserve);
        float fit = Math.min(availW / treeW, (viewportH - 2 * MARGIN) / treeH);
        float z = clamp(fit, MIN_ZOOM, 1f);
        float x = treeW * z <= availW ? (viewportW - reserve - treeW * z) / 2 : MARGIN;
        float y = treeH * z <= viewportH - 2 * MARGIN ? (viewportH - treeH * z) / 2 : MARGIN;
        viewPlaced = true;
        moveTo(x, y, z, animate);
    }

    private void centerOnMine() {
        Rect r = mine == null ? null : boxes.get(mine);
        if (r == null) {
            return;
        }
        float z = Math.max(zoom, 1f);
        moveTo(viewportW / 2 - r.centerX() * z, viewportH / 2 - r.centerY() * z, z, true);
    }

    private void moveTo(float x, float y, float z, boolean animate) {
        canvas.cancelAnimation(VIEW_ANIM);
        if (!animate) {
            setView(x, y, z);
            return;
        }
        float x0 = panX, y0 = panY, z0 = zoom;
        canvas.animate(VIEW_ANIM, Animation.of(240, Easing.OUT_CUBIC,
            t -> setView(x0 + (x - x0) * t, y0 + (y - y0) * t, z0 + (z - z0) * t)));
    }

    private void setView(float x, float y, float z) {
        boolean zoomed = z != zoom;
        zoom = z;
        panX = x;
        panY = y;
        clampPan();
        if (zoomed) {
            Stroke stroke = lineStroke();
            for (ShapeNode line : connectors) {
                line.stroke(stroke);
            }
            if (zoomLabel != null) {
                zoomLabel.text(zoomText());
            }
        }
    }

    /** Keeps at least a strip of the tree on screen. */
    private void clampPan() {
        float keep = 40;
        panX = clamp(panX, keep - treeW * zoom, Math.max(keep, viewportW - keep));
        panY = clamp(panY, keep - treeH * zoom, Math.max(keep, viewportH - keep));
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }

    /** The board area: clips, draws the background, owns all mouse input (drag pans, wheel zooms, click opens). */
    private final class Viewport extends CanvasGroup implements Interactive, Resizable {
        private float w = 1, h = 1;
        private final RoundedBox background = RoundedBox.of(1, 1).fill(BG);
        private final CanvasGroup world = CanvasGroup.create();
        @Nullable private final TextNode empty;
        private boolean pressed;
        private float moved;

        Viewport() {
            add(background);
            add(world);
            results = buildResults();
            if (results != null) {
                add(results);
            }
            if (view.rounds.isEmpty()) {
                empty = add(TextNode.of(Component.translatable("duels_ld.tournament.screen.empty", view.entrants))
                    .color(DIALOG_DIM).shadow(false).align(TextNode.Align.CENTER));
            } else {
                empty = null;
                buildBoard(world);
            }
        }

        @Override
        public void resize(float width, float height) {
            if (width == w && height == h) {
                return;
            }
            w = width;
            h = height;
            background.size(w, h);
            viewportW = w;
            viewportH = h;
            if (!viewPlaced) {
                resetView(false);
            } else {
                clampPan();
            }
        }

        @Override
        public Rect bounds() {
            return new Rect(0, 0, w, h);
        }

        @Override
        protected boolean clipsChildrenForPicking() {
            return true;
        }

        @Override
        protected void draw(CanvasRenderContext ctx) {
            world.transform.translate(panX, panY).scale(zoom);
            if (empty != null) {
                empty.at(w / 2, h / 2 - 4);
            }
            if (results != null) {
                results.at(w - resultsW - RESULTS_INSET, RESULTS_INSET);
            }
            ctx.pushClip(new Rect(0, 0, w, h));
            super.draw(ctx);
            ctx.popClip();
        }

        /** Over the results panel: no box hover or click through it. */
        private boolean overResults(float x, float y) {
            return results != null && x >= w - resultsW - RESULTS_INSET && x <= w - RESULTS_INSET
                && y >= RESULTS_INSET && y <= RESULTS_INSET + resultsH;
        }

        private float[] toWorld(float x, float y) {
            return new float[]{(x - panX) / zoom, (y - panY) / zoom};
        }

        @Override
        public boolean onMouseDown(float x, float y, int button) {
            if (button != 0 && button != 2) {
                return false;
            }
            canvas.cancelAnimation(VIEW_ANIM);
            pressed = true;
            moved = 0;
            return true;
        }

        @Override
        public void onMouseDrag(float x, float y, float dx, float dy, int button) {
            if (!pressed) {
                return;
            }
            moved += Math.abs(dx) + Math.abs(dy);
            if (moved >= 3) {
                panning = true;
            }
            setView(panX + dx, panY + dy, zoom);
        }

        @Override
        public void onMouseUp(float x, float y, int button) {
            boolean click = pressed && moved < 3 && button == 0 && x > -1e5f;
            pressed = false;
            panning = false;
            if (click && !overResults(x, y)) {
                float[] p = toWorld(x, y);
                String id = matchAt(p[0], p[1]);
                BracketView.Match m = id == null ? null : match(id);
                if (m != null && view.staff) {
                    openActions(m);
                } else if (m != null && isLive(m)) {
                    openWatch(m); // everyone may watch a running match
                }
            }
        }

        @Override
        public boolean onMouseMove(float x, float y) {
            if (overResults(x, y)) {
                setHovered(null);
                return false;
            }
            float[] p = toWorld(x, y);
            setHovered(matchAt(p[0], p[1]));
            return false;
        }

        @Override
        public void onHoverChanged(boolean hover) {
            if (!hover) {
                setHovered(null);
            }
        }

        @Override
        public boolean onScroll(float x, float y, double delta) {
            if (view.rounds.isEmpty()) {
                return false;
            }
            float z = clamp(zoom * (float) Math.pow(1.15, delta), MIN_ZOOM, MAX_ZOOM);
            if (z == zoom) {
                return true;
            }
            canvas.cancelAnimation(VIEW_ANIM);
            float[] p = toWorld(x, y);
            setView(x - p[0] * z, y - p[1] * z, z);
            return true;
        }

        @Override
        public Cursor cursor() {
            if (panning) {
                return Cursor.MOVE;
            }
            return view.staff && hovered != null ? Cursor.HAND : Cursor.DEFAULT;
        }
    }

    // ── Staff actions ───────────────────────────────────────────────────────

    private Flex dialog(float width, int fill, int border) {
        Flex box = Flex.column().gap(6).padding(Insets.of(10));
        box.sizing(Sizing.fixed(width), Sizing.content());
        box.background(UiTheme.flatOutline(fill, border));
        return box;
    }

    private static Component sideName(BracketView.Side s) {
        if (s.bye) {
            return Component.translatable("duels_ld.tournament.bye");
        }
        return s.name.isEmpty() ? Component.translatable("duels_ld.tournament.tbd") : Component.literal(s.name);
    }

    private static boolean playable(BracketView.Side s) {
        return !s.bye && !s.name.isEmpty();
    }

    private void openActions(BracketView.Match m) {
        float inner = 220;
        Flex box = dialog(inner + 20, DIALOG_BG, DIALOG_BORDER);
        box.item(text(Component.translatable("duels_ld.tournament.screen.menu.title", m.id, matchName(m)), DIALOG_INK));
        box.item(WagerUi.wrapped(Component.translatable("duels_ld.tournament.screen.menu.vs", sideName(m.a), sideName(m.b))
            .append(Component.literal("  ·  ")).append(statusLabel(m)), DIALOG_DIM, inner));
        Modal[] modal = new Modal[1];
        Runnable close = () -> modal[0].close();

        if (isLive(m)) {
            box.item(watchButton(m, inner, close));
        }
        if (!"COMPLETED".equals(m.status)) {
            box.item(button(Component.translatable("duels_ld.tournament.screen.menu.start"), inner, 18, T.accentDark, T.accent, T.accent,
                () -> {
                    close.run();
                    sendAction("check_start", m.id, 0, "");
                }));
        }
        for (int side = 1; side <= 2; side++) {
            BracketView.Side s = side == 1 ? m.a : m.b;
            if (!playable(s)) {
                continue;
            }
            int which = side;
            box.item(button(Component.translatable("duels_ld.tournament.screen.menu.award", s.name), inner, 18,
                T.panel, T.accent, T.hairline, () -> {
                    close.run();
                    confirm(Component.translatable("duels_ld.tournament.screen.confirm.award", m.id, s.name),
                        () -> sendAction("award", m.id, which, ""));
                }));
        }
        Button restart = button(Component.translatable("duels_ld.tournament.screen.menu.restart"), inner, 18,
            T.panel, T.accent, T.hairline, () -> {
                close.run();
                confirm(Component.translatable("duels_ld.tournament.screen.confirm.restart", m.id),
                    () -> sendAction("restart", m.id, 0, ""));
            });
        restart.enabled(m.canRestart);
        if (!m.canRestart) {
            restart.tooltip(Component.translatable(restartBlockedKey(m)));
        }
        box.item(restart);
        for (int side = 1; side <= 2; side++) {
            BracketView.Side s = side == 1 ? m.a : m.b;
            if (!playable(s) || s.out) {
                continue;
            }
            int which = side;
            box.item(button(Component.translatable("duels_ld.tournament.screen.menu.dq", s.name), inner, 18,
                T.dangerDark, T.danger, T.danger, () -> {
                    close.run();
                    confirm(Component.translatable("duels_ld.tournament.screen.confirm.dq", s.name),
                        () -> sendAction("dq", m.id, which, ""));
                }));
        }
        box.item(button(Component.translatable("duels_ld.tournament.screen.menu.close"), inner, 18, T.panel, T.accent, T.hairline, close));
        modal[0] = Modal.open(canvas, box);
        modal[0].closeOnClickOutside(true);
    }

    /** Being fought now (spectators can join). */
    private static boolean isLive(BracketView.Match m) {
        return "IN_PROGRESS".equals(m.status) || "PICKING".equals(m.status);
    }

    private Button watchButton(BracketView.Match m, float inner, Runnable close) {
        Button watch = button(Component.translatable("duels_ld.tournament.screen.menu.watch"), inner, 18,
            T.accentDark, T.accent, T.accent, () -> {
                close.run();
                sendAction("watch", m.id, 0, "");
            });
        watch.tooltip(Component.translatable("duels_ld.tournament.screen.menu.watch.hint"));
        return watch;
    }

    /** Players' menu for a running match: [Watch] and [Close]. */
    private void openWatch(BracketView.Match m) {
        float inner = 200;
        Flex box = dialog(inner + 20, DIALOG_BG, DIALOG_BORDER);
        box.item(text(Component.translatable("duels_ld.tournament.screen.menu.title", m.id, matchName(m)), DIALOG_INK));
        box.item(WagerUi.wrapped(Component.translatable("duels_ld.tournament.screen.menu.vs", sideName(m.a), sideName(m.b))
            .append(Component.literal("  ·  ")).append(statusLabel(m)), DIALOG_DIM, inner));
        Modal[] modal = new Modal[1];
        Runnable close = () -> modal[0].close();
        box.item(watchButton(m, inner, close));
        box.item(button(Component.translatable("duels_ld.tournament.screen.menu.close"), inner, 18, T.panel, T.accent, T.hairline, close));
        modal[0] = Modal.open(canvas, box);
        modal[0].closeOnClickOutside(true);
    }

    private String restartBlockedKey(BracketView.Match m) {
        if ("FINISHED".equals(view.state) || "CANCELLED".equals(view.state)) {
            return "duels_ld.tournament.screen.menu.restart.over";
        }
        if ("WAITING".equals(m.status) || "PENDING".equals(m.status)) {
            return "duels_ld.tournament.screen.menu.restart.not_started";
        }
        return "duels_ld.tournament.screen.menu.restart.locked";
    }

    /** One-step "Are you sure?" before an award, restart or disqualification. */
    private void confirm(Component question, Runnable onYes) {
        float inner = 240;
        Flex box = dialog(inner + 20, DIALOG_BG, DIALOG_BORDER);
        box.item(text(Component.translatable("duels_ld.tournament.screen.confirm.title"), DIALOG_INK));
        box.item(WagerUi.wrapped(question, DIALOG_DIM, inner));
        Modal[] modal = new Modal[1];
        Flex buttons = Flex.row().gap(6).justify(Justify.END);
        buttons.sizing(Sizing.fill(), Sizing.content());
        Button cancel = button(Component.translatable("duels_ld.tournament.screen.cancel"), 18, T.panel, T.accent, T.hairline,
            () -> modal[0].close());
        buttons.item(cancel);
        buttons.item(button(Component.translatable("duels_ld.tournament.screen.confirm.yes"), 18, T.dangerDark, T.danger, T.danger,
            () -> {
                modal[0].close();
                onYes.run();
            }));
        box.item(buttons);
        modal[0] = Modal.open(canvas, box);
        canvas.focus(cancel);
    }

    // ── Double warning (spec §4) ────────────────────────────────────────────

    /** The server refused a plain Start Match: warning 1/2, then 2/2. */
    public void showWarning(BracketWarningPayload p) {
        canvas.closePopups();
        float inner = 300;
        Flex box = dialog(inner + 20, WARN_BG, WARN);
        box.item(text(Component.translatable("duels_ld.tournament.screen.warn1.title"), WARN));
        box.item(WagerUi.wrapped(Component.translatable("duels_ld.tournament.screen.warn1.intro", p.series()), DIALOG_INK, inner));
        for (Component reason : p.reasons()) {
            box.item(WagerUi.wrapped(Component.literal("• ").append(reason), 0xFFE8DDB0, inner));
        }
        Flex buttons = Flex.row().gap(6).justify(Justify.END);
        buttons.sizing(Sizing.fill(), Sizing.content());
        Modal[] modal = new Modal[1];
        buttons.item(button(Component.translatable("duels_ld.tournament.screen.warn1.proceed"), 18, WARN_DARK, 0xFF8A7020, WARN,
            () -> {
                modal[0].close();
                showCritical(p);
            }));
        Button cancel = button(Component.translatable("duels_ld.tournament.screen.cancel"), 18, T.panel, T.accent, T.hairline,
            () -> modal[0].close());
        buttons.item(cancel);
        box.item(buttons);
        modal[0] = Modal.open(canvas, box);
        warningOne = modal[0];
        modal[0].onClose(() -> {
            if (warningOne == modal[0]) {
                warningOne = null;
            }
        });
        canvas.focus(cancel);
    }

    private void showCritical(BracketWarningPayload p) {
        float inner = 300;
        Flex box = dialog(inner + 20, CRIT_BG, CRIT);
        box.item(text(Component.translatable("duels_ld.tournament.screen.warn2.title"), CRIT));
        box.item(WagerUi.wrapped(Component.translatable("duels_ld.tournament.screen.warn2.text", p.series()), DIALOG_INK, inner));
        Modal[] modal = new Modal[1];
        criticalButtons.clear();
        criticalShown = -1;
        if (p.options().isEmpty()) {
            box.item(WagerUi.wrapped(Component.translatable("duels_ld.tournament.screen.warn2.none"), 0xFFE8B0A8, inner));
        }
        for (String option : p.options()) {
            Component label;
            Runnable action;
            switch (option) {
                case "force" -> {
                    label = Component.translatable("duels_ld.tournament.screen.warn2.force");
                    action = () -> {
                        modal[0].close();
                        sendAction("start", p.series(), 0, "force");
                    };
                }
                case "bye" -> {
                    label = Component.translatable("duels_ld.tournament.screen.warn2.bye", p.presentName());
                    action = () -> {
                        modal[0].close();
                        sendAction("start", p.series(), 0, "bye");
                    };
                }
                case "assign" -> {
                    label = Component.translatable("duels_ld.tournament.screen.warn2.assign");
                    action = () -> {
                        modal[0].close();
                        askPlayer(p.series());
                    };
                }
                default -> {
                    continue;
                }
            }
            Button b = button(label, inner, 18, CRIT_DARK, 0xFF9A2A2A, CRIT, action);
            b.enabled(false);
            criticalButtons.add(new CountdownButton(b, label));
            box.item(b);
        }
        Button cancel = button(Component.translatable("duels_ld.tournament.screen.cancel"), inner, 18, T.panel, T.accent, T.hairline,
            () -> modal[0].close());
        box.item(cancel);
        criticalOpenedAt = Util.getMillis();
        tickCritical();
        modal[0] = Modal.open(canvas, box);
        modal[0].onClose(criticalButtons::clear);
        canvas.focus(cancel);
    }

    /** Counts the 2 s down on the critical buttons, then enables them. */
    private void tickCritical() {
        if (criticalButtons.isEmpty()) {
            return;
        }
        long left = CRITICAL_DELAY_MS - (Util.getMillis() - criticalOpenedAt);
        int secs = (int) Math.max(0, (left + 999) / 1000);
        if (secs == criticalShown) {
            return;
        }
        criticalShown = secs;
        for (CountdownButton cb : criticalButtons) {
            cb.button().label(secs > 0 ? Component.empty().append(cb.label()).append(" (" + secs + ")") : cb.label());
            cb.button().enabled(secs == 0);
        }
    }

    /** Assign Player Manually: a name, then start with "assign:<name>". */
    private void askPlayer(String series) {
        float inner = 260;
        Flex box = dialog(inner + 20, CRIT_BG, CRIT);
        box.item(text(Component.translatable("duels_ld.tournament.screen.warn2.assign"), CRIT));
        box.item(WagerUi.wrapped(Component.translatable("duels_ld.tournament.screen.assign.hint"), DIALOG_INK, inner));
        TextField field = new TextField(inner, "", s -> {
        });
        field.hint(Component.translatable("duels_ld.tournament.screen.assign.placeholder").getString());
        field.maxLength(16);
        box.item(field);
        Modal[] modal = new Modal[1];
        Runnable submit = () -> {
            String name = field.text().trim();
            if (!name.isEmpty()) {
                modal[0].close();
                sendAction("start", series, 0, "assign:" + name);
            }
        };
        field.onSubmit(submit);
        Flex buttons = Flex.row().gap(6).justify(Justify.END);
        buttons.sizing(Sizing.fill(), Sizing.content());
        buttons.item(button(Component.translatable("duels_ld.tournament.screen.cancel"), 18, T.panel, T.accent, T.hairline,
            () -> modal[0].close()));
        buttons.item(button(Component.translatable("duels_ld.tournament.screen.assign.confirm"), 18, CRIT_DARK, 0xFF9A2A2A, CRIT, submit));
        box.item(buttons);
        modal[0] = Modal.open(canvas, box);
        canvas.focus(field);
    }

    @Override
    protected void onCanvasFrame(float partialTick) {
        super.onCanvasFrame(partialTick);
        tickCritical();
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        // Warning 1/2: Enter cancels, whatever has focus.
        if (warningOne != null && (keyCode == 257 || keyCode == 335)) {
            warningOne.close();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }
}
