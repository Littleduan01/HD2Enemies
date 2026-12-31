package com.myhd2.hd2physicslab.net;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.entity.terminid.BileTitanEntity;
import com.myhd2.hd2enemies.entity.terminid.WarriorEntity;
import com.myhd2.hd2physicslab.LabPose;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import software.bernie.geckolib.animation.Animation;
import software.bernie.geckolib.animation.AnimationController;
import software.bernie.geckolib.cache.object.GeoBone;
import java.util.HashMap;
import java.util.Map;
@OnlyIn(Dist.CLIENT)
public final class M55FrameCapture {
    private static final Map<Integer, Sample> SAMPLES = new HashMap<>();
    private static final Map<Integer, Long> RESET_THROUGH = new HashMap<>();
    private static long frameTick = Long.MIN_VALUE;
    private record Stage(String controller, String clip, double phase) {}
    private static final class Sample {
        Stage first;
        Stage second;
        long poseTick = -1;
        boolean pitchEnabled;
        boolean drewStateBones;
        boolean invalid;
        boolean matches(String controller, String clip) {
            return matches(first, controller, clip) || matches(second, controller, clip);
        }
        private static boolean matches(Stage stage, String controller, String clip) {
            return stage != null && stage.controller().equals(controller) && stage.clip().equals(clip);
        }
    }
    private M55FrameCapture() {}
    private static boolean collectsFixture(TerminidEntity entity) {
        return OrdinaryRender.applies(entity);
    }
    public static void begin(TerminidEntity entity) {
        if (!(entity instanceof WarriorEntity) && !(entity instanceof BileTitanEntity)
                && !collectsFixture(entity)) {
            return;
        }
        long tick = entity.level().getGameTime();
        if (tick != frameTick) {
            SAMPLES.clear();
            frameTick = tick;
        }
        SAMPLES.put(entity.getId(), new Sample());
    }
    public static void stage(TerminidEntity entity, AnimationController<?> controller, double phase) {
        Sample sample = SAMPLES.get(entity.getId());
        if (sample == null || controller.getCurrentAnimation() == null) {
            return;
        }
        var animation = controller.getCurrentAnimation().animation();
        if (entity.isDying() && "damage".equals(controller.getName())
                && controller.getAnimationState() == AnimationController.State.PAUSED
                && controller.getCurrentAnimation().loopType() == Animation.LoopType.HOLD_ON_LAST_FRAME
                && collectsFixture(entity) && Double.isFinite(phase)
                && phase >= animation.length()) phase = animation.length();
        if (!M55PoseFrame.validClip(animation.name()) || !M55PoseFrame.validPhase(phase)
                || phase > animation.length() || sample.second != null) {
            sample.invalid = true;
            return;
        }
        Stage stage = new Stage(controller.getName(), animation.name(), phase);
        if (sample.first == null) {
            sample.first = stage;
        } else {
            sample.second = stage;
        }
    }
    public static void tag(TerminidEntity entity, long poseTick, boolean pitchEnabled) {
        Sample sample = SAMPLES.get(entity.getId());
        if (sample != null && entity instanceof BileTitanEntity) {
            sample.poseTick = poseTick;
            sample.pitchEnabled = pitchEnabled;
        }
    }
    public static void bone(TerminidEntity entity, GeoBone bone) {
        Sample sample = SAMPLES.get(entity.getId());
        if (sample == null || (sample.poseTick < 0 && !entity.isDying()
                && (sample.second == null || !damageClip(entity, sample.second.clip(), false)))) {
            return;
        }
        sample.drewStateBones = true;
        if (!(Math.abs(bone.getScaleX() - 1) <= 1e-6 && Math.abs(bone.getScaleY() - 1) <= 1e-6
                && Math.abs(bone.getScaleZ() - 1) <= 1e-6)) {
            sample.invalid = true;
        }
    }
    private static boolean damageClip(TerminidEntity entity, String clip, boolean dying) {
        if (entity instanceof WarriorEntity) {
            return dying ? M55PoseFrame.isDeathClip(clip) : M55PoseFrame.isStaggerClip(clip);
        }
        if (!collectsFixture(entity)) return false;
        var fixture = DamageClips.of(entity.speciesId().getPath());
        return fixture != null && (dying ? fixture.death() : fixture.stagger()).equals(clip);
    }
    public static M55PoseFrame end(TerminidEntity entity) {
        int id = entity.getId();
        Sample sample = SAMPLES.remove(id);
        if (sample == null) {
            return null;
        }
        int active = 0;
        boolean allStagesDrawn = true;
        boolean foreignPose = !entity.getEntityData().get(LabPose.POSE).isEmpty() && sample.poseTick < 0;
        var manager = entity.getAnimatableInstanceCache().getManagerForId(id);
        for (var controller : manager.getAnimationControllers().values()) {
            var state = controller.getAnimationState();
            if (state == AnimationController.State.STOPPED) {
                continue;
            }
            active++;
            var queue = controller.getCurrentAnimation();
            String clip = queue == null ? "" : queue.animation().name();
            boolean heldDeath = entity.isDying()
                    && "damage".equals(controller.getName()) && damageClip(entity, clip, true)
                    && queue.loopType() == Animation.LoopType.HOLD_ON_LAST_FRAME
                    && state == AnimationController.State.PAUSED;
            boolean supportedState = state == AnimationController.State.RUNNING || heldDeath;
            boolean locomotion = "locomotion".equals(controller.getName());
            boolean supportedDamage = "damage".equals(controller.getName())
                    && damageClip(entity, clip, entity.isDying());
            foreignPose |= !supportedState || (!locomotion && !supportedDamage);
            allStagesDrawn &= sample.matches(controller.getName(), clip);
        }
        long tick = entity.level().getGameTime();
        if (foreignPose) {
            RESET_THROUGH.put(id, tick + (long) Math.ceil(entity.getBoneResetTime()));
        }
        long resetThrough = RESET_THROUGH.getOrDefault(id, Long.MIN_VALUE);
        if (tick > resetThrough) {
            RESET_THROUGH.remove(id);
        }
        int stages = sample.first == null ? 0 : sample.second == null ? 1 : 2;
        if (tick <= resetThrough || sample.invalid || !sample.drewStateBones || !allStagesDrawn
                || stages == 0 || stages != active) {
            return null;
        }
        if (entity.getEntityData().get(LabPose.POSE).contains("handoff")) return null;
        return toPose(entity, sample, stages);
    }
    private static M55PoseFrame toPose(TerminidEntity entity, Sample sample, int stages) {
        Stage first = sample.first;
        if (collectsFixture(entity) && sample.poseTick < 0 && entity.brokenMask() == 0) {
            var clips = DamageClips.of(entity.speciesId().getPath());
            if (clips == null) return null;
            if (entity.isDying() && stages == 1 && "damage".equals(first.controller())
                    && clips.death().equals(first.clip())) {
                return new M55PoseFrame(M55PoseFrame.Kind.DEATH, "", 0, first.clip(), first.phase(), -1, false);
            }
            if (entity.isAlive() && stages == 2 && "locomotion".equals(first.controller())
                    && clips.idle().equals(first.clip()) && "damage".equals(sample.second.controller())
                    && clips.stagger().equals(sample.second.clip())) {
                return new M55PoseFrame(M55PoseFrame.Kind.STAGGER, first.clip(), first.phase(),
                        sample.second.clip(), sample.second.phase(), -1, false);
            }
            return null;
        }
        if (entity instanceof WarriorEntity) {
            if (entity.isDying() && stages == 1 && "damage".equals(first.controller())
                    && M55PoseFrame.isDeathClip(first.clip())) {
                return new M55PoseFrame(M55PoseFrame.Kind.DEATH, "", 0, first.clip(), first.phase(), -1, false);
            }
            Stage second = sample.second;
            if (entity.isAlive() && stages == 2 && "locomotion".equals(first.controller())
                    && "damage".equals(second.controller()) && M55PoseFrame.isStaggerClip(second.clip())) {
                return new M55PoseFrame(M55PoseFrame.Kind.STAGGER, first.clip(), first.phase(), second.clip(),
                        second.phase(), -1, false);
            }
        } else if (entity.isAlive() && stages == 1 && sample.poseTick >= 0
                && "locomotion".equals(first.controller()) && (M55PoseFrame.isCollapseClip(first.clip())
                    || entity.getEntityData().get(LabPose.POSE).getBoolean("autoGait")
                    && com.myhd2.hd2physicslab.OrdinaryLoops.supports("bile_titan", first.clip()))) {
            return new M55PoseFrame(M55PoseFrame.Kind.COLLAPSE, first.clip(), first.phase(), "", 0,
                    sample.poseTick, sample.pitchEnabled);
        }
        return null;
    }
    static void forget(int entityId) {
        SAMPLES.remove(entityId);
        RESET_THROUGH.remove(entityId);
    }
    static void clear() {
        SAMPLES.clear();
        RESET_THROUGH.clear();
        frameTick = Long.MIN_VALUE;
    }
}
