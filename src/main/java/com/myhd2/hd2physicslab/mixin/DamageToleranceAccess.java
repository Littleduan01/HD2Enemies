package com.myhd2.hd2physicslab.mixin;
import com.myhd2.hd2enemies.combat.TerminidGunDamageHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
@Mixin(value = TerminidGunDamageHandler.class, remap = false)
public interface DamageToleranceAccess {
    @Accessor("MISS_TOLERANCE")
    static double hd2lab$missTolerance() {
        throw new AssertionError("DamageToleranceAccess not applied");
    }
}
