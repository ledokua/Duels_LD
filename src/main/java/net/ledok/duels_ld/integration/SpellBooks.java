package net.ledok.duels_ld.integration;

import net.fabricmc.loader.api.FabricLoader;
import net.ledok.duels_ld.DuelsLdMod;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.lang.reflect.Method;
import java.util.List;

/**
 * The spell book a fighter wears (1.17.0: the bracket's kit icon). Spell Engine puts books in a Trinkets slot and
 * tags them {@code spell_engine:spell_books}. Read by reflection through Spell Engine's own
 * {@code TrinketsCompat.getEquippedStacks(Player)} (its own name, not remapped); Duels has no Spell Engine dependency.
 */
public final class SpellBooks {
    public static final TagKey<Item> SPELL_BOOKS =
            TagKey.create(Registries.ITEM, ResourceLocation.fromNamespaceAndPath("spell_engine", "spell_books"));
    private static final boolean AVAILABLE = FabricLoader.getInstance().isModLoaded("spell_engine");
    private static Method equipped;
    private static boolean broken;

    private SpellBooks() {
    }

    /** The worn spell book, else one in the inventory (the kit's), else the main-hand item; EMPTY when none. */
    public static ItemStack iconOf(ServerPlayer player) {
        ItemStack book = equippedBook(player);
        if (book.isEmpty()) book = inventoryBook(player);
        if (book.isEmpty()) book = player.getMainHandItem();
        return book.isEmpty() ? ItemStack.EMPTY : book.copyWithCount(1);
    }

    /** A book in a Trinkets slot (where Spell Engine reads it), or EMPTY. */
    public static ItemStack equippedBook(Player player) {
        if (!AVAILABLE || broken) return ItemStack.EMPTY;
        try {
            if (equipped == null) {
                Class<?> compat = Class.forName("net.spell_engine.fabric.compat.trinkets.TrinketsCompat");
                equipped = compat.getMethod("getEquippedStacks", Player.class);
            }
            Object result = equipped.invoke(null, player);
            if (result instanceof List<?> stacks) {
                for (Object o : stacks) {
                    if (o instanceof ItemStack stack && !stack.isEmpty() && stack.is(SPELL_BOOKS)) return stack;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            broken = true;
            DuelsLdMod.LOGGER.warn("[Duels] Couldn't read equipped spell books (kit icons use the inventory): {}", e.toString());
        }
        return ItemStack.EMPTY;
    }

    /** A book anywhere in the inventory (hands and armor included), or EMPTY. */
    public static ItemStack inventoryBook(Player player) {
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (!stack.isEmpty() && stack.is(SPELL_BOOKS)) return stack;
        }
        return ItemStack.EMPTY;
    }
}
