package com.myhd2.hd2physicslab.mixin;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.myhd2.hd2physicslab.MultipartHits;
import com.myhd2.hd2physicslab.OrdinaryFallback;
import com.myhd2.hd2physicslab.StaticMeshShots;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.tacz.guns.entity.EntityKineticBullet;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import com.myhd2.hd2physicslab.MeshHit;
import com.tacz.guns.util.EntityUtil;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import java.util.Optional;
import java.util.List;
import java.util.function.Predicate;
@Mixin(value = EntityUtil.class, remap = false)
public abstract class StaticMeshCandidatesMixin {
    @ModifyReturnValue(method = "findEntitiesOnPath(Lnet/minecraft/world/entity/projectile/Projectile;"
            + "Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;)Ljava/util/List;",
            at = @At("RETURN"), require = 1, allow = 1)
    private static List<EntityKineticBullet.EntityResult> hd2lab$oneHitPerParent(
            List<EntityKineticBullet.EntityResult> hits, Projectile projectile, Vec3 start, Vec3 end) {
        return projectile instanceof StaticMeshShots.ProjectileFrame && !projectile.level().isClientSide()
                ? MultipartHits.closest(hits, start) : hits;
    }
    @Inject(method = "getHitResult", at = @At("HEAD"), cancellable = true, require = 1)
    private static void hd2lab$ordinaryResult(Projectile projectile, Entity entity, Vec3 start, Vec3 end,
            CallbackInfoReturnable<EntityKineticBullet.EntityResult> result) {
        if (!(projectile instanceof StaticMeshShots.ProjectileFrame carrier)) return;
        if (!projectile.level().isClientSide()) {
            var parent = MultipartHits.parentId(entity);
            if (parent != null && carrier.hd2lab$contacted(parent)) {
                result.setReturnValue(null);
                return;
            }
        }
        if (MeshHit.enabled() && entity instanceof TerminidEntity) {
            Vec3 point = carrier.hd2lab$takeOrdinaryPoint(entity.getUUID(), start, end);
            if (point != null) result.setReturnValue(new EntityKineticBullet.EntityResult(entity, point, false));
        }
    }
    @Redirect(method = "getHitResult", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/phys/AABB;clip(Lnet/minecraft/world/phys/Vec3;"
                    + "Lnet/minecraft/world/phys/Vec3;)Ljava/util/Optional;"), require = 1, allow = 1)
    private static Optional<Vec3> hd2lab$checkedBox(AABB box, Vec3 from, Vec3 to, Projectile projectile,
                                                   Entity entity, Vec3 start, Vec3 end) {
        Optional<Vec3> result = box.clip(from, to);
        if (result.isPresent() && OrdinaryFallback.reject(projectile, entity, result.get())) return Optional.empty();
        return result;
    }
    @Redirect(
            method = {
                    "findEntityOnPath(Lnet/minecraft/world/entity/projectile/Projectile;"
                            + "Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;)"
                            + "Lcom/tacz/guns/entity/EntityKineticBullet$EntityResult;",
                    "findEntitiesOnPath(Lnet/minecraft/world/entity/projectile/Projectile;"
                            + "Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;)Ljava/util/List;"
            },
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;"
                    + "getEntities(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;"
                    + "Ljava/util/function/Predicate;)Ljava/util/List;"),
            require = 2, allow = 2)
    private static List<Entity> hd2lab$meshCandidates(Level level, Entity excluded, AABB bounds,
            Predicate<? super Entity> predicate, Projectile projectile, Vec3 start, Vec3 end) {
        List<Entity> candidates = level.getEntities(excluded, bounds, predicate);
        return level.isClientSide() ? candidates : MeshHit.staticCandidates(candidates, projectile, start, end);
    }
}
