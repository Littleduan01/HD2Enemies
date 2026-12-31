package com.myhd2.hd2enemies.client.renderer;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.myhd2.hd2enemies.client.bile.BileAcidClientTracker;
import com.myhd2.hd2enemies.client.model.BileTitanModel;
import com.myhd2.hd2enemies.client.bile.BileNozzle;
import com.myhd2.hd2enemies.entity.terminid.BileTitanEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import software.bernie.geckolib.cache.object.GeoBone;

/**
 * Sample fire on the visible carapace and capture the live {@code jaw_upper} oral-cavity matrix
 * after the live GeckoLib/pose is applied.
 */
public class BileTitanRenderer extends TerminidRenderer<BileTitanEntity> {

    private static final String MOUTH_BONE = "jaw_upper";

    private TitanFlames burning;
    private Matrix4f mouthRoot;
    private Vec3 renderOrigin;

    public BileTitanRenderer(EntityRendererProvider.Context context) {
        super(context, new BileTitanModel());
    }

    @Override
    public void render(BileTitanEntity titan, float yaw, float partial, PoseStack stack,
                       MultiBufferSource buffers, int light) {
        TitanFlames previous = burning;
        Matrix4f previousRoot = mouthRoot;
        Vec3 previousOrigin = renderOrigin;
        mouthRoot = BileAcidClientTracker.isTracking(titan.getId()) ? new Matrix4f(stack.last().pose()).invert() : null;
        if (mouthRoot != null) {
            renderOrigin = new Vec3(Mth.lerp(partial, titan.xOld, titan.getX()),
                    Mth.lerp(partial, titan.yOld, titan.getY()), Mth.lerp(partial, titan.zOld, titan.getZ()));
        }
        burning = null;
        try {
            if (titan.isOnFire() && !titan.isInvisible() && !Minecraft.getInstance().isPaused()
                    && titan.takeBodyFire() && Minecraft.getInstance().gameRenderer
                    .getMainCamera().getPosition().distanceToSqr(titan.position()) <= 48 * 48) {
                burning = new TitanFlames(titan, partial, stack);
            }
            super.render(titan, yaw, partial, stack, buffers, light);
        } finally {
            burning = previous;
            mouthRoot = previousRoot;
            renderOrigin = previousOrigin;
        }
    }

    @Override
    public void renderCubesOfBone(PoseStack stack, GeoBone bone, VertexConsumer vertices,
                                  int light, int overlay, int colour) {
        super.renderCubesOfBone(stack, bone, vertices, light, overlay, colour);
        if (burning != null && !bone.isHidden() && !bone.getCubes().isEmpty()) {
            burning.sample(getAnimatable(), stack, bone);
        }
        // The parent jaw_upper has no cubes. Its draw stack already contains the full
        // hierarchy, including the transition out of gait, recoil and the render scale.
        if (mouthRoot != null && MOUTH_BONE.equals(bone.getName())) {
            var nozzle = BileNozzle.sample(mouthRoot, stack.last().pose(), renderOrigin);
            if (nozzle != null) {
                BileAcidClientTracker.updateMouthBone(getAnimatable().getId(), nozzle.position(), nozzle.forward());
            }
            mouthRoot = null;
        }
    }
}
