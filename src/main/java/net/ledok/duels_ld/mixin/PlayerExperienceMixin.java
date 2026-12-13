package net.ledok.duels_ld.mixin;

import net.ledok.duels_ld.manager.DuelManager;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Tournament fighters gain no XP (plan §5, D1: "no progression" freezes XP during the series). */
@Mixin(Player.class)
public class PlayerExperienceMixin {

    @Inject(method = "giveExperiencePoints", at = @At("HEAD"), cancellable = true)
    private void duels_ld$freezePoints(int amount, CallbackInfo ci) {
        if (amount > 0 && (Object) this instanceof ServerPlayer player && DuelManager.isInTournament(player)) {
            ci.cancel();
        }
    }

    @Inject(method = "giveExperienceLevels", at = @At("HEAD"), cancellable = true)
    private void duels_ld$freezeLevels(int levels, CallbackInfo ci) {
        if (levels > 0 && (Object) this instanceof ServerPlayer player && DuelManager.isInTournament(player)) {
            ci.cancel();
        }
    }
}
