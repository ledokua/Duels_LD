package net.ledok.duels_ld.client;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.ledok.duels_ld.tournament.AdminView;
import net.ledok.duels_ld.tournament.net.AdminActionPayload;
import net.ledok.vectorlib.client.canvas.BoxStyle;
import net.ledok.vectorlib.client.canvas.CanvasNode;
import net.ledok.vectorlib.client.canvas.CanvasRenderContext;
import net.ledok.vectorlib.client.canvas.Colors;
import net.ledok.vectorlib.client.canvas.TextNode;
import net.ledok.vectorlib.client.canvas.Theme;
import net.ledok.vectorlib.client.canvas.VectorCanvas;
import net.ledok.vectorlib.client.canvas.layout.Align;
import net.ledok.vectorlib.client.canvas.layout.Flex;
import net.ledok.vectorlib.client.canvas.layout.Insets;
import net.ledok.vectorlib.client.canvas.layout.Justify;
import net.ledok.vectorlib.client.canvas.layout.Sizing;
import net.ledok.vectorlib.client.canvas.widget.Button;
import net.ledok.vectorlib.client.canvas.widget.Dropdown;
import net.ledok.vectorlib.client.canvas.widget.Modal;
import net.ledok.vectorlib.client.canvas.widget.NumberField;
import net.ledok.vectorlib.client.canvas.widget.ScrollPanel;
import net.ledok.vectorlib.client.canvas.widget.TabBar;
import net.ledok.vectorlib.client.canvas.widget.TextField;
import net.ledok.vectorlib.client.canvas.widget.Toggle;
import net.ledok.vectorlib.client.canvas.widget.Widget;
import net.ledok.vectorlib.client.canvas.widget.WidgetStyle;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.jetbrains.annotations.Nullable;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The tournament admin panel: lifecycle buttons, the settings form, the audit log and past tournaments, built as one
 * VectorLib node that any host embeds at a fixed size (Eden's Moderation window, or {@link TournamentAdminScreen}).
 *
 * <p>One shared instance ({@link #instance()}) holds the latest {@link AdminView}. A host calls {@link #onShown()} /
 * {@link #onHidden()} around showing it, sets a rebuild hook, and calls {@link #build(float, float)} again whenever the
 * hook runs (each server update). Every build keeps the selected tab, the scroll position and a field being typed in.
 */
public final class TournamentAdminPanel {

    private static final TournamentAdminPanel INSTANCE = new TournamentAdminPanel();
    private static final String L = "duels_ld.tournament.admin.";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

    /** Settings sections, in order: section id, then its keys. Keys the server adds later go to "other". */
    private static final String[][] GROUPS = {
        {"format", "maxParticipants", "minPlayers", "bestOf"},
        {"launch", "launchMode", "breakSeconds", "activeArenas", "arenas"},
        {"progression", "progression", "includeSkillTree", "keepBuffs", "ownGear", "level", "hpMode", "damageMultiplier"},
        {"bans", "bans", "bansPerPlayer", "banSeconds", "pickSeconds"},
        {"timers", "readySeconds", "countdownSeconds", "roundSeconds", "overtimeSeconds", "overtimeHealing", "maxReplays"},
        {"disconnects", "disconnect", "reconnectSeconds"},
        {"rewards", "rewardCommand"},
    };

    // Compact sizes, tuned for Eden's 424 × 288 content area.
    private static final float GAP = 3;
    private static final float CTRL_H = 16;
    private static final float TAB_H = 14;
    private static final float FOOTER_H = 18;
    private static final float BAR_W = 6;
    private static final float HINT_SCALE = 0.75f;

    public enum Tab { SETTINGS, AUDIT, HISTORY }

    private AdminView view = new AdminView();
    private boolean shown;
    @Nullable private Runnable rebuildHook;
    @Nullable private Theme hostTheme;

    private Tab tab = Tab.SETTINGS;
    private final Map<Tab, Float> scrollByTab = new EnumMap<>(Tab.class);

    // The last build, read by the next one (scroll, focused field).
    @Nullable private Flex root;
    @Nullable private ScrollPanel scroll;
    private float builtW, builtH;
    @Nullable private Theme builtTheme;
    private final Map<String, Widget> controls = new HashMap<>();
    /** Bumped per build: commits from fields of an older build (their focus loss as they go away) are dropped. */
    private int gen;
    @Nullable private Widget pendingFocus;
    private float headerH;

    /** Values sent but not yet answered, by key (no double send from Enter + focus loss). */
    private final Map<String, String> sent = new HashMap<>();
    /** Keys the player just committed: their field takes the server's value even while focused. */
    private final Set<String> committed = new LinkedHashSet<>();

    private TournamentAdminPanel() {
    }

    // ── Host API ────────────────────────────────────────────────────────────

    /** The one panel; it outlives screens, so a host can show it again later. */
    public static TournamentAdminPanel instance() {
        return INSTANCE;
    }

    /** The latest view from the server. */
    public AdminView view() {
        return view;
    }

    /** Whether a host is showing the panel (between {@link #onShown()} and {@link #onHidden()}). */
    public boolean isShown() {
        return shown;
    }

    /**
     * Run when an update arrives while the panel is shown: the host then calls {@link #build} again. The last caller
     * wins, so set it when you start showing the panel. Without a hook the panel refills its last node in place.
     */
    public void setRebuildHook(@Nullable Runnable hook) {
        this.rebuildHook = hook;
    }

    @Nullable
    public Runnable rebuildHook() {
        return rebuildHook;
    }

    /** Colors for {@link #build(float, float)}; null = Duels' current theme ({@link UiTheme#current()}). */
    public void theme(@Nullable Theme theme) {
        this.hostTheme = theme;
    }

    /** The panel is on screen: subscribes to live updates (the server answers with a fresh view). */
    public void onShown() {
        if (!shown) {
            shown = true;
            send("subscribe", "", "");
        }
    }

    /** The panel is gone: unsubscribes. */
    public void onHidden() {
        if (shown) {
            shown = false;
            send("unsubscribe", "", "");
        }
        pendingFocus = null;
    }

    /** A newer view from the server; asks the host to rebuild while shown. */
    public void update(AdminView view) {
        this.view = view == null ? new AdminView() : view;
        sent.clear();
        if (!shown) {
            return;
        }
        if (rebuildHook != null) {
            rebuildHook.run();
        } else if (root != null && root.canvas() != null) {
            fill(root);
        }
    }

    /** Builds the panel at a fixed size in the given colors (the host's canvas theme ideally). */
    public CanvasNode build(float width, float height) {
        return build(width, height, hostTheme != null ? hostTheme : UiTheme.current().theme());
    }

    public CanvasNode build(float width, float height, Theme theme) {
        builtW = width;
        builtH = height;
        builtTheme = theme;
        Flex node = new Flex(Flex.Axis.COLUMN) {
            @Override
            protected void draw(CanvasRenderContext ctx) {
                restoreFocus(this);
                super.draw(ctx);
            }
        };
        node.gap(GAP);
        node.sizing(Sizing.fixed(width), Sizing.fixed(height));
        fill(node);
        root = node;
        return node;
    }

    /** Disconnect: forget the server's data (the next server sends its own). */
    public static void resetSessionState() {
        INSTANCE.view = new AdminView();
        INSTANCE.shown = false;
        INSTANCE.sent.clear();
        INSTANCE.committed.clear();
        INSTANCE.controls.clear();
        INSTANCE.pendingFocus = null;
        INSTANCE.root = null;
        INSTANCE.scroll = null;
    }

    // ── Network ─────────────────────────────────────────────────────────────

    private static void send(String action, String key, String value) {
        if (Minecraft.getInstance().getConnection() != null && ClientPlayNetworking.canSend(AdminActionPayload.TYPE)) {
            ClientPlayNetworking.send(new AdminActionPayload(action, key, value));
        }
    }

    // ── Build ───────────────────────────────────────────────────────────────

    /** (Re)fills {@code node} from the current view, keeping the tab, scroll and a field being typed in. */
    private void fill(Flex node) {
        Theme t = builtTheme != null ? builtTheme : UiTheme.current().theme();
        float w = builtW, h = builtH;

        // What the old build was showing.
        if (scroll != null) {
            scrollByTab.put(tab, scroll.scrollY());
        }
        String focusKey = null;
        String draft = null;
        for (Map.Entry<String, Widget> e : controls.entrySet()) {
            if (e.getValue().isFocused() && e.getValue() instanceof TextField field) {
                focusKey = e.getKey();
                draft = committed.contains(focusKey) ? null : field.text();
            }
        }
        committed.clear();
        gen++;
        controls.clear();
        pendingFocus = null;
        node.clear();

        Flex header = header(t, w);
        node.item(header);
        TabBar<Tab> tabs = new TabBar<>(List.of(Tab.values()), this::tabLabel, tab, this::selectTab)
            .height(TAB_H).stretch(true);
        tabs.sizing(Sizing.fixed(w), Sizing.fixed(TAB_H));
        node.item(tabs);

        boolean footer = tab == Tab.SETTINGS;
        float scrollH = Math.max(40, h - headerH - TAB_H - (footer ? FOOTER_H + GAP : 0) - 2 * GAP);
        float innerW = w - BAR_W - 1;
        Flex content = switch (tab) {
            case SETTINGS -> settingsPage(t, innerW, focusKey, draft);
            case AUDIT -> auditPage(t, innerW);
            case HISTORY -> historyPage(t, innerW);
        };
        ScrollPanel panel = new ScrollPanel(w, scrollH, content);
        panel.barWidth(BAR_W);
        panel.wheelStep(18);
        panel.sizing(Sizing.fixed(w), Sizing.fixed(scrollH));
        panel.scrollTo(scrollByTab.getOrDefault(tab, 0f));
        scroll = panel;
        node.item(panel);
        if (footer) {
            node.item(footer(t, w));
        }
    }

    private Component tabLabel(Tab tab) {
        return switch (tab) {
            case SETTINGS -> Component.translatable(L + "tab.settings");
            case AUDIT -> Component.translatable(L + "tab.audit", view.audit.size());
            case HISTORY -> Component.translatable(L + "tab.history", view.history.size());
        };
    }

    private void selectTab(Tab next) {
        if (next == tab) {
            return;
        }
        // Send what is typed in a field before its page goes away.
        for (Map.Entry<String, Widget> e : controls.entrySet()) {
            if (e.getValue().isFocused() && e.getValue() instanceof TextField field && !(field instanceof NumberField)) {
                commitText(gen, e.getKey(), field);
            }
        }
        if (scroll != null) {
            scrollByTab.put(tab, scroll.scrollY());
        }
        scroll = null;
        tab = next;
        if (root != null) {
            fill(root);
        }
    }

    private void restoreFocus(Flex node) {
        Widget focus = pendingFocus;
        VectorCanvas canvas = node.canvas();
        if (focus == null || canvas == null) {
            return;
        }
        pendingFocus = null;
        canvas.focus(focus);
        focus.onKeyPressed(269, 0, 0); // End: caret after the draft
    }

    // ── Header ──────────────────────────────────────────────────────────────

    private Flex header(Theme t, float w) {
        Font font = Minecraft.getInstance().font;
        float innerW = w - 12;
        List<Button> buttons = lifecycleButtons(t);
        List<List<Button>> rows = wrap(buttons, innerW);
        float height = 8 + 11 + rows.size() * (GAP + CTRL_H);
        headerH = height;

        Flex header = Flex.column().gap(GAP).padding(Insets.of(4, 6, 4, 6));
        header.sizing(Sizing.fixed(w), Sizing.fixed(height));
        header.backgroundFill(t.surfaceAlt(), t.hairline(), 1);

        Flex line = Flex.row().gap(6).alignItems(Align.CENTER);
        line.sizing(Sizing.fixed(innerW), Sizing.fixed(11));
        Component players = view.active ? Component.translatable(L + "entrants", view.entrants.size()) : Component.empty();
        float playersW = font.width(players);
        if (view.active) {
            Component state = stateName(view.state);
            float badgeW = font.width(state) + 8;
            float nameW = Math.max(30, innerW - badgeW - playersW - 18);
            line.item(TextNode.of(Component.literal(view.name.isEmpty() ? view.id : view.name)).color(t.ink()).shadow(false)
                .maxWidth((int) nameW).ellipsis(true));
            line.item(badge(state, stateColor(t, view.state)));
            line.spacer();
            TextNode count = TextNode.of(players).color(t.inkMid()).shadow(false);
            count.tooltip(this::entrantLines);
            line.item(count);
        } else {
            line.item(TextNode.of(Component.translatable(L + "none")).color(t.inkMid()).shadow(false)
                .maxWidth((int) innerW).ellipsis(true));
        }
        header.item(line);

        for (List<Button> row : rows) {
            Flex r = Flex.row().gap(4).alignItems(Align.CENTER);
            r.sizing(Sizing.fixed(innerW), Sizing.fixed(CTRL_H));
            for (Button b : row) {
                r.item(b);
            }
            header.item(r);
        }
        return header;
    }

    private List<Component> entrantLines() {
        List<Component> lines = new ArrayList<>();
        if (view.entrants.isEmpty()) {
            lines.add(Component.translatable(L + "entrants.none"));
            return lines;
        }
        int max = 30;
        for (int i = 0; i < view.entrants.size() && i < max; i++) {
            lines.add(Component.literal(view.entrants.get(i)));
        }
        if (view.entrants.size() > max) {
            lines.add(Component.translatable(L + "entrants.more", view.entrants.size() - max));
        }
        return lines;
    }

    private List<Button> lifecycleButtons(Theme t) {
        List<Button> out = new ArrayList<>();
        String state = view.state == null ? "" : view.state;
        if (!view.active) {
            out.add(button(t, Component.translatable(L + "create"), Kind.PRIMARY, this::askName));
        } else {
            switch (state) {
                case "DRAFT" -> out.add(button(t, Component.translatable(L + "open"), Kind.PRIMARY, () -> send("open", "", "")));
                case "REGISTRATION" -> out.add(button(t, Component.translatable(L + "close"), Kind.PRIMARY, () -> send("close", "", "")));
                case "RUNNING" -> {
                    if ("auto".equalsIgnoreCase(value("launchMode"))) {
                        out.add(button(t, Component.translatable(L + "pause"), Kind.NORMAL, () -> send("pause", "", "")));
                    }
                }
                case "PAUSED" -> out.add(button(t, Component.translatable(L + "resume"), Kind.PRIMARY, () -> send("resume", "", "")));
                default -> {
                }
            }
            out.add(button(t, Component.translatable(L + "cancel"), Kind.DANGER, this::confirmCancel));
        }
        out.add(button(t, Component.translatable(L + "bracket"), Kind.NORMAL, () -> send("bracket", "", "")));
        return out;
    }

    private static List<List<Button>> wrap(List<Button> buttons, float maxW) {
        List<List<Button>> rows = new ArrayList<>();
        List<Button> row = new ArrayList<>();
        float used = 0;
        for (Button b : buttons) {
            float bw = b.width();
            if (!row.isEmpty() && used + 4 + bw > maxW) {
                rows.add(row);
                row = new ArrayList<>();
                used = 0;
            }
            used += (row.isEmpty() ? 0 : 4) + bw;
            row.add(b);
        }
        if (!row.isEmpty()) {
            rows.add(row);
        }
        return rows;
    }

    // ── Settings page ───────────────────────────────────────────────────────

    private Flex settingsPage(Theme t, float innerW, @Nullable String focusKey, @Nullable String draft) {
        Flex page = Flex.column().gap(2).padding(Insets.of(2, 2, 4, 2));
        page.sizing(Sizing.fixed(innerW), Sizing.content());
        float rowW = innerW - 4;

        if (!view.active) {
            page.item(wrapped(Component.translatable(L + "defaults_preview"), t.inkMid(), rowW, 1f));
        }
        if (!view.problems.isEmpty()) {
            Flex box = Flex.column().gap(1).padding(Insets.of(4, 5, 4, 5));
            box.sizing(Sizing.fixed(rowW), Sizing.content());
            box.backgroundFill(Colors.withAlpha(t.danger(), 0x38), t.danger(), 1);
            box.item(TextNode.of(Component.translatable(L + "problems")).color(t.danger()).shadow(false));
            for (String code : view.problems) {
                box.item(wrapped(Component.literal("• ").append(Component.translatable("duels_ld.tournament.invalid." + code)),
                    t.ink(), rowW - 10, 1f));
            }
            page.item(box);
        }

        Map<String, AdminView.Field> byKey = new LinkedHashMap<>();
        for (AdminView.Field f : view.fields) {
            byKey.put(f.key, f);
        }
        Set<String> placed = new LinkedHashSet<>();
        for (String[] group : GROUPS) {
            List<AdminView.Field> fields = new ArrayList<>();
            for (int i = 1; i < group.length; i++) {
                AdminView.Field f = byKey.get(group[i]);
                if (f != null) {
                    fields.add(f);
                    placed.add(f.key);
                }
            }
            section(page, t, rowW, group[0], fields, focusKey, draft);
        }
        List<AdminView.Field> other = new ArrayList<>();
        for (AdminView.Field f : view.fields) {
            if (!placed.contains(f.key)) {
                other.add(f);
            }
        }
        section(page, t, rowW, "other", other, focusKey, draft);
        return page;
    }

    private void section(Flex page, Theme t, float rowW, String id, List<AdminView.Field> fields,
                         @Nullable String focusKey, @Nullable String draft) {
        if (fields.isEmpty()) {
            return;
        }
        Flex head = Flex.column().padding(Insets.of(5, 0, 1, 2));
        head.sizing(Sizing.fixed(rowW), Sizing.content());
        head.item(TextNode.of(Component.translatable(L + "section." + id)).color(t.accent()).shadow(false));
        page.item(head);
        for (AdminView.Field f : fields) {
            page.item(fieldRow(t, rowW, f, f.key.equals(focusKey) ? draft : null, f.key.equals(focusKey)));
        }
    }

    private Flex fieldRow(Theme t, float rowW, AdminView.Field f, @Nullable String draft, boolean refocus) {
        boolean wide = rowW >= 330;
        float padL = 6, padR = 4;
        float controlW = wide ? Math.max(110, Math.min(180, Math.round(rowW * 0.36f))) : rowW - padL - padR;
        float textW = wide ? rowW - controlW - padL - padR - 6 : rowW - padL - padR;
        boolean editable = f.editable && view.active;

        Flex text = Flex.column().gap(1);
        text.sizing(Sizing.fixed(textW), Sizing.content());
        text.item(TextNode.of(Component.translatableWithFallback(L + "field." + f.key, f.key))
            .color(editable ? t.ink() : t.inkDim()).shadow(false).maxWidth((int) textW).ellipsis(true));
        Component hint = Component.translatableWithFallback(L + "field." + f.key + ".hint", "");
        if (!hint.getString().isEmpty()) {
            text.item(wrapped(hint, t.inkDim(), textW, HINT_SCALE));
        }

        Widget control = control(f, controlW, editable, draft);
        controls.put(f.key, control);
        if (refocus && editable && control instanceof TextField) {
            pendingFocus = control;
        }

        Flex row = wide ? Flex.row().gap(6).alignItems(Align.CENTER) : Flex.column().gap(2);
        row.padding(Insets.of(3, padR, 3, padL));
        row.sizing(Sizing.fixed(rowW), Sizing.content());
        row.backgroundFill(t.surfaceAlt());
        row.item(text);
        row.item(control);
        if (!editable) {
            Component reason = !view.active ? Component.translatable(L + "defaults_preview.short")
                : f.lockedReason.isEmpty() ? Component.translatable(L + "locked") : Component.translatable(f.lockedReason);
            row.tooltip(reason);
            control.tooltip(reason);
        }
        return row;
    }

    /** The editor for one field, by type. */
    private Widget control(AdminView.Field f, float w, boolean editable, @Nullable String draft) {
        String key = f.key;
        String value = f.value == null ? "" : f.value;
        int myGen = gen;
        Widget widget;
        switch (f.type) {
            case "bool" -> {
                boolean on = Boolean.parseBoolean(value);
                Toggle toggle = new Toggle(w, Component.translatable(L + (on ? "on" : "off")), on,
                    v -> commit(key, String.valueOf(v)));
                toggle.sizing(Sizing.fixed(w), Sizing.fixed(12));
                widget = toggle;
            }
            case "enum" -> {
                List<String> choices = f.choices.isEmpty() ? List.of(value.toLowerCase(Locale.ROOT)) : f.choices;
                String selected = value.toLowerCase(Locale.ROOT);
                if (!choices.contains(selected)) {
                    choices = new ArrayList<>(choices);
                    choices.add(0, selected);
                }
                Dropdown<String> dropdown = new Dropdown<>(w, choices, selected, c -> choiceLabel(key, c),
                    c -> commit(key, c));
                dropdown.size(w, CTRL_H);
                dropdown.sizing(Sizing.fixed(w), Sizing.fixed(CTRL_H));
                widget = dropdown;
            }
            case "int" -> {
                long current = parseLong(value);
                if (key.equals("bestOf") && (current == 1 || current == 3 || current == 5)) {
                    TabBar<Integer> seg = new TabBar<>(List.of(1, 3, 5), n -> Component.translatable(L + "best_of", n),
                        (int) current, n -> commit(key, String.valueOf(n))).height(CTRL_H).stretch(true);
                    seg.sizing(Sizing.fixed(w), Sizing.fixed(CTRL_H));
                    widget = seg;
                } else {
                    NumberField number = new NumberField(w, current, null);
                    number.range(Math.min(0, current), 1_000_000).step(1).wheelNeedsFocus(true);
                    number.onCommit(v -> {
                        if (myGen == gen) {
                            commit(key, String.valueOf(v));
                        }
                    });
                    if (draft != null) {
                        number.text(draft);
                    }
                    number.size(w, CTRL_H);
                    number.sizing(Sizing.fixed(w), Sizing.fixed(CTRL_H));
                    widget = number;
                }
            }
            default -> {
                // double, list, string: plain text, sent on Enter or leaving the field.
                TextField field = new TextField(w, draft != null ? draft : value, s -> {
                });
                field.maxLength(1000);
                if (f.type.equals("double")) {
                    field.filter(s -> s.matches("-?[0-9]*\\.?[0-9]*"));
                } else if (f.type.equals("list")) {
                    field.hint(Component.translatable(L + "list_hint").getString());
                }
                Runnable send = () -> commitText(myGen, key, field);
                field.onSubmit(send);
                field.onFocusLost(send);
                field.size(w, CTRL_H);
                field.sizing(Sizing.fixed(w), Sizing.fixed(CTRL_H));
                widget = field;
            }
        }
        widget.enabled(editable);
        return widget;
    }

    private void commitText(int fromGen, String key, TextField field) {
        if (fromGen != gen) {
            return; // a field of an older build, going away
        }
        AdminView.Field f = field(key);
        if (f == null) {
            return;
        }
        String text = field.text().trim();
        if (f.type.equals("double")) {
            try {
                Double.parseDouble(text);
            } catch (NumberFormatException e) {
                field.text(f.value); // not a number: back to the real value
                return;
            }
        } else if (f.type.equals("list")) {
            text = normalizeList(text);
        }
        commit(key, text);
    }

    /** Sends one setting unless it is what the server already has (or what was just sent). */
    private void commit(String key, String value) {
        AdminView.Field f = field(key);
        if (f == null || !f.editable) {
            return;
        }
        String current = f.type.equals("list") ? normalizeList(f.value) : f.value;
        if (f.type.equals("double")) {
            try {
                if (Double.parseDouble(value) == Double.parseDouble(current)) {
                    return;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        if (value.equalsIgnoreCase(current) || value.equals(sent.get(key))) {
            return;
        }
        sent.put(key, value);
        committed.add(key);
        send("set", key, value);
    }

    private static String normalizeList(String text) {
        List<String> parts = new ArrayList<>();
        for (String part : (text == null ? "" : text).split(",")) {
            if (!part.isBlank() && !part.trim().equals("-")) {
                parts.add(part.trim());
            }
        }
        return String.join(",", parts);
    }

    private static Component choiceLabel(String key, String choice) {
        return Component.translatableWithFallback(L + "choice." + key + "." + choice, choice);
    }

    @Nullable
    private AdminView.Field field(String key) {
        for (AdminView.Field f : view.fields) {
            if (f.key.equals(key)) {
                return f;
            }
        }
        return null;
    }

    private String value(String key) {
        AdminView.Field f = field(key);
        return f == null || f.value == null ? "" : f.value;
    }

    private static long parseLong(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private Flex footer(Theme t, float w) {
        Flex footer = Flex.row().gap(6).alignItems(Align.CENTER).padding(Insets.of(1, 2, 1, 2));
        footer.sizing(Sizing.fixed(w), Sizing.fixed(FOOTER_H));
        if (view.kitCount >= 0) {
            footer.item(TextNode.of(Component.translatable(L + "kits", view.kitCount)).color(t.inkMid()).shadow(false));
        }
        footer.spacer();
        Button save = button(t, Component.translatable(L + "save_defaults"), Kind.NORMAL, () -> send("save_defaults", "", ""));
        if (!view.active) {
            save.enabled(false);
            save.tooltip(Component.translatable(L + "save_defaults.none"));
        } else {
            save.tooltip(Component.translatable(L + "save_defaults.hint"));
        }
        footer.item(save);
        return footer;
    }

    // ── Audit and history ───────────────────────────────────────────────────

    private Flex auditPage(Theme t, float innerW) {
        Flex page = Flex.column().gap(2).padding(Insets.of(2, 2, 4, 2));
        page.sizing(Sizing.fixed(innerW), Sizing.content());
        float rowW = innerW - 4;
        if (view.audit.isEmpty()) {
            page.item(wrapped(Component.translatable(L + (view.active ? "audit.empty" : "audit.none")), t.inkDim(), rowW, 1f));
            return page;
        }
        for (AdminView.Audit a : view.audit) {
            Flex entry = Flex.column().gap(1).padding(Insets.of(3, 4, 3, 6));
            entry.sizing(Sizing.fixed(rowW), Sizing.content());
            entry.backgroundFill(t.surfaceAlt());
            MutableComponent top = Component.literal(time(a.at));
            if (!a.admin.isEmpty()) {
                top.append("  ·  ").append(a.admin);
            }
            if (!a.series.isEmpty() && !a.series.equals("-")) {
                top.append("  ·  ").append(Component.translatable(L + "audit.series", a.series));
            }
            entry.item(TextNode.of(top).color(t.inkMid()).shadow(false).scale(HINT_SCALE)
                .maxWidth((int) ((rowW - 10) / HINT_SCALE)).ellipsis(true));
            entry.item(wrapped(Component.literal(a.action), t.ink(), rowW - 10, 1f));
            if (!a.reason.isEmpty()) {
                entry.item(wrapped(Component.translatable(L + "audit.reason", a.reason), t.inkDim(), rowW - 10, HINT_SCALE));
            }
            page.item(entry);
        }
        return page;
    }

    private Flex historyPage(Theme t, float innerW) {
        Flex page = Flex.column().gap(2).padding(Insets.of(2, 2, 4, 2));
        page.sizing(Sizing.fixed(innerW), Sizing.content());
        float rowW = innerW - 4;
        if (view.history.isEmpty()) {
            page.item(wrapped(Component.translatable(L + "history.empty"), t.inkDim(), rowW, 1f));
            return page;
        }
        Font font = Minecraft.getInstance().font;
        for (AdminView.Past p : view.history) {
            Flex entry = Flex.column().gap(2).padding(Insets.of(3, 4, 3, 6));
            entry.sizing(Sizing.fixed(rowW), Sizing.content());
            entry.backgroundFill(t.surfaceAlt());
            Component state = stateName(p.state);
            Flex top = Flex.row().gap(6).alignItems(Align.CENTER);
            top.sizing(Sizing.fixed(rowW - 10), Sizing.fixed(11));
            top.item(TextNode.of(Component.literal(p.name.isEmpty() ? p.id : p.name)).color(t.ink()).shadow(false)
                .maxWidth((int) Math.max(30, rowW - 26 - font.width(state))).ellipsis(true));
            top.item(badge(state, stateColor(t, p.state)));
            entry.item(top);
            Component champion = p.champion.isEmpty() ? Component.translatable(L + "history.no_champion")
                : Component.translatable(L + "history.champion", p.champion);
            MutableComponent line = Component.empty().append(champion)
                .append("  ·  ").append(Component.translatable(L + "entrants", p.entrants))
                .append("  ·  ").append(time(p.finishedAt));
            entry.item(wrapped(line, t.inkMid(), rowW - 10, HINT_SCALE));
            page.item(entry);
        }
        return page;
    }

    private static String time(long millis) {
        return millis <= 0 ? "—" : TIME.format(Instant.ofEpochMilli(millis));
    }

    // ── Modals ──────────────────────────────────────────────────────────────

    @Nullable
    private VectorCanvas canvas() {
        return root == null ? null : root.canvas();
    }

    private Theme theme() {
        return builtTheme != null ? builtTheme : UiTheme.current().theme();
    }

    private Flex dialog(Theme t, float inner) {
        Flex box = Flex.column().gap(6).padding(Insets.of(8));
        box.sizing(Sizing.fixed(inner + 16), Sizing.content());
        box.backgroundFill(opaque(t.surface()), t.hairline(), 1);
        return box;
    }

    /** Create: asks for a name (optional: the server falls back to the id). */
    private void askName() {
        VectorCanvas canvas = canvas();
        if (canvas == null) {
            return;
        }
        Theme t = theme();
        float inner = 220;
        Flex box = dialog(t, inner);
        box.item(TextNode.of(Component.translatable(L + "create.title")).color(t.ink()).shadow(false));
        box.item(wrapped(Component.translatable(L + "create.hint"), t.inkMid(), inner, 1f));
        TextField name = new TextField(inner, "", s -> {
        });
        name.hint(Component.translatable(L + "create.placeholder").getString());
        name.maxLength(64);
        name.size(inner, CTRL_H);
        box.item(name);
        Modal[] modal = new Modal[1];
        Runnable submit = () -> {
            modal[0].close();
            send("create", "", name.text().trim());
        };
        name.onSubmit(submit);
        Flex buttons = Flex.row().gap(6).justify(Justify.END);
        buttons.sizing(Sizing.fill(), Sizing.content());
        buttons.item(button(t, Component.translatable("duels_ld.tournament.screen.cancel"), Kind.NORMAL, () -> modal[0].close()));
        buttons.item(button(t, Component.translatable(L + "create.confirm"), Kind.PRIMARY, submit));
        box.item(buttons);
        modal[0] = Modal.open(canvas, box);
        canvas.focus(name);
    }

    private void confirmCancel() {
        VectorCanvas canvas = canvas();
        if (canvas == null) {
            return;
        }
        Theme t = theme();
        float inner = 240;
        Flex box = dialog(t, inner);
        box.item(TextNode.of(Component.translatable("duels_ld.tournament.screen.confirm.title")).color(t.danger()).shadow(false));
        box.item(wrapped(Component.translatable(L + "cancel.confirm", view.name.isEmpty() ? view.id : view.name),
            t.ink(), inner, 1f));
        Modal[] modal = new Modal[1];
        Flex buttons = Flex.row().gap(6).justify(Justify.END);
        buttons.sizing(Sizing.fill(), Sizing.content());
        Button keep = button(t, Component.translatable(L + "cancel.keep"), Kind.NORMAL, () -> modal[0].close());
        buttons.item(keep);
        buttons.item(button(t, Component.translatable(L + "cancel.yes"), Kind.DANGER, () -> {
            modal[0].close();
            send("cancel", "", "");
        }));
        box.item(buttons);
        modal[0] = Modal.open(canvas, box);
        canvas.focus(keep);
    }

    // ── Small node factories ────────────────────────────────────────────────

    private enum Kind { NORMAL, PRIMARY, DANGER }

    private static Button button(Theme t, Component label, Kind kind, Runnable action) {
        Font font = Minecraft.getInstance().font;
        WidgetStyle w = t.widgets();
        boolean textured = w.button() instanceof WidgetStyle.Skin.NineSlice;
        Component shown = label;
        if (kind == Kind.DANGER && textured) {
            shown = label.copy().withColor(t.danger() & 0xFFFFFF); // sprite skins keep their look: red text instead
        }
        Button b = new Button(font.width(label) + 12, CTRL_H, shown, action);
        if (!textured && kind != Kind.NORMAL) {
            int base = kind == Kind.DANGER ? t.danger() : t.accent();
            b.style(tinted(w, darken(base), base, base));
        }
        return b;
    }

    private static WidgetStyle tinted(WidgetStyle w, int fill, int hover, int border) {
        return new WidgetStyle(
            new WidgetStyle.Skin.Flat(fill, border, 1, 2),
            new WidgetStyle.Skin.Flat(hover, border, 1, 2),
            new WidgetStyle.Skin.Flat(hover, border, 1, 2),
            w.buttonDisabled(), w.field(), w.fieldFocused(), w.popup(),
            0xFFFFFFFF, 0xFFFFFFFF, w.textDisabled(), w.hint(), w.accent(), w.selection(),
            w.buttonHeight(), w.fieldHeight(), w.padding(), true);
    }

    private static Flex badge(Component text, int color) {
        Flex badge = Flex.row().padding(Insets.of(1, 4, 1, 4)).alignItems(Align.CENTER);
        badge.sizing(Sizing.content(), Sizing.content());
        badge.backgroundBox(BoxStyle.fill(Colors.withAlpha(color, 0x40)).withRadius(3).withBorder(color, 1));
        badge.item(TextNode.of(text).color(color).shadow(false));
        return badge;
    }

    private static Component stateName(@Nullable String state) {
        String s = state == null ? "" : state.toLowerCase(Locale.ROOT);
        return Component.translatableWithFallback("duels_ld.tournament.state." + s, s);
    }

    private static int stateColor(Theme t, @Nullable String state) {
        return switch (Objects.requireNonNullElse(state, "")) {
            case "DRAFT" -> t.inkMid();
            case "REGISTRATION" -> t.accent();
            case "RUNNING" -> t.success();
            case "PAUSED" -> t.warning();
            case "CANCELLED" -> t.danger();
            default -> t.inkDim();
        };
    }

    /** Wrapped text at {@code width} canvas units (after scale). */
    private static TextNode wrapped(Component text, int color, float width, float scale) {
        return TextNode.of(text).color(color).shadow(false).scale(scale).maxWidth((int) (width / scale));
    }

    private static int opaque(int argb) {
        return 0xFF000000 | (argb & 0xFFFFFF);
    }

    private static int darken(int argb) {
        int r = (argb >> 16) & 0xFF, g = (argb >> 8) & 0xFF, b = argb & 0xFF;
        return 0xFF000000 | (Math.round(r * 0.65f) << 16) | (Math.round(g * 0.65f) << 8) | Math.round(b * 0.65f);
    }
}
