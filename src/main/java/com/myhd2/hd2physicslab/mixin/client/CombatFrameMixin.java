package com.myhd2.hd2physicslab.mixin.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.entity.terminid.WarriorEntity;
import com.myhd2.hd2physicslab.net.ClientFrameCache;
import com.myhd2.hd2physicslab.net.M55FrameCapture;
import com.myhd2.hd2physicslab.net.OrdinaryRender;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Pose;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.renderer.GeoEntityRenderer;

@Mixin(value = GeoEntityRenderer.class, remap = false)
public abstract class CombatFrameMixin {
    @Unique
    private float hd2lab$renderYaw;
    @Unique
    private boolean hd2lab$captureActive;
    private static final double CAPTURE_RANGE_SQR = 64.0D * 64.0D;
    private static long diagnoseCount;

    @Inject(method = "render", at = @At("HEAD"), remap = false)
    private void hd2lab$beginFrame(Entity animatable, float entityYaw, float partialTick,
            PoseStack poseStack, MultiBufferSource bufferSource, int packedLight, CallbackInfo ci) {
        hd2lab$renderYaw = Float.NaN;
        hd2lab$captureActive = false;
        if (animatable instanceof TerminidEntity entity) {
            // D16: Skip frame capture for corpses that cannot be mesh-shot or entities beyond 64-block shot range.
            if (entity.isDying() && !(entity instanceof WarriorEntity) && !OrdinaryRender.applies(entity)) {
                return;
            }
            var camPos = net.minecraft.client.Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
            if (entity.distanceToSqr(camPos) > CAPTURE_RANGE_SQR) {
                return;
            }
            hd2lab$captureActive = true;
            OrdinaryRender.begin();
            M55FrameCapture.begin(entity);
        }
    }

    @Inject(method = "applyRotations(Lnet/minecraft/world/entity/Entity;Lcom/mojang/blaze3d/vertex/PoseStack;FFFF)V",
            at = @At("HEAD"), require = 1, allow = 1, remap = false)
    private void hd2lab$recordRenderTransform(Entity animatable, PoseStack poseStack, float age,
            float bodyYaw, float partial, float scale, CallbackInfo ci) {
        if (!hd2lab$captureActive) return;
        if (animatable instanceof TerminidEntity entity
                && ((entity.isAlive() && entity.deathTime == 0)
                        || ((entity instanceof WarriorEntity || OrdinaryRender.applies(entity))
                            && entity.isDying()))
                && !entity.isPassenger() && !entity.hasPose(Pose.SLEEPING) && !entity.isAutoSpinAttack()
                && !entity.isFullyFrozen()
                && !net.minecraft.client.renderer.entity.LivingEntityRenderer.isEntityUpsideDown(entity)) {
            hd2lab$renderYaw = 180.0F - bodyYaw;
        }
    }

    @Redirect(method = "renderRecursively(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/world/entity/Entity;Lsoftware/bernie/geckolib/cache/object/GeoBone;Lnet/minecraft/client/renderer/RenderType;Lnet/minecraft/client/renderer/MultiBufferSource;Lcom/mojang/blaze3d/vertex/VertexConsumer;ZFIII)V",
            at = @At(value = "INVOKE",
            target = "Lsoftware/bernie/geckolib/cache/object/GeoBone;isTrackingMatrices()Z"), remap = false)
    private boolean hd2lab$trackSample(GeoBone renderedBone, PoseStack poseStack, Entity animatable,
            GeoBone bone, RenderType renderType, MultiBufferSource bufferSource, VertexConsumer buffer,
            boolean isReRender, float partialTick, int packedLight, int packedOverlay, int colour) {
        if (hd2lab$captureActive && !isReRender && animatable instanceof TerminidEntity entity) {
            M55FrameCapture.bone(entity, renderedBone);
        }
        return renderedBone.isTrackingMatrices();
    }

    @Inject(method = "render", at = @At("RETURN"), remap = false)
    private void hd2lab$dumpWorldPose(Entity animatable, float entityYaw, float partialTick,
                                      PoseStack poseStack, MultiBufferSource bufferSource,
                                      int packedLight, CallbackInfo ci) {
        if (!hd2lab$captureActive) return;
        try {
            if (animatable instanceof TerminidEntity entity && entity.level().isClientSide()) {
                var statePose = M55FrameCapture.end(entity);
                float yaw = statePose != null || (entity.isAlive() && entity.deathTime == 0)
                        ? hd2lab$renderYaw : Float.NaN;
                ClientFrameCache.note(entity, yaw, partialTick, statePose);
            }
        } catch (Throwable t) {
            if (++diagnoseCount <= 3 || diagnoseCount % 1000 == 0) {
                org.slf4j.LoggerFactory.getLogger("hd2physicslab/shootdiag").error(
                        "[hd2meshhit-diag] dumpWorldPose threw (count={}): {}", diagnoseCount, t);
            }
        }
    }
}
