package net.ledok.duels_ld.client;

import net.ledok.duels_ld.tournament.AdminView;
import net.ledok.vectorlib.client.canvas.CanvasNode;
import net.ledok.vectorlib.client.canvas.layout.Align;
import net.ledok.vectorlib.client.canvas.layout.Flex;
import net.ledok.vectorlib.client.canvas.layout.Insets;
import net.ledok.vectorlib.client.canvas.layout.Sizing;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

/**
 * Duels' own tournament admin screen ({@code /duel tournament admin}): a title bar over the shared
 * {@link TournamentAdminPanel}, at the same 424 × 288 Eden's Moderation window gives it.
 */
public class TournamentAdminScreen extends DuelsScreen {

    static final float PANEL_W = 424;
    static final float PANEL_H = 288;
    private static final float PAD = 6;
    private static final float TITLE_H = 20;
    private static final int BG = 0xFF070E14;

    private final TournamentAdminPanel panel = TournamentAdminPanel.instance();
    private boolean subscribed;
    @Nullable private Runnable previousHook;

    public TournamentAdminScreen(AdminView view) {
        super(Component.translatable("duels_ld.tournament.admin.title"), UiTheme.MODERN,
            (int) (PANEL_W + 2 * PAD), (int) (PANEL_W + 2 * PAD),
            (int) (TITLE_H + PANEL_H + 2 * PAD), (int) (TITLE_H + PANEL_H + 2 * PAD), BG);
        panel.update(view); // not shown yet: only stores the view
    }

    @Override
    protected void init() {
        // Once per screen: init runs again on every window resize.
        if (!subscribed) {
            subscribed = true;
            previousHook = panel.rebuildHook();
            panel.setRebuildHook(this::rebuild);
            panel.onShown();
        }
        super.init();
    }

    @Override
    public void removed() {
        super.removed();
        if (subscribed) {
            subscribed = false;
            panel.onHidden();
            panel.setRebuildHook(previousHook);
            previousHook = null;
        }
    }

    @Override
    protected void build(Flex shell) {
        Flex title = Flex.row().gap(6).padding(Insets.of(1, PAD, 1, PAD + 2)).alignItems(Align.CENTER);
        title.sizing(Sizing.fill(), Sizing.fixed(TITLE_H));
        title.background(T.bar());
        title.item(text(Component.translatable("duels_ld.tournament.admin.title"), T.ink));
        title.spacer();
        title.item(button(Component.literal("×"), 18, 16, T.panel, T.accent, T.hairline, this::onClose));
        shell.item(title);

        Flex body = Flex.column().padding(Insets.of(PAD));
        body.sizing(Sizing.fill(), Sizing.expand());
        CanvasNode node = panel.build(PANEL_W, PANEL_H, T.theme());
        body.item(node);
        shell.item(body);
    }
}
