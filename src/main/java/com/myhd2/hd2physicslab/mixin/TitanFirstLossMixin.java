package com.myhd2.hd2physicslab.mixin;
import com.myhd2.hd2enemies.data.TerminidPartDefinition;
import com.myhd2.hd2enemies.entity.terminid.BileTitanEntity;
import com.myhd2.hd2physicslab.CombatGait;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(value = BileTitanEntity.class, remap = false)
public abstract class TitanFirstLossMixin {
    @Inject(method = "onPartBroken", at = @At(value = "INVOKE",
            target = "Lcom/myhd2/hd2enemies/entity/terminid/BileTitanEntity;brokenLegCount()I"),
            cancellable = true, require = 1, remap = false)
    private void hd2lab$firstLeg(TerminidPartDefinition part, CallbackInfo ci) {
        if (CombatGait.firstLoss((BileTitanEntity) (Object) this)) ci.cancel();
    }
}
