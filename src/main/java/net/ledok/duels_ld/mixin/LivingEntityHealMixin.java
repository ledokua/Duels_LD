package net.ledok.duels_ld.mixin;

import net.ledok.duels_ld.manager.DuelManager;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** Tournament overtime: healing is reduced ({@code overtimeHealing}, default 0.5) for both fighters. */
@Mixin(LivingEntity.class)
public class LivingEntityHealMixin {

    @ModifyVariable(method = "heal", at = @At("HEAD"), argsOnly = true)
    private float duels_ld$overtimeHealing(float amount) {
        if (amount <= 0f || ((Object) this instanceof net.minecraft.world.entity.player.Player) == false) {
            return amount;
        }
        return amount * DuelManager.healingFactor((LivingEntity) (Object) this);
    }
}
