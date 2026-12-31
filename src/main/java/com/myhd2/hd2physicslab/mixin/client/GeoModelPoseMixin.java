package com.myhd2.hd2physicslab.mixin.client;

import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.entity.terminid.HiveGuardEntity;
import com.myhd2.hd2physicslab.LabPose;
import com.myhd2.hd2physicslab.M55Pose;
import com.myhd2.hd2physicslab.TitanHandoff;
import com.myhd2.hd2physicslab.net.GuardRender;
import com.myhd2.hd2physicslab.net.M55FrameCapture;
import com.myhd2.hd2physicslab.net.OrdinaryRender;
import hd2lab.gait.LegChain;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import software.bernie.geckolib.animatable.GeoAnimatable;
import software.bernie.geckolib.animation.AnimationState;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.model.GeoModel;

import java.util.HashSet;
import java.util.Set;

@Mixin(value = GeoModel.class, remap = false)
public abstract class GeoModelPoseMixin {
    @Unique
    private static final Logger HD2LAB_LOG = LoggerFactory.getLogger("hd2physicslab/pose");
    @Unique
    private static final Set<String> HD2LAB_REPORTED = new HashSet<>();

    @Inject(method = "setCustomAnimations", at = @At("RETURN"), remap = false)
    private void hd2lab$applyGaitPose(GeoAnimatable animatable, long instanceId,
                                      AnimationState<?> animationState, CallbackInfo ci) {
        if (!(animatable instanceof TerminidEntity titan)) return;
        CompoundTag pose = titan.getEntityData().get(LabPose.POSE);
        GeoModel<?> model = (GeoModel<?>) (Object) this;
        if (OrdinaryRender.reaction(titan, animationState.getPartialTick(),
                model.getAnimationProcessor().getRegisteredBones())) {
            return;
        }
        if (titan instanceof com.myhd2.hd2enemies.entity.terminid.BileTitanEntity bile
                && bile.hasAttackPose() && !titan.isDying() && titan.debugClip().isEmpty()
                && (pose.isEmpty() || (pose.getBoolean("visibilityOnly") && !pose.contains("handoff")))) {
            double time = OrdinaryRender.renderedTime(titan, titan.level().getGameTime(), animationState.getPartialTick());
            for (var entry : bile.attackPose().sample(time).entrySet()) {
                hd2lab$applyBone(model, entry.getKey(), entry.getValue());
            }
        }
        if (titan instanceof HiveGuardEntity guard && pose != null && pose.isEmpty()) {
            GuardRender.apply(guard, animationState.getPartialTick(),
                    model.getAnimationProcessor().getRegisteredBones());
            return;
        }
        if (pose == null || pose.isEmpty() || pose.getBoolean("titanTripod")
                || (pose.getBoolean("visibilityOnly") && !pose.contains("handoff", Tag.TAG_INT))) {
            return;
        }
        double posePitchDeg = pose.getFloat("pitch");
        boolean pitchEnabled = true;
        if (pose.contains("handoff", Tag.TAG_INT)) {
            float weight = TitanHandoff.weight(pose, titan.level().getGameTime(), animationState.getPartialTick());
            var gaitRoot = M55Pose.root(pose, posePitchDeg, pitchEnabled);
            if (pose.contains("impactLean", Tag.TAG_COMPOUND)) {
                var lean = pose.getCompound("impactLean");
                var tilt = M55Pose.root(lean, lean.getFloat("pitch"), pitchEnabled);
                hd2lab$applyBone(model, "boss", TitanHandoff.leanRoot(gaitRoot, tilt, weight));
            } else if (pose.getBoolean("afterLean")) {
                hd2lab$applyBone(model, "boss", TitanHandoff.mix(M55Pose.FROZEN, gaitRoot, weight));
            } else {
                hd2lab$mixBone(model, "boss", gaitRoot, weight);
            }
            for (String key : hd2lab.creature.SnapshotLegOrder.BONE_KEYS) {
                if (!pose.contains(key + "hx")) continue;
                String prefix = LegChain.bonePrefixFor(key);
                hd2lab$mixBone(model, prefix + "_leg1", M55Pose.joint(pose, key + "h"), weight);
                hd2lab$mixBone(model, prefix + "_leg2", M55Pose.joint(pose, key + "m"), weight);
                hd2lab$mixBone(model, prefix + "_leg3", M55Pose.joint(pose, key + "t"), weight);
                hd2lab$mixBone(model, prefix + "_leg4", M55Pose.FROZEN, weight);
            }
            M55FrameCapture.tag(titan, pose.getLong("tick"), pitchEnabled);
            return;
        }
        hd2lab$applyBone(model, "boss", M55Pose.root(pose, posePitchDeg, pitchEnabled));
        if (pose.contains("tick", Tag.TAG_LONG)) {
            M55FrameCapture.tag(titan, pose.getLong("tick"), pitchEnabled);
        }
        for (String key : hd2lab.creature.SnapshotLegOrder.BONE_KEYS) {
            if (!pose.contains(key + "hx")) continue;
            String prefix = LegChain.bonePrefixFor(key);
            setBone(model, prefix + "_leg1", pose, key + "h");
            if (pose.contains(key + "mx")) setBone(model, prefix + "_leg2", pose, key + "m");
            else freeze(model, prefix + "_leg2");
            setBone(model, prefix + "_leg3", pose, key + "t");
            freeze(model, prefix + "_leg4");
        }
    }

    @Unique
    private void setBone(GeoModel<?> model, String name, CompoundTag pose, String prefix) {
        hd2lab$applyBone(model, name, M55Pose.joint(pose, prefix));
    }

    @Unique
    private void freeze(GeoModel<?> model, String name) {
        hd2lab$applyBone(model, name, M55Pose.FROZEN);
    }

    @Unique
    private void hd2lab$mixBone(GeoModel<?> model, String name, M55Pose.Channels target, float weight) {
        GeoBone bone = model.getBone(name).orElse(null);
        if (bone == null) return;
        var current = new M55Pose.Channels(bone.getRotX(), bone.getRotY(), bone.getRotZ(),
                bone.getPosX(), bone.getPosY(), bone.getPosZ());
        hd2lab$applyBone(model, name, TitanHandoff.mix(current, target, weight));
    }

    @Unique
    private void hd2lab$applyBone(GeoModel<?> model, String name, M55Pose.Channels channels) {
        GeoBone bone = model.getBone(name).orElse(null);
        if (bone == null) {
            warnOnce(name);
            return;
        }
        bone.setRotX(channels.rx());
        bone.setRotY(channels.ry());
        bone.setRotZ(channels.rz());
        bone.setPosX(channels.px());
        bone.setPosY(channels.py());
        bone.setPosZ(channels.pz());
    }

    @Unique
    private static void warnOnce(String name) {
        if (HD2LAB_REPORTED.add(name)) {
            HD2LAB_LOG.warn("[hd2physicslab] gait pose: no bone named {} in this model - that leg stays on the animation clip", name);
        }
    }
}
