package net.ledok.duels_ld.manager;

import net.ledok.duels_ld.DuelsLdMod;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;

/**
 * Ranked fighters count as one player level for max health (LeDok 2026-11-19, {@code rankedLevelSync}). Fallen Eden's
 * skill-tree nodes each give +2 max health (Pufferfish's Skills attribute rewards, modifier ids
 * {@code puffish_skills:*}), so a level-40 player had far more HP than a level-12 one on the same rental kit. For the
 * match a transient modifier evens that part out to {@code level × healthPerSkillPoint}; gear %HP then scales the same
 * base for everyone.
 *
 * <p>Transient: it's never saved, so a crash or relog drops it on its own; every end path removes it too
 * ({@link #remove}), and a reconnect within the grace puts it back ({@link #apply}).
 */
public final class RankedLevelSync {
    public static final ResourceLocation MODIFIER_ID =
        ResourceLocation.fromNamespaceAndPath(DuelsLdMod.MOD_ID, "ranked_level_sync");
    private static final String SKILLS_NAMESPACE = "puffish_skills";

    private RankedLevelSync() {
    }

    private static MatchmakingConfigManager.RankedLevelSyncConfig config() {
        return MatchmakingConfigManager.getConfig().rankedLevelSync;
    }

    /** Whether this match evens out max health (ranked only). */
    static boolean applies(ActiveMatch match) {
        if (match.isTournament()) {
            return match.getTournament().levelSync();
        }
        MatchmakingConfigManager.RankedLevelSyncConfig cfg = config();
        return cfg != null && cfg.enabled && match.isMatchmaking() && !match.isWager();
    }

    /** Max health the player's own skill tree gives now (without this sync). */
    static double ownSkillHealth(ServerPlayer player) {
        AttributeInstance maxHealth = player.getAttribute(Attributes.MAX_HEALTH);
        if (maxHealth == null) {
            return 0.0;
        }
        double sum = 0.0;
        for (AttributeModifier modifier : maxHealth.getModifiers()) {
            if (modifier.operation() == AttributeModifier.Operation.ADD_VALUE
                && SKILLS_NAMESPACE.equals(modifier.id().getNamespace())) {
                sum += modifier.amount();
            }
        }
        return sum;
    }

    /** Evens the player's skill-tree max health out to the ranked level. Doesn't heal. */
    /** The level max health is set from: the tournament's, else the ranked config's. */
    static int levelFor(ActiveMatch match) {
        return match.isTournament() ? match.getTournament().settings.level : config().level;
    }

    static void apply(ServerPlayer player) {
        apply(player, config().level);
    }

    static void apply(ServerPlayer player, int level) {
        AttributeInstance maxHealth = player == null ? null : player.getAttribute(Attributes.MAX_HEALTH);
        if (maxHealth == null) {
            return;
        }
        maxHealth.removeModifier(MODIFIER_ID);
        MatchmakingConfigManager.RankedLevelSyncConfig cfg = config();
        double own = ownSkillHealth(player);
        double delta = Math.max(0, level) * cfg.healthPerSkillPoint - own;
        if (Math.abs(delta) > 1.0e-4) {
            maxHealth.addTransientModifier(new AttributeModifier(MODIFIER_ID, delta, AttributeModifier.Operation.ADD_VALUE));
        }
        if (player.getHealth() > player.getMaxHealth()) {
            player.setHealth(player.getMaxHealth());
        }
        DuelsLdMod.LOGGER.info("[Duels] Ranked level sync: {} skill HP {} -> {} (level {}), max HP {}",
            player.getGameProfile().getName(), own, own + delta, level, player.getMaxHealth());
    }

    /** Takes the sync off again (any end path). */
    static void remove(ServerPlayer player) {
        AttributeInstance maxHealth = player == null ? null : player.getAttribute(Attributes.MAX_HEALTH);
        if (maxHealth == null || !maxHealth.hasModifier(MODIFIER_ID)) {
            return;
        }
        maxHealth.removeModifier(MODIFIER_ID);
        if (player.getHealth() > player.getMaxHealth()) {
            player.setHealth(player.getMaxHealth());
        }
    }
}
