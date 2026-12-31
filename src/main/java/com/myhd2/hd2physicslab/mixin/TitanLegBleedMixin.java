package com.myhd2.hd2physicslab.mixin;
import com.myhd2.hd2enemies.data.TerminidPartDefinition;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2physicslab.CombatGait;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
@Mixin(value = TerminidEntity.class, remap = false)
public abstract class TitanLegBleedMixin {
    @Redirect(method = "onPartBroken", at = @At(value = "INVOKE",
            target = "Lcom/myhd2/hd2enemies/entity/TerminidEntity;beginBleeding()V"), require = 1, remap = false)
    private void hd2lab$legBleed(TerminidEntity actor, TerminidPartDefinition part) {
        if (CombatGait.firstLoss(actor) && part.id().startsWith("leg_") && part.id().endsWith("_3_flesh")) return;
        actor.beginBleeding();
    }
}
