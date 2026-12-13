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
}
