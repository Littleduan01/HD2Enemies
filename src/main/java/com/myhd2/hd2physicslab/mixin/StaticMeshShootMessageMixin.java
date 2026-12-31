package com.myhd2.hd2physicslab.mixin;
import com.myhd2.hd2physicslab.StaticMeshShots;
import com.tacz.guns.api.entity.IGunOperator;
import com.tacz.guns.api.entity.ShootResult;
import com.tacz.guns.network.message.ClientMessagePlayerShoot;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import java.util.function.Supplier;
@Mixin(value = ClientMessagePlayerShoot.class, remap = false)
public abstract class StaticMeshShootMessageMixin {
    @Redirect(
            method = "lambda$handle$6(Lnet/neoforged/neoforge/network/handling/IPayloadContext;"
                    + "Lcom/tacz/guns/network/message/ClientMessagePlayerShoot;)V",
            at = @At(value = "INVOKE", target = "Lcom/tacz/guns/api/entity/IGunOperator;"
                    + "shoot(Ljava/util/function/Supplier;Ljava/util/function/Supplier;JF)"
                    + "Lcom/tacz/guns/api/entity/ShootResult;"),
            require = 1, allow = 1)
    private static ShootResult hd2lab$shootWithStaticFrame(IGunOperator operator, Supplier<Float> pitch,
            Supplier<Float> yaw, long timestamp, float chargeProgress) {
        if (operator instanceof ServerPlayer player) {
            return StaticMeshShots.shoot(player, operator, timestamp,
                    () -> operator.shoot(pitch, yaw, timestamp, chargeProgress));
        }
        return operator.shoot(pitch, yaw, timestamp, chargeProgress);
    }
}
