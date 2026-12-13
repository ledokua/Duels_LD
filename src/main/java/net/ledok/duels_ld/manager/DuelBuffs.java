package net.ledok.duels_ld.manager;

import net.ledok.duels_ld.DuelsLdMod;
import net.ledok.duels_ld.api.DuelsApi;
import net.ledok.duels_ld.integration.CandiesBridge;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Puts fighters' pre-fight buffs aside and gives them back (LeDok 2026-11-19, {@code buffStash}). Players ate rainbow
 * candies before ranked fights to stack damage reduction; the buffs aren't deleted, they're stored.
 *
 * <ul>
 *   <li><b>Fight start</b> (end of the countdown, after the rental pick): every mob effect except {@code keepEffects}
 *       (infinite ones included: candy buffs last until death) is saved with its remaining time and removed; vanilla absorption and Candies_LD's AHP pool
 *       are saved and emptied. Health is clamped to the new max.</li>
 *   <li><b>During the fight</b> anything gained works as usual.</li>
 *   <li><b>Any end</b> ({@link #restore}, from every restore path): the fight's effects, absorption and AHP are cleared
 *       and the stored ones come back as they were.</li>
 * </ul>
 * The stash is world SavedData ({@code duels_ld/buffs}): after a crash, a server stop or an offline forfeit it comes
 * back at the player's next login.
 */
public final class DuelBuffs {
    private DuelBuffs() {
    }

    private static MatchmakingConfigManager.BuffStashConfig config() {
        return MatchmakingConfigManager.getConfig().buffStash;
    }

    /** The match kind as the {@code buffStash.modes} list names it. */
    static String kind(ActiveMatch match, DuelsApi.Mode mode) {
        String size = mode == DuelsApi.Mode.TWO_V_TWO ? "2v2" : "1v1";
        if (match.isWager()) {
            return "wager";
        }
        if (match.isTournament()) {
            return "tournament";
        }
        return (match.isMatchmaking() ? "ranked_" : "casual_") + size;
    }

    static boolean applies(ActiveMatch match, DuelsApi.Mode mode) {
        MatchmakingConfigManager.BuffStashConfig cfg = config();
        if (match.isTournament()) {
            // The tournament's own switch: buffs from before the match are kept or put aside for the whole series.
            return cfg != null && !match.getTournament().settings.keepBuffs;
        }
        return cfg != null && cfg.enabled && cfg.modes != null && cfg.modes.contains(kind(match, mode));
    }

    /**
     * Effects that stay on the player through the fight: only {@code keepEffects}. Infinite effects are put aside too:
     * candy buffs such as {@code candies_ld:rainbow_shield} last until death.
     */
    private static boolean kept(MobEffectInstance effect) {
        List<String> keep = config().keepEffects;
        if (keep == null || keep.isEmpty()) {
            return false;
        }
        ResourceLocation id = BuiltInRegistries.MOB_EFFECT.getKey(effect.getEffect().value());
        return id != null && keep.contains(id.toString());
    }

    /** The fight begins: stash and clear every online fighter's buffs. */
    static void suspend(MinecraftServer server, ActiveMatch match, DuelsApi.Mode mode, List<UUID> fighters) {
        if (!applies(match, mode)) {
            return;
        }
        Store store = Store.get(server);
        for (UUID id : fighters) {
            ServerPlayer player = server.getPlayerList().getPlayer(id);
            if (player == null || store.stash.containsKey(id)) {
                continue;
            }
            CompoundTag stash = new CompoundTag();
            // Absorption first: removing the Absorption effect would drop it.
            float absorption = player.getAbsorptionAmount();
            stash.putFloat("absorption", absorption);
            ListTag effects = new ListTag();
            List<String> names = new ArrayList<>();
            for (MobEffectInstance effect : new ArrayList<>(player.getActiveEffects())) {
                if (kept(effect)) {
                    continue;
                }
                effects.add(effect.save());
                names.add(effect.getDescriptionId() + " " + (effect.getAmplifier() + 1) + " " + effect.getDuration() / 20 + "s");
                player.removeEffect(effect.getEffect());
            }
            stash.put("effects", effects);
            player.setAbsorptionAmount(0.0f);
            CompoundTag ahp = CandiesBridge.snapshotAhp(player);
            if (ahp != null) {
                stash.put("candies_ahp", ahp);
            }
            if (player.getHealth() > player.getMaxHealth()) {
                player.setHealth(player.getMaxHealth());
            }
            store.stash.put(id, stash);
            store.setDirty();
            if (!names.isEmpty() || absorption > 0 || ahp != null) {
                player.sendSystemMessage(net.minecraft.network.chat.Component.translatable("duels_ld.buffs.stashed")
                    .withStyle(net.minecraft.ChatFormatting.GRAY));
                DuelsLdMod.LOGGER.info("[Duels] Buffs put aside for {}: effects {}, absorption {}, candy AHP {}",
                    player.getGameProfile().getName(), names, absorption, ahp != null);
            }
        }
    }

    /** Whether the player has buffs waiting (a match ended while they were away). */
    static boolean has(MinecraftServer server, UUID player) {
        return Store.get(server).stash.containsKey(player);
    }

    /**
     * The match is over for this player: clears what the fight left (effects, absorption, AHP) and gives the stash
     * back. Does nothing for a player without a stash (unranked matches).
     */
    static void restore(ServerPlayer player) {
        if (player == null) {
            return;
        }
        Store store = Store.get(player.server);
        CompoundTag stash = store.stash.remove(player.getUUID());
        if (stash == null) {
            return;
        }
        store.setDirty();
        for (MobEffectInstance effect : new ArrayList<>(player.getActiveEffects())) {
            if (!kept(effect)) {
                player.removeEffect(effect.getEffect());
            }
        }
        player.setAbsorptionAmount(0.0f);
        ListTag effects = stash.getList("effects", Tag.TAG_COMPOUND);
        int back = 0;
        for (int i = 0; i < effects.size(); i++) {
            MobEffectInstance effect = MobEffectInstance.load(effects.getCompound(i));
            if (effect != null) {
                player.addEffect(effect);
                back++;
            }
        }
        // After the effects, so Absorption's own max is back first.
        player.setAbsorptionAmount(stash.getFloat("absorption"));
        CandiesBridge.restoreAhp(player, stash.contains("candies_ahp") ? stash.getCompound("candies_ahp") : null);
        if (player.getHealth() > player.getMaxHealth()) {
            player.setHealth(player.getMaxHealth());
        }
        if (back > 0 || stash.getFloat("absorption") > 0 || stash.contains("candies_ahp")) {
            player.sendSystemMessage(net.minecraft.network.chat.Component.translatable("duels_ld.buffs.restored")
                .withStyle(net.minecraft.ChatFormatting.GRAY));
        }
        DuelsLdMod.LOGGER.info("[Duels] Buffs given back to {}: {} effects, absorption {}, candy AHP {}",
            player.getGameProfile().getName(), back, stash.getFloat("absorption"), stash.contains("candies_ahp"));
    }

    /** Stashed buffs per player, kept until given back (world SavedData {@code duels_ld/buffs}). */
    static final class Store extends SavedData {
        private static final String DATA_ID = "duels_ld/buffs";
        private static final Factory<Store> FACTORY = new Factory<>(Store::new, Store::load, null);

        final Map<UUID, CompoundTag> stash = new HashMap<>();

        static Store get(MinecraftServer server) {
            return server.overworld().getDataStorage().computeIfAbsent(FACTORY, DATA_ID);
        }

        @Override
        public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
            ListTag list = new ListTag();
            for (Map.Entry<UUID, CompoundTag> entry : stash.entrySet()) {
                CompoundTag element = entry.getValue().copy();
                element.putUUID("uuid", entry.getKey());
                list.add(element);
            }
            tag.put("players", list);
            return tag;
        }

        private static Store load(CompoundTag tag, HolderLookup.Provider registries) {
            Store store = new Store();
            ListTag list = tag.getList("players", Tag.TAG_COMPOUND);
            for (int i = 0; i < list.size(); i++) {
                CompoundTag element = list.getCompound(i).copy();
                if (!element.hasUUID("uuid")) {
                    continue;
                }
                UUID id = element.getUUID("uuid");
                element.remove("uuid");
                store.stash.put(id, element);
            }
            return store;
        }
    }
}
