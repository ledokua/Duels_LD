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
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;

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
        {"format", "maxParticipants", "minPlayers", "registrationMinutes", "bestOf", "thirdPlace"},
        {"launch", "launchMode", "breakSeconds", "activeArenas", "arenas"},
        {"progression", "progression", "includeSkillTree", "keepBuffs", "ownGear", "level", "hpMode", "damageMultiplier"},
        {"bans", "bans", "bansPerPlayer", "bansCarryOver", "banSeconds", "pickSeconds"},
        {"timers", "readySeconds", "countdownSeconds", "roundSeconds", "overtimeSeconds", "overtimeHealing", "maxReplays"},
        {"disconnects", "disconnect", "reconnectSeconds"},
        {"rewards", "rewardCoins1", "rewardCoins2", "rewardCoins3", "rewardCoins4",
            "rewardCommand", "rewardCommand2", "rewardCommand3", "rewardCommand4"},
    };

    // Compact sizes, tuned for Eden's 424 × 288 content area.
    private static final float GAP = 3;
    private static final float CTRL_H = 16;
    private static final float TAB_H = 14;
    private static final float FOOTER_H = 18;
    private static final float BAR_W = 6;
    private static final float HINT_SCALE = 0.75f;

    public enum Tab { SETTINGS, PLAYERS, AUDIT, HISTORY, SCHEDULE }

    private AdminView view = new AdminView();
    private boolean shown;
    @Nullable private Runnable rebuildHook;
    @Nullable private Theme hostTheme;

    private Tab tab = Tab.SETTINGS;
    /** Scroll position per page: the tab's name, or "SCHEDULE:<id>" for an entry's editor. */
    private final Map<String, Float> scrollByPage = new HashMap<>();
    /** The schedule entry open in the Schedule tab's editor; null = the list. */
    @Nullable private String editing;

    // The last build, read by the next one (scroll, focused field).
    @Nullable private Flex root;
    @Nullable private ScrollPanel scroll;
    private float builtW, builtH;
    @Nullable private Theme builtTheme;
    private final Map<String, Widget> controls = new HashMap<>();
    /** Text fields' send actions, by the same keys as {@link #controls} (run before their page goes away). */
    private final Map<String, Runnable> textCommits = new HashMap<>();
    /** Bumped per build: commits from fields of an older build (their focus loss as they go away) are dropped. */
    private int gen;
    @Nullable private Widget pendingFocus;
    private float headerH;
    /** The tournament the last build showed. */
    @Nullable private String builtId;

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
        INSTANCE.textCommits.clear();
        INSTANCE.editing = null;
        INSTANCE.decoded.clear();
        INSTANCE.pendingFocus = null;
        INSTANCE.root = null;
        INSTANCE.scroll = null;
    }

    // ── Network ─────────────────────────────────────────────────────────────

    /** Sends an action for the tournament the panel shows (the server checks it is still open). */
    private static void send(String action, String key, String value) {
        if (Minecraft.getInstance().getConnection() != null && ClientPlayNetworking.canSend(AdminActionPayload.TYPE)) {
            String id = INSTANCE.view.id == null ? "" : INSTANCE.view.id;
            ClientPlayNetworking.send(new AdminActionPayload(action, key, value, id));
        }
    }

    /** Sends an action for a given tournament (the kick dialog keeps the one it was opened for). */
    private static void sendFor(String tournament, String action, String key, String value) {
        if (Minecraft.getInstance().getConnection() != null && ClientPlayNetworking.canSend(AdminActionPayload.TYPE)) {
            ClientPlayNetworking.send(new AdminActionPayload(action, key, value, tournament == null ? "" : tournament));
        }
    }

    // ── Build ───────────────────────────────────────────────────────────────

    /** (Re)fills {@code node} from the current view, keeping the tab, scroll and a field being typed in. */
    private void fill(Flex node) {
        Theme t = builtTheme != null ? builtTheme : UiTheme.current().theme();
        float w = builtW, h = builtH;

        // What the old build was showing.
        if (scroll != null) {
            scrollByPage.put(pageKey(), scroll.scrollY());
        }
        if (editing != null && entry(editing) == null) {
            editing = null; // deleted (here or by someone else): back to the list
        }
        String focusKey = null;
        String draft = null;
        for (Map.Entry<String, Widget> e : controls.entrySet()) {
            if (e.getValue().isFocused() && e.getValue() instanceof TextField field) {
                focusKey = e.getKey();
                draft = committed.contains(focusKey) ? null : field.text();
            }
        }
        if (!Objects.equals(view.id, builtId)) {
            focusKey = null; // another tournament: a half-typed value belongs to the old one
            draft = null;
            builtId = view.id;
        }
        committed.clear();
        gen++;
        controls.clear();
        textCommits.clear();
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
            case PLAYERS -> playersPage(t, innerW);
            case AUDIT -> auditPage(t, innerW);
            case HISTORY -> historyPage(t, innerW);
            case SCHEDULE -> editing != null ? scheduleEditPage(t, innerW, entry(editing), focusKey, draft)
                : scheduleListPage(t, innerW, focusKey, draft);
        };
        ScrollPanel panel = new ScrollPanel(w, scrollH, content);
        panel.barWidth(BAR_W);
        panel.wheelStep(18);
        panel.sizing(Sizing.fixed(w), Sizing.fixed(scrollH));
        panel.scrollTo(scrollByPage.getOrDefault(pageKey(), 0f));
        scroll = panel;
        node.item(panel);
        if (footer) {
            node.item(footer(t, w));
        }
    }

    private Component tabLabel(Tab tab) {
        return switch (tab) {
            case SETTINGS -> Component.translatable(L + "tab.settings");
            case PLAYERS -> Component.translatable(L + "tab.players", view.entrants.size());
            case AUDIT -> Component.translatable(L + "tab.audit", view.audit.size());
            case HISTORY -> Component.translatable(L + "tab.history", view.history.size());
            case SCHEDULE -> Component.translatable(L + "schedule.tab", view.schedule.size());
        };
    }

    private String pageKey() {
        return tab == Tab.SCHEDULE && editing != null ? "SCHEDULE:" + editing : tab.name();
    }

    /** Sends what is typed in a focused text field before its page goes away. */
    private void commitFocusedText() {
        for (Map.Entry<String, Widget> e : controls.entrySet()) {
            if (e.getValue().isFocused() && e.getValue() instanceof TextField && !(e.getValue() instanceof NumberField)) {
                Runnable commit = textCommits.get(e.getKey());
                if (commit != null) {
                    commit.run();
                }
            }
        }
    }

    private void selectTab(Tab next) {
        if (next == tab) {
            return;
        }
        commitFocusedText();
        if (scroll != null) {
            scrollByPage.put(pageKey(), scroll.scrollY());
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
        // With a tournament selected, the first line is the picker (a control): taller than plain text.
        float lineH = view.active ? CTRL_H : 11;
        float height = 8 + lineH + rows.size() * (GAP + CTRL_H);
        headerH = height;

        Flex header = Flex.column().gap(GAP).padding(Insets.of(4, 6, 4, 6));
        header.sizing(Sizing.fixed(w), Sizing.fixed(height));
        header.backgroundFill(t.surfaceAlt(), t.hairline(), 1);

        Flex line = Flex.row().gap(6).alignItems(Align.CENTER);
        line.sizing(Sizing.fixed(innerW), Sizing.fixed(lineH));
        Component players = view.active ? playersSummary() : Component.empty();
        float playersW = font.width(players);
        if (view.active) {
            Component state = stateName(view.state);
            float badgeW = font.width(state) + 8;
            Button add = button(t, Component.translatable(L + "new"), Kind.NORMAL, this::askName);
            add.tooltip(Component.translatable(L + "new.hint"));
            float nameW = Math.max(40, innerW - badgeW - playersW - add.width() - 24);
            line.item(picker(t, nameW));
            line.item(badge(state, stateColor(t, view.state)));
            line.spacer();
            TextNode count = TextNode.of(players).color(t.inkMid()).shadow(false);
            count.tooltip(Component.translatable(L + "players.hint"));
            line.item(count);
            line.item(add);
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

    /**
     * The tournament picker: every open tournament; choosing one asks the server to show it (the choice is kept per
     * staff member on the server). With only one, it is shown the same way so the panel always names its tournament.
     */
    private Widget picker(Theme t, float w) {
        Map<String, AdminView.Choice> byId = new LinkedHashMap<>();
        for (AdminView.Choice c : view.tournaments) {
            byId.put(c.id, c);
        }
        if (!byId.containsKey(view.id)) {
            AdminView.Choice self = new AdminView.Choice();
            self.id = view.id;
            self.name = view.name;
            self.state = view.state;
            self.entrants = view.entrants.size();
            byId.put(self.id, self);
        }
        Dropdown<String> d = new Dropdown<>(w, new ArrayList<>(byId.keySet()), view.id, id -> pickerLabel(byId.get(id)), id -> {
            if (!id.equals(view.id)) {
                commitFocusedText();
                send("select", "", id);
            }
        });
        d.size(w, CTRL_H);
        d.sizing(Sizing.fixed(w), Sizing.fixed(CTRL_H));
        d.tooltip(Component.translatable(L + "picker.hint", byId.size()));
        return d;
    }

    private static Component pickerLabel(@Nullable AdminView.Choice c) {
        if (c == null) {
            return Component.empty();
        }
        return Component.literal(c.name.isEmpty() ? c.id : c.name)
            .append(Component.literal("  " + c.id + " · ").withStyle(net.minecraft.ChatFormatting.DARK_GRAY))
            .append(stateName(c.state).copy().withStyle(net.minecraft.ChatFormatting.GRAY));
    }

    /** "8 players · 6 online" (players = signed up and not withdrawn). */
    private Component playersSummary() {
        return Component.translatable(L + "players.summary", view.entrants.size(), view.online);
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

    // ── Forms ───────────────────────────────────────────────────────────────

    /**
     * Where a settings form reads its fields and sends edits: the open tournament ({@code set}) or a schedule entry
     * ({@code schedule_set <id>:<key>}). {@code scope} prefixes the keys kept in {@link #sent}, {@link #committed} and
     * {@link #controls}, so two forms never mix. Labels come from {@code labelPrefix + key}, enum choices from
     * {@code choicePrefix + key + "." + choice}.
     */
    private record Form(String scope, List<AdminView.Field> fields, boolean active, String labelPrefix, String choicePrefix,
                        BiConsumer<String, String> sender, @Nullable Items items) {
        @Nullable
        AdminView.Field field(String key) {
            for (AdminView.Field f : fields) {
                if (f.key.equals(key)) {
                    return f;
                }
            }
            return null;
        }

        String value(String key) {
            AdminView.Field f = field(key);
            return f == null || f.value == null ? "" : f.value;
        }

        String id(String key) {
            return scope + key;
        }
    }

    /** The open tournament's settings (or, with none open, the defaults, read-only). */
    private Form mainForm() {
        return new Form("", view.fields, view.active, L + "field.", L + "choice.", (k, v) -> send("set", k, v),
            new Items(view.rewardItems, view.active && view.rewardItemsEditable,
                (op, place, index) -> send("reward_item_" + op, String.valueOf(place), String.valueOf(index))));
    }

    /** A schedule entry's tournament settings. */
    private static Form entryForm(AdminView.ScheduleEntry e) {
        return new Form(e.id + ":", e.fields, true, L + "field.", L + "choice.",
            (k, v) -> send("schedule_set", e.id + ":" + k, v),
            new Items(e.rewardItems, true,
                (op, place, index) -> send("schedule_reward_item_" + op, e.id + ":" + place, String.valueOf(index))));
    }

    private static final List<String> DAYS = List.of("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday");

    /** A schedule entry's own fields (name, enabled, day, time, registration hours), as form fields. */
    private static Form metaForm(AdminView.ScheduleEntry e) {
        List<AdminView.Field> meta = new ArrayList<>();
        meta.add(metaField("name", "string", e.name, List.of()));
        meta.add(metaField("enabled", "bool", String.valueOf(e.enabled), List.of()));
        meta.add(metaField("day", "enum", e.day.toLowerCase(Locale.ROOT), DAYS));
        meta.add(metaField("time", "time", e.time, List.of()));
        meta.add(metaField("registrationHours", "int", String.valueOf(e.registrationHours), List.of()));
        return new Form(e.id + ":", meta, true, L + "schedule.field.", L + "schedule.",
            (k, v) -> send("schedule_set", e.id + ":" + k, v), null);
    }

    private static AdminView.Field metaField(String key, String type, String value, List<String> choices) {
        AdminView.Field f = new AdminView.Field();
        f.key = key;
        f.type = type;
        f.value = value == null ? "" : value;
        f.choices = choices;
        f.editable = true;
        return f;
    }

    // ── Settings page ───────────────────────────────────────────────────────

    private Flex settingsPage(Theme t, float innerW, @Nullable String focusKey, @Nullable String draft) {
        Flex page = Flex.column().gap(2).padding(Insets.of(2, 2, 4, 2));
        page.sizing(Sizing.fixed(innerW), Sizing.content());
        float rowW = innerW - 4;

        if (!view.active) {
            page.item(wrapped(Component.translatable(L + "defaults_preview"), t.inkMid(), rowW, 1f));
        }
        List<Component> problems = new ArrayList<>();
        for (String code : view.problems) {
            problems.add(Component.translatable("duels_ld.tournament.invalid." + code));
        }
        problemsBox(page, t, rowW, problems);
        settingsSections(page, t, rowW, mainForm(), focusKey, draft);
        return page;
    }

    /** The red "Fix these first" box; nothing when the list is empty. */
    private void problemsBox(Flex page, Theme t, float rowW, List<Component> problems) {
        if (problems.isEmpty()) {
            return;
        }
        Flex box = Flex.column().gap(1).padding(Insets.of(4, 5, 4, 5));
        box.sizing(Sizing.fixed(rowW), Sizing.content());
        box.backgroundFill(Colors.withAlpha(t.danger(), 0x38), t.danger(), 1);
        box.item(TextNode.of(Component.translatable(L + "problems")).color(t.danger()).shadow(false));
        for (Component problem : problems) {
            box.item(wrapped(Component.literal("• ").append(problem), t.ink(), rowW - 10, 1f));
        }
        page.item(box);
    }

    /** A form's fields in the {@link #GROUPS} sections; keys the groups don't name go to "other". */
    private void settingsSections(Flex page, Theme t, float rowW, Form form, @Nullable String focusKey, @Nullable String draft) {
        Map<String, AdminView.Field> byKey = new LinkedHashMap<>();
        for (AdminView.Field f : form.fields()) {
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
            section(page, t, rowW, Component.translatable(L + "section." + group[0]), form, fields, focusKey, draft);
        }
        List<AdminView.Field> other = new ArrayList<>();
        for (AdminView.Field f : form.fields()) {
            if (!placed.contains(f.key)) {
                other.add(f);
            }
        }
        section(page, t, rowW, Component.translatable(L + "section.other"), form, other, focusKey, draft);
    }

    private void section(Flex page, Theme t, float rowW, Component title, Form form, List<AdminView.Field> fields,
                         @Nullable String focusKey, @Nullable String draft) {
        if (fields.isEmpty()) {
            return;
        }
        Flex head = Flex.column().padding(Insets.of(5, 0, 1, 2));
        head.sizing(Sizing.fixed(rowW), Sizing.content());
        head.item(TextNode.of(title).color(t.accent()).shadow(false));
        page.item(head);
        for (AdminView.Field f : fields) {
            boolean focused = form.id(f.key).equals(focusKey);
            if (form.items() != null && f.key.equals("rewardCoins1") && !view.mailAvailable) {
                page.item(wrapped(Component.translatable(L + "rewards.mail_off"), t.warning(), rowW, HINT_SCALE));
            }
            page.item(fieldRow(t, rowW, form, f, focused ? draft : null, focused));
            // Each place's coins row is followed by its reward items.
            if (form.items() != null && f.key.startsWith("rewardCoins")) {
                int place = (int) parseLong(f.key.substring("rewardCoins".length()));
                page.item(itemsRow(t, rowW, form.items(), place));
            }
        }
    }

    // ── Reward items ────────────────────────────────────────────────────────

    /** A form's reward items per place (index 0 = place 1) and how to edit them. */
    private record Items(List<List<String>> lists, boolean editable, ItemSender sender) {
        List<String> of(int place) {
            return place >= 1 && place <= lists.size() && lists.get(place - 1) != null ? lists.get(place - 1) : List.of();
        }
    }

    private interface ItemSender {
        /** {@code op}: add (the held item), remove ({@code index}) or clear. */
        void send(String op, int place, int index);
    }

    private static final float ITEM_CHIP_W = 22;
    private static final float ITEM_CHIP_H = 20;
    /** Decoded stacks by their JSON text (the client's registry access); parsed once per text. */
    private final Map<String, ItemStack> decoded = new HashMap<>();

    private ItemStack stackOf(String text) {
        return decoded.computeIfAbsent(text, s -> {
            var connection = Minecraft.getInstance().getConnection();
            ItemStack stack = connection == null ? ItemStack.EMPTY
                : net.ledok.duels_ld.tournament.RewardItems.decode(s, connection.registryAccess());
            return stack.isEmpty() ? new ItemStack(net.minecraft.world.item.Items.BARRIER) : stack;
        });
    }

    /** "Items 2/27 [+ Held item] [Clear]", then one chip per stack (icon + count; click removes it). */
    private Flex itemsRow(Theme t, float rowW, Items items, int place) {
        float padL = 6, padR = 4;
        float innerW = rowW - padL - padR;
        List<String> list = items.of(place);
        boolean editable = items.editable();

        Flex top = Flex.row().gap(4).alignItems(Align.CENTER);
        top.sizing(Sizing.fixed(innerW), Sizing.fixed(CTRL_H));
        top.item(TextNode.of(Component.translatable(L + "rewards.items", list.size(),
                net.ledok.duels_ld.tournament.TournamentSettings.MAX_REWARD_ITEMS))
            .color(editable ? t.ink() : t.inkDim()).shadow(false));
        top.spacer();
        Button add = button(t, Component.translatable(L + "rewards.add_held"), Kind.PRIMARY,
            () -> items.sender().send("add", place, -1));
        add.tooltip(Component.translatable(L + "rewards.add_held.hint"));
        add.enabled(editable && list.size() < net.ledok.duels_ld.tournament.TournamentSettings.MAX_REWARD_ITEMS);
        top.item(add);
        if (!list.isEmpty()) {
            Button clear = button(t, Component.translatable(L + "rewards.clear"), Kind.DANGER,
                () -> items.sender().send("clear", place, -1));
            clear.enabled(editable);
            top.item(clear);
        }

        Flex row = Flex.column().gap(3);
        row.padding(Insets.of(3, padR, 3, padL));
        row.sizing(Sizing.fixed(rowW), Sizing.content());
        row.backgroundFill(t.surfaceAlt());
        row.item(top);
        if (list.isEmpty()) {
            row.item(wrapped(Component.translatable(L + "rewards.no_items"), t.inkDim(), innerW, HINT_SCALE));
            return row;
        }
        int perRow = Math.max(1, (int) ((innerW + 3) / (ITEM_CHIP_W + 3)));
        Flex line = null;
        for (int i = 0; i < list.size(); i++) {
            if (i % perRow == 0) {
                line = Flex.row().gap(3).alignItems(Align.CENTER);
                line.sizing(Sizing.fixed(innerW), Sizing.fixed(ITEM_CHIP_H));
                row.item(line);
            }
            line.item(itemChip(t, stackOf(list.get(i)), editable, place, i, items.sender()));
        }
        return row;
    }

    /** A button with the item drawn on top (not pickable, so hover and clicks reach the button). */
    private CanvasNode itemChip(Theme t, ItemStack stack, boolean editable, int place, int index, ItemSender sender) {
        Button chip = new Button(ITEM_CHIP_W, ITEM_CHIP_H, Component.empty(), () -> sender.send("remove", place, index));
        chip.style(chipStyle(t, t.surface(), t.hairline(), editable ? t.danger() : t.hairline(), t.ink()));
        chip.enabled(editable);
        chip.tooltip(() -> {
            List<Component> lines = new ArrayList<>();
            Minecraft mc = Minecraft.getInstance();
            if (mc.level != null) {
                lines.addAll(stack.getTooltipLines(net.minecraft.world.item.Item.TooltipContext.of(mc.level), mc.player,
                    net.minecraft.world.item.TooltipFlag.Default.NORMAL));
            } else {
                lines.add(stack.getHoverName());
            }
            if (stack.getCount() > 1) {
                lines.add(Component.literal("× " + stack.getCount()).withStyle(net.minecraft.ChatFormatting.GRAY));
            }
            if (editable) {
                lines.add(Component.translatable(L + "rewards.remove").withStyle(net.minecraft.ChatFormatting.RED));
            }
            return lines;
        });
        net.ledok.vectorlib.client.canvas.CanvasGroup group = new net.ledok.vectorlib.client.canvas.CanvasGroup();
        group.add(chip);
        net.ledok.vectorlib.client.canvas.ItemStackNode icon =
            net.ledok.vectorlib.client.canvas.ItemStackNode.of(stack, 3, 2, 16).stackTooltip(false);
        icon.pickable(false);
        group.add(icon);
        return group;
    }

    @Nullable
    private Component lockReason(Form form, AdminView.Field f) {
        if (f.editable && form.active()) {
            return null;
        }
        return !form.active() ? Component.translatable(L + "defaults_preview.short")
            : f.lockedReason.isEmpty() ? Component.translatable(L + "locked") : Component.translatable(f.lockedReason);
    }

    /** The label and hint column of a row. */
    private Flex labelColumn(Theme t, Form form, AdminView.Field f, float textW, boolean editable) {
        Flex text = Flex.column().gap(1);
        text.sizing(Sizing.fixed(textW), Sizing.content());
        text.item(TextNode.of(Component.translatableWithFallback(form.labelPrefix() + f.key, f.key))
            .color(editable ? t.ink() : t.inkDim()).shadow(false).maxWidth((int) textW).ellipsis(true));
        Component hint = Component.translatableWithFallback(form.labelPrefix() + f.key + ".hint", "");
        if (!hint.getString().isEmpty()) {
            text.item(wrapped(hint, t.inkDim(), textW, HINT_SCALE));
        }
        return text;
    }

    private Flex fieldRow(Theme t, float rowW, Form form, AdminView.Field f, @Nullable String draft, boolean refocus) {
        if (f.key.equals("arenas") && f.type.equals("list")) {
            return arenaRow(t, rowW, form, f);
        }
        boolean wide = rowW >= 330;
        float padL = 6, padR = 4;
        float controlW = wide ? Math.max(110, Math.min(180, Math.round(rowW * 0.36f))) : rowW - padL - padR;
        float textW = wide ? rowW - controlW - padL - padR - 6 : rowW - padL - padR;
        Component reason = lockReason(form, f);
        boolean editable = reason == null;

        Flex text = labelColumn(t, form, f, textW, editable);
        Widget control = control(form, f, controlW, editable, draft);
        controls.put(form.id(f.key), control);
        if (refocus && editable && control instanceof TextField) {
            pendingFocus = control;
        }

        Flex row = wide ? Flex.row().gap(6).alignItems(Align.CENTER) : Flex.column().gap(2);
        row.padding(Insets.of(3, padR, 3, padL));
        row.sizing(Sizing.fixed(rowW), Sizing.content());
        row.backgroundFill(t.surfaceAlt());
        row.item(text);
        row.item(control);
        if (reason != null) {
            row.tooltip(reason);
            control.tooltip(reason);
        }
        return row;
    }

    // ── Arena picker ────────────────────────────────────────────────────────

    /** "Add arena…": the picker dropdown's resting label (never an option). */
    private static final String ADD = "";
    private static final float CHIP_H = 12;

    /**
     * The "arenas" row: a searchable dropdown of the 1v1-ready arenas not picked yet, and the picked ones as chips
     * under it (click to remove). No chips = every ready arena. Picks that are gone or not ready show red.
     */
    private Flex arenaRow(Theme t, float rowW, Form form, AdminView.Field f) {
        boolean wide = rowW >= 330;
        float padL = 6, padR = 4;
        float innerW = rowW - padL - padR;
        float controlW = wide ? Math.max(110, Math.min(180, Math.round(rowW * 0.36f))) : innerW;
        float textW = wide ? innerW - controlW - 6 : innerW;
        Component lockReason = lockReason(form, f);
        boolean editable = lockReason == null;
        Flex text = labelColumn(t, form, f, textW, editable);

        List<String> picked = currentArenas(form, f.key);
        Map<String, AdminView.ArenaOption> known = new HashMap<>();
        for (AdminView.ArenaOption o : view.arenaOptions) {
            known.put(o.id.toLowerCase(Locale.ROOT), o);
        }
        Set<String> pickedLower = new java.util.HashSet<>();
        for (String id : picked) {
            pickedLower.add(id.toLowerCase(Locale.ROOT));
        }
        List<String> addable = new ArrayList<>();
        for (AdminView.ArenaOption o : view.arenaOptions) {
            if (o.ready && !pickedLower.contains(o.id.toLowerCase(Locale.ROOT))) {
                addable.add(o.id);
            }
        }
        addable.sort(String.CASE_INSENSITIVE_ORDER);

        List<Dropdown<String>> self = new ArrayList<>(1);
        Dropdown<String> dropdown = new Dropdown<>(controlW, addable, ADD,
            id -> id.isEmpty() ? Component.translatable(L + "arenas.add") : Component.literal(id),
            id -> {
                if (!self.isEmpty()) {
                    self.get(0).select(ADD); // back to "Add arena…": the pick shows as a chip
                }
                if (!id.isEmpty()) {
                    List<String> next = currentArenas(form, f.key);
                    if (next.stream().noneMatch(id::equalsIgnoreCase)) {
                        next.add(id);
                        commitArenas(form, f.key, next);
                    }
                }
            }) {
            @Override
            public boolean onKeyPressed(int key, int scanCode, int modifiers) {
                // Up/Down would pick (and add) an arena straight away: only Enter/Space open the list.
                return key != 264 && key != 265 && super.onKeyPressed(key, scanCode, modifiers);
            }
        };
        self.add(dropdown);
        dropdown.searchable(true);
        dropdown.size(controlW, CTRL_H);
        dropdown.sizing(Sizing.fixed(controlW), Sizing.fixed(CTRL_H));
        dropdown.enabled(editable && !addable.isEmpty());
        if (lockReason != null) {
            dropdown.tooltip(lockReason);
        } else if (addable.isEmpty()) {
            dropdown.tooltip(Component.translatable(L + "arenas.none_left"));
        }
        controls.put(form.id(f.key), dropdown);

        Flex top = wide ? Flex.row().gap(6).alignItems(Align.CENTER) : Flex.column().gap(2);
        top.sizing(Sizing.fixed(innerW), Sizing.content());
        top.item(text);
        top.item(dropdown);

        Flex row = Flex.column().gap(3);
        row.padding(Insets.of(3, padR, 3, padL));
        row.sizing(Sizing.fixed(rowW), Sizing.content());
        row.backgroundFill(t.surfaceAlt());
        row.item(top);

        if (picked.isEmpty()) {
            row.item(TextNode.of(Component.translatable(L + "arenas.all")).color(t.inkDim()).shadow(false)
                .maxWidth((int) innerW).ellipsis(true));
        } else {
            List<Button> chips = new ArrayList<>();
            for (String id : picked) {
                AdminView.ArenaOption o = known.get(id.toLowerCase(Locale.ROOT));
                String problem = o == null ? "arenas.missing" : !o.ready ? "arenas.not_ready" : null;
                chips.add(arenaChip(t, id, problem, editable, lockReason, innerW, () -> {
                    List<String> next = currentArenas(form, f.key);
                    if (next.removeIf(id::equalsIgnoreCase)) {
                        commitArenas(form, f.key, next);
                    }
                }));
            }
            for (List<Button> line : wrap(chips, innerW)) {
                Flex r = Flex.row().gap(4).alignItems(Align.CENTER);
                r.sizing(Sizing.fixed(innerW), Sizing.fixed(CHIP_H));
                for (Button chip : line) {
                    r.item(chip);
                }
                row.item(r);
            }
        }
        if (lockReason != null) {
            row.tooltip(lockReason);
        }
        return row;
    }

    /** One picked arena: its id and ✕; red with the reason on hover when it is gone or not ready. */
    private Button arenaChip(Theme t, String id, @Nullable String problem, boolean editable, @Nullable Component lockReason,
                             float maxW, Runnable remove) {
        Font font = Minecraft.getInstance().font;
        boolean bad = problem != null;
        int fill = bad ? Colors.withAlpha(t.danger(), 0x40) : t.surface();
        int border = bad ? t.danger() : t.hairline();
        int ink = bad ? t.danger() : t.ink();
        Button chip = new Button(Math.min(maxW, font.width(id) + font.width("✕") + 14), CHIP_H, Component.literal(id), remove);
        chip.style(chipStyle(t, fill, border, editable ? t.danger() : border, ink));
        chip.secondary(Component.literal("✕")).secondaryColor(bad ? t.danger() : t.inkMid()).cutSecondaryFirst(false);
        chip.enabled(editable);
        List<Component> tip = new ArrayList<>();
        if (bad) {
            tip.add(Component.translatable(L + problem).withColor(t.danger() & 0xFFFFFF));
        }
        if (editable) {
            tip.add(Component.translatable(L + "arenas.remove"));
        } else if (lockReason != null) {
            tip.add(lockReason);
        }
        if (!tip.isEmpty()) {
            chip.tooltip(tip.toArray(Component[]::new));
        }
        return chip;
    }

    private static WidgetStyle chipStyle(Theme t, int fill, int border, int hoverBorder, int ink) {
        WidgetStyle w = t.widgets();
        WidgetStyle.Skin normal = new WidgetStyle.Skin.Flat(fill, border, 1, 3);
        WidgetStyle.Skin hover = new WidgetStyle.Skin.Flat(fill, hoverBorder, 1, 3);
        return new WidgetStyle(normal, hover, hover, normal, w.field(), w.fieldFocused(), w.popup(),
            ink, ink, ink, w.hint(), w.accent(), w.selection(), CHIP_H, w.fieldHeight(), 4, false);
    }

    /** The picks now: the list being sent if any (quick clicks build on it), else the server's. */
    private List<String> currentArenas(Form form, String key) {
        String id = form.id(key);
        return splitList(sent.containsKey(id) ? sent.get(id) : form.value(key));
    }

    /** Sends the new pick list ("-" = none, which means every ready arena). */
    private void commitArenas(Form form, String key, List<String> ids) {
        AdminView.Field f = form.field(key);
        if (f == null || !f.editable || !form.active()) {
            return;
        }
        String value = ids.isEmpty() ? "-" : String.join(",", ids);
        if (normalizeList(value).equals(normalizeList(String.join(",", currentArenas(form, key))))) {
            return;
        }
        sent.put(form.id(key), value);
        committed.add(form.id(key));
        form.sender().accept(key, value);
    }

    private static List<String> splitList(@Nullable String text) {
        String norm = normalizeList(text);
        return norm.isEmpty() ? new ArrayList<>() : new ArrayList<>(List.of(norm.split(",")));
    }

    /** The editor for one field, by type. */
    private Widget control(Form form, AdminView.Field f, float w, boolean editable, @Nullable String draft) {
        String key = f.key;
        String value = f.value == null ? "" : f.value;
        int myGen = gen;
        Widget widget;
        switch (f.type) {
            case "bool" -> {
                boolean on = Boolean.parseBoolean(value);
                Toggle toggle = new Toggle(w, Component.translatable(L + (on ? "on" : "off")), on,
                    v -> commit(form, key, String.valueOf(v)));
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
                Dropdown<String> dropdown = new Dropdown<>(w, choices, selected, c -> choiceLabel(form, key, c),
                    c -> commit(form, key, c));
                dropdown.size(w, CTRL_H);
                dropdown.sizing(Sizing.fixed(w), Sizing.fixed(CTRL_H));
                widget = dropdown;
            }
            case "int" -> {
                long current = parseLong(value);
                if (key.equals("bestOf") && (current == 1 || current == 3 || current == 5)) {
                    TabBar<Integer> seg = new TabBar<>(List.of(1, 3, 5), n -> Component.translatable(L + "best_of", n),
                        (int) current, n -> commit(form, key, String.valueOf(n))).height(CTRL_H).stretch(true);
                    seg.sizing(Sizing.fixed(w), Sizing.fixed(CTRL_H));
                    widget = seg;
                } else {
                    NumberField number = new NumberField(w, current, null);
                    if (key.equals("registrationHours")) {
                        number.range(1, 144).step(1).wheelNeedsFocus(true);
                    } else if (key.startsWith("rewardCoins")) {
                        number.range(0, 10_000_000).step(10).wheelNeedsFocus(true);
                    } else if (key.equals("registrationMinutes")) {
                        number.range(0, 10080).step(5).wheelNeedsFocus(true);
                    } else {
                        number.range(Math.min(0, current), 1_000_000).step(1).wheelNeedsFocus(true);
                    }
                    number.onCommit(v -> {
                        if (myGen == gen) {
                            commit(form, key, String.valueOf(v));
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
                // double, list, string, time: plain text, sent on Enter or leaving the field.
                TextField field = new TextField(w, draft != null ? draft : value, s -> {
                });
                field.maxLength(1000);
                if (f.type.equals("double")) {
                    field.filter(s -> s.matches("-?[0-9]*\\.?[0-9]*"));
                } else if (f.type.equals("list")) {
                    field.hint(Component.translatable(L + "list_hint").getString());
                } else if (f.type.equals("time")) {
                    field.maxLength(5);
                    field.filter(s -> s.matches("[0-9:]*"));
                    field.hint("HH:mm");
                } else if (key.equals("name") && f.type.equals("string")) {
                    field.maxLength(48);
                }
                Runnable send = () -> commitText(myGen, form, key, field);
                field.onSubmit(send);
                field.onFocusLost(send);
                textCommits.put(form.id(key), send);
                field.size(w, CTRL_H);
                field.sizing(Sizing.fixed(w), Sizing.fixed(CTRL_H));
                widget = field;
            }
        }
        widget.enabled(editable);
        return widget;
    }

    private void commitText(int fromGen, Form form, String key, TextField field) {
        if (fromGen != gen) {
            return; // a field of an older build, going away
        }
        AdminView.Field f = form.field(key);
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
        } else if (f.type.equals("time") && !text.matches("\\d{1,2}:\\d{2}")) {
            field.text(f.value); // not HH:mm: back to the real value
            return;
        } else if (f.type.equals("string") && key.equals("name") && text.isEmpty()) {
            field.text(f.value);
            return;
        }
        commit(form, key, text);
    }

    /** Sends one setting unless it is what the server already has (or what was just sent). */
    private void commit(Form form, String key, String value) {
        AdminView.Field f = form.field(key);
        if (f == null || !f.editable || !form.active()) {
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
        String id = form.id(key);
        if (value.equalsIgnoreCase(current) || value.equals(sent.get(id))) {
            return;
        }
        sent.put(id, value);
        committed.add(id);
        form.sender().accept(key, value);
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

    private static Component choiceLabel(Form form, String key, String choice) {
        return Component.translatableWithFallback(form.choicePrefix() + key + "." + choice, choice);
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

    // ── Schedule tab ────────────────────────────────────────────────────────

    /** The time zone field's key in {@link #controls} and {@link #sent}. */
    private static final String ZONE = "#zone";

    @Nullable
    private AdminView.ScheduleEntry entry(@Nullable String id) {
        for (AdminView.ScheduleEntry e : view.schedule) {
            if (e.id.equals(id)) {
                return e;
            }
        }
        return null;
    }

    /** Opens an entry's editor, or the list (null), keeping each page's scroll. */
    private void openEntry(@Nullable String id) {
        commitFocusedText();
        if (scroll != null) {
            scrollByPage.put(pageKey(), scroll.scrollY());
        }
        scroll = null;
        editing = id;
        if (root != null) {
            fill(root);
        }
    }

    private Flex schedulePage(float innerW) {
        Flex page = Flex.column().gap(2).padding(Insets.of(2, 2, 4, 2));
        page.sizing(Sizing.fixed(innerW), Sizing.content());
        return page;
    }

    /** The time zone, an Add button and one row per entry. */
    private Flex scheduleListPage(Theme t, float innerW, @Nullable String focusKey, @Nullable String draft) {
        Flex page = schedulePage(innerW);
        float rowW = innerW - 4;
        int myGen = gen;

        Flex top = Flex.row().gap(6).alignItems(Align.CENTER).padding(Insets.of(3, 4, 3, 6));
        top.sizing(Sizing.fixed(rowW), Sizing.content());
        top.backgroundFill(t.surfaceAlt());
        TextNode zoneLabel = TextNode.of(Component.translatable(L + "schedule.zone")).color(t.ink()).shadow(false);
        top.item(zoneLabel);
        TextField zone = new TextField(140, ZONE.equals(focusKey) && draft != null ? draft : view.scheduleZone, s -> {
        });
        zone.hint("Europe/Kyiv");
        zone.maxLength(64);
        zone.size(140, CTRL_H);
        zone.sizing(Sizing.fixed(140), Sizing.fixed(CTRL_H));
        zone.tooltip(Component.translatable(L + "schedule.zone.hint"));
        Runnable sendZone = () -> {
            if (myGen != gen) {
                return;
            }
            String v = zone.text().trim();
            if (v.isEmpty()) {
                zone.text(view.scheduleZone);
                return;
            }
            if (v.equals(view.scheduleZone) || v.equals(sent.get(ZONE))) {
                return;
            }
            sent.put(ZONE, v);
            committed.add(ZONE);
            send("schedule_zone", "", v);
        };
        zone.onSubmit(sendZone);
        zone.onFocusLost(sendZone);
        controls.put(ZONE, zone);
        textCommits.put(ZONE, sendZone);
        if (ZONE.equals(focusKey)) {
            pendingFocus = zone;
        }
        top.item(zone);
        top.spacer();
        Button add = button(t, Component.translatable(L + "schedule.add"), Kind.PRIMARY, () -> send("schedule_add", "", ""));
        add.tooltip(Component.translatable(L + "schedule.add.hint"));
        top.item(add);
        page.item(top);

        if (view.schedule.isEmpty()) {
            page.item(wrapped(Component.translatable(L + "schedule.empty"), t.inkDim(), rowW, 1f));
        }
        for (AdminView.ScheduleEntry e : view.schedule) {
            page.item(scheduleRow(t, rowW, e));
        }
        return page;
    }

    /** [on] Name ⚠ / "Sat 18:00 · registration 6 h before · in 2 d 4 h" … [Edit] [Delete]. */
    private Flex scheduleRow(Theme t, float rowW, AdminView.ScheduleEntry e) {
        Font font = Minecraft.getInstance().font;
        Form meta = metaForm(e);
        Flex row = Flex.row().gap(6).alignItems(Align.CENTER).padding(Insets.of(3, 4, 3, 4));
        row.sizing(Sizing.fixed(rowW), Sizing.content());
        row.backgroundFill(t.surfaceAlt());

        Toggle on = new Toggle(12, Component.empty(), e.enabled, v -> commit(meta, "enabled", String.valueOf(v)));
        on.sizing(Sizing.fixed(12), Sizing.fixed(12));
        on.tooltip(Component.translatable(L + "schedule.field.enabled.hint"));
        Button edit = button(t, Component.translatable(L + "schedule.edit"), Kind.NORMAL, () -> openEntry(e.id));
        Button delete = button(t, Component.translatable(L + "schedule.delete"), Kind.DANGER, () -> confirmDelete(e));
        float textW = Math.max(60, rowW - 8 - 12 - edit.width() - delete.width() - 3 * 6);

        Flex text = Flex.column().gap(1);
        text.sizing(Sizing.fixed(textW), Sizing.content());
        Flex first = Flex.row().gap(4).alignItems(Align.CENTER);
        first.sizing(Sizing.fixed(textW), Sizing.fixed(9));
        float warnW = e.problems.isEmpty() ? 0 : font.width("⚠") + 4;
        first.item(TextNode.of(Component.literal(e.name.isEmpty() ? e.id : e.name)).color(e.enabled ? t.ink() : t.inkMid())
            .shadow(false).maxWidth((int) Math.max(20, textW - warnW)).ellipsis(true));
        if (!e.problems.isEmpty()) {
            TextNode warn = TextNode.of("⚠").color(t.danger()).shadow(false);
            List<Component> tip = new ArrayList<>();
            tip.add(Component.translatable(L + "schedule.problems").withColor(t.danger() & 0xFFFFFF));
            for (String code : e.problems) {
                tip.add(Component.literal("• ").append(Component.translatable("duels_ld.tournament." + code)));
            }
            warn.tooltip(tip.toArray(Component[]::new));
            first.item(warn);
        }
        text.item(first);
        MutableComponent when = Component.empty()
            .append(Component.translatableWithFallback(L + "schedule.day_short." + e.day.toLowerCase(Locale.ROOT), e.day))
            .append(" " + e.time)
            .append("  ·  ").append(Component.translatable(L + "schedule.registration", e.registrationHours))
            .append("  ·  ").append(startsIn(e.nextStart));
        text.item(wrapped(when, t.inkDim(), textW, HINT_SCALE));

        row.item(on);
        row.item(text);
        row.item(edit);
        row.item(delete);
        return row;
    }

    /** "in 2 d 4 h" until {@code at} (epoch ms); "—" when unknown. */
    private static Component startsIn(long at) {
        if (at <= 0) {
            return Component.literal("—");
        }
        long left = at - System.currentTimeMillis();
        if (left <= 0) {
            return Component.translatable(L + "schedule.now");
        }
        long minutes = Math.max(1, left / 60_000);
        long days = minutes / 1440, hours = (minutes % 1440) / 60, mins = minutes % 60;
        if (days > 0) {
            return Component.translatable(L + "schedule.in_days", days, hours);
        }
        if (hours > 0) {
            return Component.translatable(L + "schedule.in_hours", hours, mins);
        }
        return Component.translatable(L + "schedule.in_minutes", mins);
    }

    /** One entry: [Back], its problems, its own fields, then the same settings form as the Settings tab. */
    private Flex scheduleEditPage(Theme t, float innerW, AdminView.ScheduleEntry e, @Nullable String focusKey,
                                  @Nullable String draft) {
        Flex page = schedulePage(innerW);
        float rowW = innerW - 4;

        Flex top = Flex.row().gap(6).alignItems(Align.CENTER);
        top.sizing(Sizing.fixed(rowW), Sizing.fixed(CTRL_H));
        Button back = button(t, Component.translatable(L + "schedule.back"), Kind.NORMAL, () -> openEntry(null));
        Button delete = button(t, Component.translatable(L + "schedule.delete"), Kind.DANGER, () -> confirmDelete(e));
        top.item(back);
        top.item(TextNode.of(Component.literal(e.name.isEmpty() ? e.id : e.name)).color(t.ink()).shadow(false)
            .maxWidth((int) Math.max(30, rowW - back.width() - delete.width() - 20)).ellipsis(true));
        top.spacer();
        top.item(delete);
        page.item(top);

        List<Component> problems = new ArrayList<>();
        for (String code : e.problems) {
            problems.add(Component.translatable("duels_ld.tournament." + code));
        }
        problemsBox(page, t, rowW, problems);
        Form meta = metaForm(e);
        section(page, t, rowW, Component.translatable(L + "schedule.section.entry"), meta, meta.fields(), focusKey, draft);
        settingsSections(page, t, rowW, entryForm(e), focusKey, draft);
        return page;
    }

    private void confirmDelete(AdminView.ScheduleEntry e) {
        VectorCanvas canvas = canvas();
        if (canvas == null) {
            return;
        }
        Theme t = theme();
        float inner = 240;
        Flex box = dialog(t, inner);
        box.item(TextNode.of(Component.translatable("duels_ld.tournament.screen.confirm.title")).color(t.danger()).shadow(false));
        box.item(wrapped(Component.translatable(L + "schedule.delete.confirm", e.name.isEmpty() ? e.id : e.name),
            t.ink(), inner, 1f));
        Modal[] modal = new Modal[1];
        Flex buttons = Flex.row().gap(6).justify(Justify.END);
        buttons.sizing(Sizing.fill(), Sizing.content());
        Button keep = button(t, Component.translatable(L + "cancel.keep"), Kind.NORMAL, () -> modal[0].close());
        buttons.item(keep);
        buttons.item(button(t, Component.translatable(L + "schedule.delete"), Kind.DANGER, () -> {
            modal[0].close();
            send("schedule_remove", e.id, "");
        }));
        box.item(buttons);
        modal[0] = Modal.open(canvas, box);
        canvas.focus(keep);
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

    // ── Players (1.15.0) ────────────────────────────────────────────────────

    /** Every signed-up player with an online dot, status and [Remove]; then the blocked players with [Unblock]. */
    private Flex playersPage(Theme t, float innerW) {
        Flex page = Flex.column().gap(2).padding(Insets.of(2, 2, 4, 2));
        page.sizing(Sizing.fixed(innerW), Sizing.content());
        float rowW = innerW - 4;
        if (!view.active) {
            page.item(wrapped(Component.translatable(L + "none"), t.inkDim(), rowW, 1f));
            return page;
        }
        page.item(TextNode.of(playersSummary()).color(t.inkMid()).shadow(false));
        if (view.players.isEmpty()) {
            page.item(wrapped(Component.translatable(L + "entrants.none"), t.inkDim(), rowW, 1f));
        }
        for (AdminView.Player p : view.players) {
            page.item(playerRow(t, rowW, p, false));
        }
        if (!view.blocked.isEmpty()) {
            page.item(TextNode.of(Component.translatable(L + "players.blocked", view.blocked.size()))
                .color(t.ink()).shadow(false));
            for (AdminView.Player p : view.blocked) {
                page.item(playerRow(t, rowW, p, true));
            }
        }
        return page;
    }

    private Flex playerRow(Theme t, float rowW, AdminView.Player p, boolean blockedList) {
        Font font = Minecraft.getInstance().font;
        Flex row = Flex.row().gap(5).alignItems(Align.CENTER).padding(Insets.of(1, 3, 1, 5));
        row.sizing(Sizing.fixed(rowW), Sizing.fixed(CTRL_H + 2));
        row.backgroundFill(t.surfaceAlt());

        Flex dot = Flex.row();
        dot.sizing(Sizing.fixed(6), Sizing.fixed(6));
        dot.backgroundBox(BoxStyle.fill(p.online ? t.success() : t.inkDim()).withRadius(3));
        dot.tooltip(Component.translatable(L + (p.online ? "players.online" : "players.offline")));
        row.item(dot);

        Button action = null;
        if (view.canKick) {
            if (blockedList) {
                action = button(t, Component.translatable(L + "players.unblock"), Kind.NORMAL,
                    () -> sendFor(view.id, "unblock", p.id, ""));
                action.tooltip(Component.translatable(L + "players.unblock.hint"));
            } else if (p.status.isEmpty() || p.status.equals("in_match")) {
                action = button(t, Component.translatable(L + "players.remove"), Kind.DANGER, () -> confirmKick(p, false));
            } else if (p.status.equals("out") || p.status.equals("withdrawn")) {
                // Already out: removing changes nothing, but staff may still keep them from joining again.
                action = button(t, Component.translatable(L + "players.block"), Kind.NORMAL, () -> confirmKick(p, true));
                action.tooltip(Component.translatable(L + "players.block.hint"));
            }
        }
        Component status = p.status.isEmpty() || blockedList ? null
            : Component.translatable(L + "players.status." + p.status);
        float statusW = status == null ? 0 : font.width(status) + 13;
        float actionW = action == null ? 0 : action.width() + 5;
        float nameW = Math.max(30, rowW - 8 - 11 - statusW - actionW);
        if (blockedList) {
            // Name, then who blocked them and why, small.
            MutableComponent who = Component.translatable(L + "players.blocked_by", p.by.isEmpty() ? "?" : p.by, time(p.at));
            if (!p.reason.isEmpty()) {
                who.append(" · ").append(p.reason);
            }
            Flex text = Flex.column().gap(0);
            text.sizing(Sizing.fixed(nameW), Sizing.content());
            text.item(TextNode.of(Component.literal(p.name)).color(t.ink()).shadow(false)
                .maxWidth((int) nameW).ellipsis(true));
            TextNode detail = TextNode.of(who).color(t.inkDim()).shadow(false).scale(HINT_SCALE)
                .maxWidth((int) (nameW / HINT_SCALE)).ellipsis(true);
            detail.tooltip(who);
            text.item(detail);
            row.item(text);
        } else {
            row.item(TextNode.of(Component.literal(p.name)).color(p.status.isEmpty() || p.status.equals("in_match")
                ? t.ink() : t.inkDim()).shadow(false).maxWidth((int) nameW).ellipsis(true));
        }
        row.spacer();
        if (status != null) {
            row.item(badge(status, statusColor(t, p.status)));
        }
        if (action != null) {
            row.item(action);
        }
        return row;
    }

    private static int statusColor(Theme t, String status) {
        return switch (status) {
            case "in_match" -> t.accent();
            case "withdrawn", "blocked" -> t.danger();
            default -> t.inkDim();
        };
    }

    /**
     * Remove (or, for a player already out, block): an optional reason and "Don't let them rejoin" (off by default).
     * The tournament is fixed when the dialog opens, so switching the picker meanwhile can't redirect it.
     */
    private void confirmKick(AdminView.Player p, boolean blockOnly) {
        VectorCanvas canvas = canvas();
        if (canvas == null) {
            return;
        }
        Theme t = theme();
        String tournament = view.id;
        boolean registration = "DRAFT".equals(view.state) || "REGISTRATION".equals(view.state);
        float inner = 250;
        Flex box = dialog(t, inner);
        box.item(TextNode.of(Component.translatable(L + (blockOnly ? "kick.block_title" : "kick.title"), p.name))
            .color(t.danger()).shadow(false).maxWidth((int) inner).ellipsis(true));
        String what = blockOnly ? "kick.block_text" : registration ? "kick.text.registration" : "kick.text.running";
        box.item(wrapped(Component.translatable(L + what, p.name), t.ink(), inner, 1f));
        if (!blockOnly && "in_match".equals(p.status)) {
            box.item(wrapped(Component.translatable(L + "kick.text.in_match"), t.warning(), inner, 1f));
        }
        if (!blockOnly && !p.online) {
            box.item(wrapped(Component.translatable(L + "kick.text.offline"), t.inkMid(), inner, HINT_SCALE));
        }
        TextField reason = new TextField(inner, "", s -> {
        });
        reason.hint(Component.translatable(L + "kick.reason").getString());
        reason.maxLength(200);
        reason.size(inner, CTRL_H);
        box.item(reason);
        Toggle block = new Toggle(inner, Component.translatable(L + "kick.no_rejoin"), blockOnly, v -> {
        });
        block.sizing(Sizing.fixed(inner), Sizing.fixed(12));
        if (!blockOnly) {
            box.item(block);
        }
        Modal[] modal = new Modal[1];
        Flex buttons = Flex.row().gap(6).justify(Justify.END);
        buttons.sizing(Sizing.fill(), Sizing.content());
        Button keep = button(t, Component.translatable(L + "cancel.keep"), Kind.NORMAL, () -> modal[0].close());
        buttons.item(keep);
        buttons.item(button(t, Component.translatable(L + (blockOnly ? "players.block" : "players.remove")), Kind.DANGER, () -> {
            modal[0].close();
            sendFor(tournament, blockOnly || block.value() ? "kick_block" : "kick", p.id, reason.text().trim());
        }));
        box.item(buttons);
        modal[0] = Modal.open(canvas, box);
        canvas.focus(reason);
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
