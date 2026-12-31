package com.myhd2.hd2physicslab.mixin;

import com.myhd2.hd2enemies.combat.TerminidDamageContext;
import com.myhd2.hd2enemies.combat.TerminidDamagePipeline;
import com.myhd2.hd2enemies.data.TerminidPartDefinition;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2physicslab.LabReactions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** The original call owns damage thresholds, break suppression, cooldown and spray interruption. */
@Mixin(value = TerminidDamagePipeline.class, remap = false)
public abstract class ReactionDamageMixin {
    @Redirect(method = "apply(Lcom/myhd2/hd2enemies/entity/TerminidEntity;Lcom/myhd2/hd2enemies/data/TerminidPartDefinition;Lcom/myhd2/hd2enemies/combat/TerminidDamageContext;Ljava/lang/String;)Lcom/myhd2/hd2enemies/combat/TerminidDamagePipeline$HitResult;", at = @At(value = "INVOKE",
            target = "Lcom/myhd2/hd2enemies/entity/TerminidEntity;tryStaggerIfHit(F)Z"),
            require = 1, allow = 1, remap = false)
    private static boolean hd2lab$afterHit(TerminidEntity target, float damage, TerminidEntity victim,
                                           TerminidPartDefinition part, TerminidDamageContext context,
                                           String meshBone) {
        boolean accepted = target.tryStaggerIfHit(damage);
        if (accepted) LabReactions.hit(target, context);
        return accepted;
    }
}
