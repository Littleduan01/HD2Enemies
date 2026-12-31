package com.myhd2.hd2physicslab.mixin;

import com.myhd2.hd2enemies.combat.TerminidDamageContext;
import com.myhd2.hd2enemies.combat.TerminidGunDamageHandler;
import com.myhd2.hd2enemies.combat.TerminidHitResolver;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.entity.TerminidPartEntity;
import com.myhd2.hd2physicslab.DownedBoxes;
import com.myhd2.hd2physicslab.MovingMeshImpact;
import com.tacz.guns.api.event.common.EntityHurtByGunEvent;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(value = TerminidGunDamageHandler.class, remap = false)
public abstract class MovingMeshDamageMixin {
    @Redirect(method = "onGunHurtPre", at = @At(value = "INVOKE",
            target = "Lcom/myhd2/hd2enemies/entity/TerminidEntity;resolveHit("
                    + "Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;)"
                    + "Lcom/myhd2/hd2enemies/combat/TerminidHitResolver$PartHitResult;"), require = 1, allow = 1)
    private static TerminidHitResolver.PartHitResult hd2lab$useMovingMeshPart(TerminidEntity target,
            Vec3 origin, Vec3 hitPosition, Vec3 direction, EntityHurtByGunEvent.Pre event) {
        var meshHit = MovingMeshImpact.consume(target, event.getBullet(), event.getHitLocation());
        if (meshHit == null && event.getHurtEntity() instanceof TerminidPartEntity part
                && part.getParent() == target && DownedBoxes.active(target)
                && hitPosition != null && part.getBoundingBox().inflate(0.20).contains(hitPosition)) {
            return new TerminidHitResolver.PartHitResult(part.part(), target.worldToLocal(hitPosition),
                    TerminidDamageContext.Precision.RAY, 0.0, true);
        }
        return meshHit == null ? target.resolveHit(origin, hitPosition, direction) : meshHit;
    }
}
