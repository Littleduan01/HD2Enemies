package com.myhd2.hd2physicslab.mixin;
import com.myhd2.hd2physicslab.StaticMeshShots;
import com.tacz.guns.item.ModernKineticGunScriptAPI;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
@Mixin(value = ModernKineticGunScriptAPI.class, remap = false)
public abstract class StaticMeshBulletSpawnMixin {
    @ModifyArg(
            method = "lambda$shootOnce$2(ZLcom/tacz/guns/resource/pojo/data/gun/GunData;I"
                    + "Lcom/tacz/guns/resource/pojo/data/gun/BulletData;"
                    + "Lcom/tacz/guns/api/entity/IGunOperator;FFFIZ)Z",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;"
                    + "addFreshEntity(Lnet/minecraft/world/entity/Entity;)Z"),
            index = 0, require = 1, allow = 1)
    private Entity hd2lab$bindStaticMeshProjectile(Entity bullet) {
        return StaticMeshShots.bind(bullet);
    }
}
