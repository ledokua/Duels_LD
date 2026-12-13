package net.ledok.duels_ld.integration;

import net.fabricmc.loader.api.FabricLoader;
import net.ledok.duels_ld.DuelsLdMod;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.lang.reflect.Method;
import java.util.List;

/**
 * Clears a player's Spell Engine cooldowns (tournament rounds start even). By reflection: Duels has no Spell Engine
 * dependency. These are Spell Engine's own method names, so they don't change with remapping.
 */
public final class SpellCooldowns {
    private static final boolean AVAILABLE = FabricLoader.getInstance().isModLoaded("spell_engine");
    private static Method getManager;
    private static Method onCooldown;
    private static Method reset;
    private static Method pushSync;
    private static boolean broken;

    private SpellCooldowns() {
    }

    /** Clears every running spell cooldown and syncs the client. Does nothing without Spell Engine. */
    public static void reset(ServerPlayer player) {
        if (!AVAILABLE || broken || player == null) return;
        try {
            if (getManager == null) {
                Class<?> caster = Class.forName("net.spell_engine.internals.casting.SpellCaster$Player");
                Class<?> manager = Class.forName("net.spell_engine.internals.cost.SpellCooldownManager");
                getManager = caster.getMethod("getCooldownManager");
                onCooldown = manager.getMethod("spellsOnCooldown");
                reset = manager.getMethod("reset", ResourceLocation.class);
                pushSync = manager.getMethod("pushSync");
            }
            if (!getManager.getDeclaringClass().isInstance(player)) return;
            Object manager = getManager.invoke(player);
            if (manager == null) return;
            List<?> ids = List.copyOf((List<?>) onCooldown.invoke(manager));
            for (Object id : ids) {
                reset.invoke(manager, id);
            }
            if (!ids.isEmpty()) pushSync.invoke(manager);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            broken = true;
            DuelsLdMod.LOGGER.warn("[Duels] Couldn't reset Spell Engine cooldowns (turned off): {}", e.toString());
        }
    }
}
