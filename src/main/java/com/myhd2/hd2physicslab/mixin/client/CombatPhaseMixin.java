package com.myhd2.hd2physicslab.mixin.client;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.entity.terminid.WarriorEntity;
import com.myhd2.hd2physicslab.B2Phase;
import com.myhd2.hd2physicslab.ClipPhase;
import com.myhd2.hd2physicslab.net.AnimStateClient;
import com.myhd2.hd2physicslab.net.OrdinaryRender;
import com.myhd2.hd2physicslab.net.M55FrameCapture;
import com.myhd2.hd2physicslab.net.M55PoseFrame;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Slice;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import software.bernie.geckolib.animation.AnimationState;
import software.bernie.geckolib.animatable.GeoAnimatable;
import software.bernie.geckolib.animation.Animation;
import software.bernie.geckolib.animation.AnimationController;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.animation.state.BoneSnapshot;
import software.bernie.geckolib.model.GeoModel;
import java.util.Map;
@Mixin(value = AnimationController.class, remap = false)
public abstract class CombatPhaseMixin {
    @Shadow
    @Final
    protected GeoAnimatable animatable;
    @Unique
    private float hd2lab$partialTick;
    @Inject(method = "process", at = @At("HEAD"), remap = false)
    private void hd2lab$rememberPartialTick(GeoModel<?> model, AnimationState<?> state,
            Map<String, GeoBone> bones, Map<String, BoneSnapshot> snapshots,
            double seekTime, boolean crashWhenCantFindBone, CallbackInfo ci) {
        hd2lab$partialTick = state.getPartialTick();
    }
    @ModifyVariable(method = "processCurrentAnimation(DDZ)V", index = 1, argsOnly = true,
            slice = @Slice(from = @At(value = "INVOKE", target = "Ljava/util/Queue;poll()Ljava/lang/Object;", ordinal = 0),
                    to = @At(value = "INVOKE", target = "Lsoftware/bernie/geckolib/loading/math/MathParser;"
                            + "setVariable(Ljava/lang/String;Ljava/util/function/DoubleSupplier;)V")),
            at = @At(value = "LOAD", ordinal = 0), require = 1, allow = 1, remap = false)
    private double hd2lab$sampleClip(double localPhase) {
        double effective = hd2lab$lockedPhase(localPhase);
        if (animatable instanceof TerminidEntity entity) {
            AnimationController<?> controller = (AnimationController<?>) (Object) this;
            var current = controller.getCurrentAnimation();
            if (entity instanceof WarriorEntity && entity.isDying() && "damage".equals(controller.getName())
                    && controller.getAnimationState() == AnimationController.State.PAUSED && current != null
                    && current.loopType() == Animation.LoopType.HOLD_ON_LAST_FRAME
                    && M55PoseFrame.isDeathClip(current.animation().name())) {
                effective = current.animation().length();
            }
            M55FrameCapture.stage(entity, controller, effective);
        }
        return effective;
    }
    @Unique
    private double hd2lab$lockedPhase(double localPhase) {
        try {
            AnimationController<?> self = (AnimationController<?>) (Object) this;
            if (animatable instanceof TerminidEntity titan && "action".equals(self.getName())
                    && self.getCurrentAnimation() != null && self.getAnimationState() == AnimationController.State.RUNNING) {
                var anim = self.getCurrentAnimation().animation();
                double spray = OrdinaryRender.bilePhase(titan, anim.name(), hd2lab$partialTick, anim.length());
                return Double.isFinite(spray) ? spray : localPhase;
            }
            if (!"locomotion".equals(self.getName()) || !(animatable instanceof TerminidEntity entity)
                    || self.getCurrentAnimation() == null) {
                return localPhase;
            }
            var animation = self.getCurrentAnimation().animation();
            String actual = animation.name();
            long tick = entity.level().getGameTime();
            String species = entity.definition().speciesId().getPath();
            var clock = AnimStateClient.clockFor(entity.getId());
            if (clock == null || clock.forced()) return localPhase;
            if (OrdinaryRender.applies(entity) && com.myhd2.hd2physicslab.NativeAction.first(clock.clip()) != null) {
                if (self.getAnimationState() != AnimationController.State.RUNNING) return localPhase;
                double phase = OrdinaryRender.finitePhase(entity, clock, actual, hd2lab$partialTick, animation.length());
                return Double.isFinite(phase) ? phase : localPhase;
            }
            if (!actual.equals(clock.clip())) {
                return localPhase;
            }
            double len = animation.length();
            boolean supported = ClipPhase.supports(species, actual, false, len);
            double expected = supported
                    ? ClipPhase.sampleForClip(species, actual, clock.startTick(), tick, hd2lab$partialTick, len)
                    : hd2lab$probePhase(entity, species, actual, clock.startTick(), tick, len);
            double effective = Double.isFinite(expected) ? expected : localPhase;
            return effective;
        } catch (Throwable ignored) {
            return localPhase;
        }
    }
    @Unique
    private double hd2lab$probePhase(TerminidEntity entity, String species, String clip,
                                     long start, long tick, double length) {
        if (OrdinaryRender.applies(entity)) {
            return OrdinaryRender.phase(entity, clip, start, tick, hd2lab$partialTick, length);
        }
        return Double.NaN;
    }
}
