package net.ledok.duels_ld.tournament;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.ledok.duels_ld.DuelsLdMod;
import net.minecraft.core.HolderLookup;
import net.minecraft.resources.RegistryOps;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/**
 * Reward item stacks as text: {@link ItemStack#CODEC} as JSON with registry access, so components (enchantments,
 * names, custom data) survive. The server encodes with its registry access; the client decodes with its own to draw
 * the panel's chips.
 */
public final class RewardItems {
    private RewardItems() {
    }

    /** The stack as JSON text, or null for an empty or unencodable stack. */
    public static String encode(ItemStack stack, HolderLookup.Provider registries) {
        if (stack == null || stack.isEmpty()) return null;
        return ItemStack.CODEC.encodeStart(RegistryOps.create(JsonOps.INSTANCE, registries), stack)
                .result().map(JsonElement::toString).orElse(null);
    }

    /** The stack, or {@link ItemStack#EMPTY} when the text doesn't parse (unknown item, bad JSON). */
    public static ItemStack decode(String text, HolderLookup.Provider registries) {
        try {
            return ItemStack.CODEC.parse(RegistryOps.create(JsonOps.INSTANCE, registries), JsonParser.parseString(text))
                    .result().orElse(ItemStack.EMPTY);
        } catch (RuntimeException e) {
            return ItemStack.EMPTY;
        }
    }

    /** Every stack that decodes; bad ones are logged and left out. */
    public static List<ItemStack> decodeAll(List<String> texts, HolderLookup.Provider registries, String where) {
        List<ItemStack> out = new ArrayList<>();
        for (String text : texts) {
            ItemStack stack = decode(text, registries);
            if (stack.isEmpty()) {
                DuelsLdMod.LOGGER.warn("[Duels] {}: a reward item couldn't be read and is left out: {}", where, text);
            } else {
                out.add(stack);
            }
        }
        return out;
    }
}
