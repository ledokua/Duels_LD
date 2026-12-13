package net.ledok.duels_ld.mixin;

import net.ledok.duels_ld.manager.DuelManager;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** Tournament damage multiplier: damage between the two fighters of a tournament match is scaled. */
@Mixin(LivingEntity.class)
public class LivingEntityDamageMixin {

    @ModifyVariable(method = "hurt", at = @At("HEAD"), argsOnly = true)
    private float duels_ld$tournamentDamage(float amount, DamageSource source) {
        if (amount <= 0f || !((Object) this instanceof net.minecraft.server.level.ServerPlayer target)) {
            return amount;
        }
        return amount * DuelManager.damageFactor(target, source);
    }
}
