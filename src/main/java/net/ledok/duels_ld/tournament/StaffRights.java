package net.ledok.duels_ld.tournament;

import net.ledok.duels_ld.DuelsLdMod;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

import java.lang.reflect.Method;

/**
 * Who may run a tournament: permission node {@code duels_ld.tournament.admin} when a permissions mod (LuckPerms, via
 * fabric-permissions-api) knows it, else op level 2. The same rule as Eden's Moderation section check.
 */
public final class StaffRights {
    public static final String NODE = "duels_ld.tournament.admin";
    private static final Method CHECK = find();

    private StaffRights() {
    }

    private static Method find() {
        try {
            return Class.forName("me.lucko.fabric.api.permissions.v0.Permissions")
                    .getMethod("check", Entity.class, String.class, int.class);
        } catch (ReflectiveOperationException | LinkageError e) {
            return null;
        }
    }

    public static boolean isStaff(ServerPlayer player) {
        if (CHECK != null) {
            try {
                return (boolean) CHECK.invoke(null, player, NODE, 2);
            } catch (ReflectiveOperationException | RuntimeException e) {
                DuelsLdMod.LOGGER.debug("[Duels] permission check failed, falling back to op level", e);
            }
        }
        return player.hasPermissions(2);
    }

    /** Who may set reward commands (they run as the console): node, else op level 4 (audit H-1). */
    public static final String REWARD_COMMANDS_NODE = "duels_ld.tournament.reward_commands";
    /** Who may set coin and item rewards: node, else op level 4 (audit H-1). */
    public static final String REWARDS_NODE = "duels_ld.tournament.rewards";

    public static boolean isRewardCommandKey(String key) {
        return key.toLowerCase(java.util.Locale.ROOT).startsWith("rewardcommand");
    }

    public static boolean isRewardKey(String key) {
        String k = key.toLowerCase(java.util.Locale.ROOT);
        return k.startsWith("rewardcoins") || k.startsWith("rewarditems");
    }

    /**
     * Whether {@code player} may change this setting. Reward commands and coin/item rewards need their own rights; every
     * other key only needs {@link #isStaff}. A null player is a command from the console (callers check its level).
     */
    public static boolean mayEditSetting(@org.jetbrains.annotations.Nullable ServerPlayer player, String key) {
        if (player == null) return true;
        if (isRewardCommandKey(key)) return check(player, REWARD_COMMANDS_NODE, 4);
        if (isRewardKey(key)) return mayEditRewards(player);
        return true;
    }

    public static boolean mayEditRewards(@org.jetbrains.annotations.Nullable ServerPlayer player) {
        return player == null || check(player, REWARDS_NODE, 4);
    }

    private static boolean check(ServerPlayer player, String node, int level) {
        if (CHECK != null) {
            try {
                return (boolean) CHECK.invoke(null, player, node, level);
            } catch (ReflectiveOperationException | RuntimeException e) {
                DuelsLdMod.LOGGER.debug("[Duels] permission check failed, falling back to op level", e);
            }
        }
        return player.hasPermissions(level);
    }
}
