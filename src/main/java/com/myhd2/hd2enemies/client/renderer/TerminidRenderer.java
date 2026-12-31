package com.myhd2.hd2enemies.client.renderer;

import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.model.GeoModel;
import software.bernie.geckolib.renderer.GeoEntityRenderer;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Shared renderer for every Terminid.
 * <p>
 * Owns exactly three things, because they are true of any creature in the roster:
 * <ul>
 *   <li><b>severed-limb visibility</b> - bones belonging to a destroyed part are skipped;</li>
 *   <li><b>no vanilla red damage flash</b> - on a large, dark, fast creature it reads as a
 *       texture glitch; the hit is communicated by an impact spark at the point of impact
 *       instead, which also says <i>where</i> the shot landed;</li>
 *   <li><b>no vanilla death tip-over</b> - GeckoLib does not extend
 *       {@code LivingEntityRenderer}, so there is no {@code setupRotations} to override, and
 *       its {@code applyRotations} tips the body over as soon as {@code deathTime > 0} -
 *       which is exactly the vanilla death animation that used to hide the death clip.</li>
 * </ul>
 * <p>
 * <b>Severed bones come from the definition, not a hardcoded map.</b> The Warrior's version
 * carried a {@code Map<boneName, BodyPart>}; that is a property of a rig, so it now lives in
 * the species JSON as {@code brokenVisual.hideBones}. A future creature with a different
 * skeleton says what it wants hidden without anyone editing this file.
 * <p>
 * <b>Never {@code GeoBone.setHidden}.</b> The baked model is shared by every entity of the
 * type, so hiding a bone on it hides that bone on all of them. Skipping inside the recursive
 * draw keeps it per-entity, which is the whole reason this override exists.
 */
public abstract class TerminidRenderer<T extends TerminidEntity> extends GeoEntityRenderer<T> {

    /** Entities already reported by the one-shot model diagnostic. */
    private static final Set<String> DIAGNOSED = ConcurrentHashMap.newKeySet();

    /** D16: Distance cull thresholds (squared) for impact decals (48 blocks) and small/medium LOD (40 blocks). */
    private static final double IMPACT_CULL_DIST_SQR = 48.0D * 48.0D;
    private static final double FAR_LOD_DIST_SQR = 40.0D * 40.0D;
    private static final java.util.concurrent.ConcurrentHashMap<String, Boolean> LOD_DETAIL_BONE_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();

    private ImpactLayer impactLayer;
    private boolean farLod;

    private static boolean isFarLodDetailBone(String boneName) {
        Boolean cached = LOD_DETAIL_BONE_CACHE.get(boneName);
        if (cached != null) return cached;
        boolean skip = boneName.contains("mandible") || boneName.contains("jaw")
                || boneName.equals("mouth") || boneName.contains("thumb")
                || boneName.contains("tail_extension") || boneName.contains("collar")
                || boneName.endsWith("_claw_5") || boneName.endsWith("_claw_6");
        LOD_DETAIL_BONE_CACHE.put(boneName, skip);
        return skip;
    }

    @Override
    public void renderCubesOfBone(PoseStack stack, GeoBone bone, VertexConsumer buffer,
                                  int light, int overlay, int colour) {
        super.renderCubesOfBone(stack, bone, buffer, light, overlay, colour);
        if (impactLayer != null && !bone.isHidden() && !bone.getCubes().isEmpty()) {
            impactLayer.capture(stack, bone);
        }
    }

    protected TerminidRenderer(EntityRendererProvider.Context context, GeoModel<T> model) {
        super(context, model);
        // No ground shadow blob - it fought with the silhouette at this size.
        this.shadowRadius = 0.0F;
    }

    /**
     * Applies the species' render scale before every frame.
     * <p>
     * Per-frame rather than in the constructor because the definition is loaded on a resource
     * reload, which happens after renderers are constructed. The value must match the
     * collision box and the hit volumes - the hit resolver divides world offsets by the same
     * number, and the last time those two disagreed every shot resolved to BODY.
     */
    @Override
    public void render(T entity, float entityYaw, float partialTick, PoseStack poseStack,
                       MultiBufferSource bufferSource, int packedLight) {
        ImpactLayer previous = impactLayer;
        boolean previousLod = farLod;
        var camPos = net.minecraft.client.Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
        double camDistSqr = entity.distanceToSqr(camPos);
        boolean isHeavy = entity instanceof com.myhd2.hd2enemies.entity.terminid.BileTitanEntity
                || entity instanceof com.myhd2.hd2enemies.entity.terminid.BehemothChargerEntity;
        farLod = !isHeavy && camDistSqr > FAR_LOD_DIST_SQR;
        impactLayer = !entity.isInvisible() && camDistSqr <= IMPACT_CULL_DIST_SQR
                && entity.impacts().size() != 0 ? new ImpactLayer(entity) : null;
        try {
            renderBody(entity, entityYaw, partialTick, poseStack, bufferSource, packedLight);
            // Changing RenderType during GeckoLib recursion invalidates the active body buffer.
            if (impactLayer != null) impactLayer.draw(bufferSource, packedLight);
        } finally {
            impactLayer = previous;
            farLod = previousLod;
        }
    }

    private void renderBody(T entity, float entityYaw, float partialTick, PoseStack poseStack,
                            MultiBufferSource bufferSource, int packedLight) {
        this.withScale((float) entity.hitTransform().scale());
        diagnoseOnce(entity);
        var surface = com.myhd2.hd2enemies.climb.SurfaceClimb.pose(entity, partialTick);
        if (!surface.active()) {
            super.render(entity, entityYaw, partialTick, poseStack, bufferSource, packedLight);
            return;
        }
        poseStack.pushPose();
        try {
            poseStack.translate(0, surface.centerY(), 0);
            poseStack.mulPose(surface.rotation());
            poseStack.translate(0, -surface.centerY(), 0);
            super.render(entity, entityYaw, partialTick, poseStack, bufferSource, packedLight);
        } finally {
            poseStack.popPose();
        }
    }

    /**
     * Suppresses the vanilla red damage flash - see the class comment.
     */
    @Override
    public int getPackedOverlay(T animatable, float u, float partialTick) {
        return net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY;
    }

    /**
     * Drops the bones of destroyed parts, per entity.
     * <p>
     * The owning part comes from the definition's {@code brokenVisual.hideBones} table; the
     * broken state comes from the synced mask, so this is correct on the client without any
     * server-side part state.
     */
    @Override
    public void renderRecursively(PoseStack poseStack, T animatable, GeoBone bone,
                                  RenderType renderType, MultiBufferSource bufferSource,
                                  VertexConsumer buffer, boolean isReRender, float partialTick,
                                  int packedLight, int packedOverlay, int colour) {
        if (!animatable.definition().rendersBone(bone.getName(), animatable.visualMask())) {
            return;
        }
        if (farLod && isFarLodDetailBone(bone.getName())) {
            return;
        }
        // GeoEntityRenderer applies the sampled pose next. Pre-compose the
        // grip delta here instead of mutating a shared GeckoLib bone.
        if (!farLod && (animatable.surfaceFrame() | animatable.priorSurfaceFrame()) < 0) {
            var contact = com.myhd2.hd2enemies.climb.SurfaceClimb.pose(animatable, partialTick);
            var pose = com.myhd2.hd2enemies.climb.EdgeGrip.adjust(animatable.speciesId().getPath(),
                    bone.getName(), contact, bone.getRotX(), bone.getRotY(), bone.getRotZ(),
                    bone.getPosX(), bone.getPosY(), bone.getPosZ());
            if (pose != null) {
                poseStack.pushPose();
                try {
                    poseStack.translate((bone.getPivotX() - pose.px()) / 16f,
                            (bone.getPivotY() + pose.py()) / 16f, (bone.getPivotZ() + pose.pz()) / 16f);
                    poseStack.mulPose(new org.joml.Quaternionf()
                            .rotationZYX(pose.rz(), pose.ry(), pose.rx())
                            .rotateXYZ(-bone.getRotX(), -bone.getRotY(), -bone.getRotZ()));
                    poseStack.translate((bone.getPosX() - bone.getPivotX()) / 16f,
                            -(bone.getPivotY() + bone.getPosY()) / 16f, -(bone.getPivotZ() + bone.getPosZ()) / 16f);
                    super.renderRecursively(poseStack, animatable, bone, renderType, bufferSource, buffer,
                            isReRender, partialTick, packedLight, packedOverlay, colour);
                } finally {
                    poseStack.popPose();
                }
                return;
            }
        }
        super.renderRecursively(poseStack, animatable, bone, renderType, bufferSource, buffer,
                isReRender, partialTick, packedLight, packedOverlay, colour);
        // THE DRAWN FOOT, IN WORLD COORDINATES (2026-10-19).
        //
        // The user's instrument request: print all FOUR feet (`*_leg4`, the ankle bone of each leg) with
        // the ground block under each, once a second. `ankle` comes from GeoBone.getWorldPosition(), which
        // is GeckoLib's own post-transform origin and has been trustworthy since 2026-10-18.
        //
        // The sole is a mesh vertex 0.73-0.77 blocks below the ankle (data/leg_chain.tsv, `contact_*`),
        // rigid on the tibia. Three facts were measured on 2026-10-20 before this line could be trusted:
        //   * the world matrix is uniformly scaled by 3.0 (its basis columns are (3,3,3)), so a model-space
        //     offset has to be divided by that scale before it is fed in;
        //   * the baked model mirrors X relative to the geo JSON: the JSON's left-front leg4 pivot is
        //     -50.94 px but the client's GeoBone reports +50.9, so contact_x must be negated;
        //   * the matrix origin is the bone's pivot in blocks, so the pivot is subtracted in blocks
        //     (pivot_px / 16).
        // With those three, sole = M * ((mirrorX(contact) - pivot/16) / scale). The old line got all three
        // wrong, which is where the ±19-block "sole" came from.
        if (com.myhd2.hd2core.debug.CombatTrace.combat() && bone.getName().endsWith("_leg4")) {
            long now = System.nanoTime();
            Long last = FOOT_LOG_TIMES.get(bone.getName());
            if (last == null || now - last > 1_000_000_000L) {
                FOOT_LOG_TIMES.put(bone.getName(), now);
                org.joml.Vector3d ankle = bone.getWorldPosition();
                double[] contact = SOLE_IN_MODEL.get(bone.getName());
                if (contact != null) {
                    org.joml.Matrix4f m = bone.getWorldSpaceMatrix();
                    org.joml.Vector3f c0 = new org.joml.Vector3f(m.m00(), m.m01(), m.m02());
                    org.joml.Vector3f c1 = new org.joml.Vector3f(m.m10(), m.m11(), m.m12());
                    org.joml.Vector3f c2 = new org.joml.Vector3f(m.m20(), m.m21(), m.m22());
                    float scale = (c0.length() + c1.length() + c2.length()) / 3.0F;
                    float px = bone.getPivotX() / 16.0F;
                    float py = bone.getPivotY() / 16.0F;
                    float pz = bone.getPivotZ() / 16.0F;
                    org.joml.Vector3f local = new org.joml.Vector3f(
                            (float) -contact[0] - px,
                            (float) contact[1] - py,
                            (float) contact[2] - pz);
                    if (scale > 0.0001F) {
                        local.div(scale);
                    }
                    org.joml.Vector3f sole = new org.joml.Vector3f();
                    m.transformPosition(local, sole);
                    double ground = groundYBelow(animatable, ankle.x, ankle.y, ankle.z);
                    FOOT_LOG.info(String.format(java.util.Locale.ROOT,
                            "[hd2foot] %-13s ankle=(%.3f,%.3f,%.3f) ground=%.3f ankleAbove=%.3f"
                                    + " | sole=(%.3f,%.3f,%.3f) soleAbove=%.3f"
                                    + " | pivot=(%.1f,%.1f,%.1f) scale=%.2f entityY=%.3f",
                            bone.getName(), ankle.x, ankle.y, ankle.z, ground, ankle.y - ground,
                            sole.x, sole.y, sole.z, sole.y - ground,
                            bone.getPivotX(), bone.getPivotY(), bone.getPivotZ(),
                            scale, animatable.getY()));
                }
            }
        }
    }

    /**
     * Top face of the first block with collision under the given point, searched downward from the ankle.
     *
     * <p>Client-side and purely for the log: this is the "block under the foot" half of the instrument.
     */
    private static double groundYBelow(net.minecraft.world.entity.Entity entity,
                                       double x, double y, double z) {
        net.minecraft.core.BlockPos.MutableBlockPos pos = new net.minecraft.core.BlockPos.MutableBlockPos(
                net.minecraft.util.Mth.floor(x), net.minecraft.util.Mth.floor(y), net.minecraft.util.Mth.floor(z));
        for (int i = 0; i < 6; i++) {
            net.minecraft.world.level.block.state.BlockState state = entity.level().getBlockState(pos);
            if (!state.isAir()) {
                net.minecraft.world.phys.shapes.VoxelShape shape =
                        state.getCollisionShape(entity.level(), pos);
                if (!shape.isEmpty()) {
                    return pos.getY() + shape.max(net.minecraft.core.Direction.Axis.Y);
                }
            }
            pos.move(net.minecraft.core.Direction.DOWN);
        }
        return Double.NaN;
    }

    /**
     * The bind sole of each leg, in model blocks, straight out of {@code data/leg_chain.tsv}.
     *
     * <p>Column `contact_x/y/z`. Kept here rather than read from the experiment module because the
     * renderer must not depend on the lab, and because a wrong number here is visible in the log line
     * next to the ankle it belongs to.
     */
    private static final java.util.Map<String, double[]> SOLE_IN_MODEL = java.util.Map.of(
            "l_front_leg4", new double[] {-3.391875, -0.766875, -3.268750},
            "r_front_leg4", new double[] {3.391875, -0.766875, -3.268750},
            "l_back_leg4", new double[] {-3.226875, -0.730000, 3.839375},
            "r_back_leg4", new double[] {3.226875, -0.730000, 3.839375});

    /** Its own logger: HD2Enemies keeps its main one private. */
    private static final org.slf4j.Logger FOOT_LOG =
            org.slf4j.LoggerFactory.getLogger("hd2enemies.mesh");

    /** Per-bone throttle for the drawn-foot sample above (one line per foot per second). */
    private static final java.util.Map<String, Long> FOOT_LOG_TIMES = new ConcurrentHashMap<>();

    /** Keeps the corpse upright while the species' own death clip plays. */
    @Override
    protected float getDeathMaxRotation(T entity) {
        return entity.isDying() ? 0.0F : super.getDeathMaxRotation(entity);
    }

    /**
     * One-shot structural dump per species.
     * <p>
     * Kept from the original Warrior renderer: when a model comes out wrong the useful
     * question is "what did GeckoLib and GeckoMesh actually build", and guessing from
     * symptoms costs far more than one log line.
     */
    private void diagnoseOnce(T entity) {
        String key = entity.speciesId().toString();
        if (!DIAGNOSED.add(key)) {
            return;
        }
        try {
            var model = getGeoModel().getBakedModel(getGeoModel().getModelResource(entity));
            int bones = 0;
            int cubes = 0;
            int hidden = 0;
            java.util.ArrayDeque<GeoBone> queue = new java.util.ArrayDeque<>(model.topLevelBones());
            while (!queue.isEmpty()) {
                GeoBone bone = queue.poll();
                bones++;
                cubes += bone.getCubes().size();
                if (bone.isHidden()) {
                    hidden++;
                }
                queue.addAll(bone.getChildBones());
            }
            HD2Enemies.logger().info(
                    "[HD2Enemies] MODEL DIAG {}: topLevel={} totalBones={} cubes={} hidden={}",
                    key, model.topLevelBones().size(), bones, cubes, hidden);
        } catch (Throwable t) {
            HD2Enemies.logger().error("[HD2Enemies] MODEL DIAG failed for {}", key, t);
        }
    }
}
