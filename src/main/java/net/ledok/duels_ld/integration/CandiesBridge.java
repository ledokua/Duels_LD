package net.ledok.duels_ld.integration;

import net.fabricmc.loader.api.FabricLoader;
import net.ledok.candiesld.api.CandiesApi;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

/**
 * Thin, optional bridge to Candies_LD 0.1.2+'s {@code CandiesApi}: the candies' artificial HP isn't a mob effect, so the
 * ranked buff stash puts it aside through this. Candies classes are only touched inside {@link Impl}; without
 * Candies (or with an older one) every call does nothing. Server thread only.
 */
public final class CandiesBridge {
    private static final String API_CLASS = "net.ledok.candiesld.api.CandiesApi";
    private static final boolean AVAILABLE = FabricLoader.getInstance().isModLoaded("candies_ld") && classExists();

    private CandiesBridge() {
    }

    public static boolean isAvailable() {
        return AVAILABLE;
    }

    /** Takes the player's AHP pool out (it's empty afterwards); null when there is none or no Candies. */
    public static @Nullable CompoundTag snapshotAhp(ServerPlayer player) {
        return AVAILABLE && player != null ? Impl.snapshot(player) : null;
    }

    /** Replaces the player's AHP pool with the snapshot (null empties it). */
    public static void restoreAhp(ServerPlayer player, @Nullable CompoundTag snapshot) {
        if (AVAILABLE && player != null) {
            Impl.restore(player, snapshot);
        }
    }

    private static boolean classExists() {
        try {
            Class.forName(API_CLASS, false, CandiesBridge.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    private static final class Impl {
        static @Nullable CompoundTag snapshot(ServerPlayer player) {
            return CandiesApi.snapshotAhp(player);
        }

        static void restore(ServerPlayer player, @Nullable CompoundTag snapshot) {
            CandiesApi.restoreAhp(player, snapshot);
        }
    }
}
