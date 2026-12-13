package net.ledok.duels_ld.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;

/** Tournament notices from the server: a bell and a toast in their own slot (not vanilla's shared one). */
public final class TournamentToast {
    private static final SystemToast.SystemToastId TOAST_ID = new SystemToast.SystemToastId();

    private TournamentToast() {
    }

    public static void show(Component title, Component text) {
        Minecraft mc = Minecraft.getInstance();
        mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_BELL.value(), 1.2f, 1f));
        SystemToast.addOrUpdate(mc.getToasts(), TOAST_ID, title, text);
    }
}
