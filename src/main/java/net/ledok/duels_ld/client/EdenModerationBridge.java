package net.ledok.duels_ld.client;

import net.fabricmc.loader.api.FabricLoader;
import net.ledok.duels_ld.DuelsLdMod;
import net.ledok.duels_ld.tournament.AdminSync;
import net.minecraft.network.chat.Component;

/**
 * Puts the tournament admin panel into Eden's Moderation window (Eden 1.3.162+), in the world group next to
 * Activities. Without that Eden, {@code /duel tournament admin} opens Duels' own screen.
 */
public final class EdenModerationBridge {
    private EdenModerationBridge() {
    }

    public static void register() {
        if (!FabricLoader.getInstance().isModLoaded("eden_ld")) return;
        try {
            Class.forName("net.ledok.eden_ld.api.client.EdenModerationSections", false, EdenModerationBridge.class.getClassLoader());
        } catch (ClassNotFoundException | LinkageError e) {
            return;
        }
        try {
            Hook.register();
        } catch (RuntimeException | LinkageError e) {
            DuelsLdMod.LOGGER.warn("[Duels] Couldn't add the tournament section to Eden's Moderation window: {}", e.toString());
        }
    }

    /** Separate class: loaded only when Eden's API is there. */
    private static final class Hook {
        static void register() {
            net.ledok.eden_ld.api.client.EdenModerationSections.register(AdminSync.SECTION_ID,
                    Component.translatable("duels_ld.tournament.admin.section"),
                    net.ledok.eden_ld.api.client.EdenModerationSections.GROUP_WORLD,
                    new net.ledok.eden_ld.api.client.EdenModerationSections.Section() {
                        @Override
                        public net.ledok.vectorlib.client.canvas.CanvasNode build(
                                net.ledok.eden_ld.api.client.EdenModerationSections.Host host) {
                            return TournamentAdminPanel.instance().build(host.width(), host.height());
                        }

                        @Override
                        public void opened(net.ledok.eden_ld.api.client.EdenModerationSections.Host host) {
                            TournamentAdminPanel panel = TournamentAdminPanel.instance();
                            panel.setRebuildHook(host::rebuild);
                            panel.onShown();
                        }

                        @Override
                        public void closed() {
                            TournamentAdminPanel.instance().onHidden();
                        }
                    });
        }
    }
}
