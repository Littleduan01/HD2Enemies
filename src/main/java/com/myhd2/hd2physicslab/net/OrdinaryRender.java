package com.myhd2.hd2physicslab.net;

import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.entity.terminid.BileTitanEntity;
import com.myhd2.hd2enemies.entity.terminid.HiveGuardEntity;
import com.myhd2.hd2physicslab.LabPose;
import com.myhd2.hd2physicslab.LabReactions;
import com.myhd2.hd2physicslab.M55Pose;
import com.myhd2.hd2physicslab.MeshClips;
import com.myhd2.hd2physicslab.NativeAction;
import com.myhd2.hd2physicslab.OrdinaryLimbs;
import com.myhd2.hd2physicslab.OrdinaryLoops;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import software.bernie.geckolib.animation.AnimationController;
import software.bernie.geckolib.cache.object.GeoBone;

import java.util.Collection;

@OnlyIn(Dist.CLIENT)
public final class OrdinaryRender {
    private OrdinaryRender() {}
    private static final OrdinaryClock CLOCK = new OrdinaryClock();
    private static double lockedVisualTime;
    private static M55PoseFrame labDraw;
    private static int labId = -1;
    private static volatile boolean enabled;
    private static int lockedId = -1;
    private static long lockedTick;
    private static long lockedStart;
    private static float lockedPartial;
    private static boolean shieldDraw;
    private static NativeAction finiteDraw;

    public static void beginLab() {
        labId = -1;
        labDraw = null;
    }

    public static boolean reaction(TerminidEntity e, float partial, Collection<GeoBone> bones) {
        String key = LabReactions.clip(e);
        if (key.isEmpty()) return false;
        var action = e.getEntityData().get(LabPose.REACTION);
        var pose = e.getEntityData().get(LabPose.POSE);
        long start = action.getLong("start");
        long tick = e.level().getGameTime();
        double time = renderedTime(e, tick, partial);
        double age = key.equals("lab.charger") ? 0 : Math.clamp(time - start, 0,
                key.endsWith("breach_emerge") ? 40 : key.contains(".blast_") ? 16 : 12);
        var channels = LabReactions.channels(key, age, pose, time);
        if (channels.isEmpty()) return false;
        int applied = 0;
        boolean unscaled = true;
        for (var b : bones) {
            var v = channels.get(b.getName());
            if (v == null) v = M55Pose.FROZEN;
            else applied++;
            unscaled &= b.getScaleX() == 1 && b.getScaleY() == 1 && b.getScaleZ() == 1;
            b.setRotX(v.rx());
            b.setRotY(v.ry());
            b.setRotZ(v.rz());
            b.setPosX(v.px());
            b.setPosY(v.py());
            b.setPosZ(v.pz());
        }
        if (unscaled && applied == channels.size() && applies(e)) {
            labId = e.getId();
            labDraw = new M55PoseFrame(M55PoseFrame.Kind.LAB, "", 0, key, age,
                    pose.contains("tick") ? pose.getLong("tick") : start, false);
            lockedVisualTime = time;
            lockedId = labId;
            lockedTick = tick;
            lockedPartial = partial;
            lockedStart = start;
        }
        return true;
    }

    static M55PoseFrame labFrame(int id) { return labId == id ? labDraw : null; }

    static void beginFrame() {
        if (enabled) CLOCK.beginFrame(System.nanoTime());
    }

    static void clearClock() {
        lockedId = -1;
        beginLab();
        CLOCK.clear();
        GuardRender.clear();
    }

    public static void pulse(long serverTick) {
        if (enabled) CLOCK.receive(serverTick, System.nanoTime());
    }

    public static void configure(boolean on) {
        enabled = false;
        clearClock();
        var connection = Minecraft.getInstance().getConnection();
        enabled = on && connection != null && connection.hasChannel(OrdinaryShotPayload.TYPE)
                && connection.hasChannel(MeshClockPulse.TYPE);
        org.slf4j.LoggerFactory.getLogger("hd2physicslab/ordinary").info(
                "[hd2ordinary] automatic render capture={}", enabled);
    }

    public static boolean enabled() { return enabled; }

    public static boolean applies(TerminidEntity e) {
        return enabled && e.debugClip().isEmpty()
                && (MeshClips.supports(e.speciesId().getPath())
                || e instanceof com.myhd2.hd2enemies.entity.terminid.WarriorEntity
                && !LabReactions.clip(e).isEmpty());
    }

    private static boolean limbSupported(TerminidEntity e) {
        return e.brokenMask() == 0 || OrdinaryLimbs.pose(e.definition(), e.brokenMask()) != OrdinaryLimbs.Pose.UNSUPPORTED;
    }

    public static double bilePhase(TerminidEntity e, String actual, float partial, double length) {
        if (!(e instanceof BileTitanEntity) || !applies(e) || !e.isNoAi()) return Double.NaN;
        return sample(e, AnimStateClient.windup(e.getId()), AnimStateClient.nativeStart(e.getId()), actual, partial, length);
    }

    public static double finitePhase(TerminidEntity e, AnimStatePayload clock, String actual, float partial, double length) {
        NativeAction first = NativeAction.first(clock.clip());
        if (first == null || first.bile() || e.isNoAi()) return Double.NaN;
        return sample(e, first, clock.startTick(), actual, partial, length);
    }

    private static double sample(TerminidEntity e, NativeAction first, long start, String actual,
                                 float partial, double length) {
        if (start < 0 || e.brokenMask() != 0 || e.collapsed() || e.isDying() || e.isEmerging()
                || !e.getEntityData().get(LabPose.POSE).isEmpty()) return Double.NaN;
        long tick = e.level().getGameTime();
        double visual = CLOCK.visualTime(tick, partial);
        NativeAction stage = first.stage(visual - start);
        double phase = stage.sample(actual, start, visual, length);
        if (Double.isFinite(phase)) {
            lockedVisualTime = visual;
            lockedId = e.getId();
            lockedTick = tick;
            lockedStart = start;
            lockedPartial = partial;
            finiteDraw = stage;
        }
        return phase;
    }

    static NativeAction drawn(int id, long tick, float partial) {
        return lockedId == id && lockedTick == tick && lockedPartial == partial ? finiteDraw : null;
    }

    static boolean cleanSpray(TerminidEntity e, NativeAction stage) {
        var controllers = e.getAnimatableInstanceCache().getManagerForId(e.getId()).getAnimationControllers();
        var action = controllers.get("action");
        var base = controllers.get("locomotion");
        if (action == null || base == null || action.getAnimationState() != AnimationController.State.RUNNING
                || base.getAnimationState() != AnimationController.State.RUNNING
                || action.getCurrentAnimation() == null || base.getCurrentAnimation() == null
                || !stage.clip.equals(action.getCurrentAnimation().animation().name())
                || !OrdinaryLoops.supports("bile_titan", base.getCurrentAnimation().animation().name())
                || !e.getEntityData().get(LabPose.POSE).isEmpty()) return false;
        for (var other : controllers.values()) {
            if (other != base && other != action && other.getAnimationState() != AnimationController.State.STOPPED)
                return false;
        }
        return true;
    }

    public static void begin() {
        lockedId = -1;
        shieldDraw = false;
        finiteDraw = null;
        beginLab();
    }

    static void noteShield(int id, long tick, float partial, long start, double visualTime) {
        shieldDraw = true;
        lockedId = id;
        lockedTick = tick;
        lockedPartial = partial;
        lockedStart = start;
        lockedVisualTime = visualTime;
    }

    static long shieldStart(int id, long tick, float partial) {
        return shieldDraw && lockedId == id && lockedTick == tick && lockedPartial == partial
                ? lockedStart : -1;
    }

    public static double phase(TerminidEntity e, String clip, long start, long tick, float partial, double length) {
        if (!applies(e) || (!OrdinaryLimbs.matches(e, clip) && !(e instanceof BileTitanEntity
                && e.getEntityData().get(LabPose.POSE).getBoolean("autoGait"))) || e.isDying() || e.isEmerging()
                || e instanceof HiveGuardEntity g && g.isShielding()
                || e instanceof BileTitanEntity && e.isNoAi()) return Double.NaN;
        double visualTime = CLOCK.visualTime(tick, partial);
        long whole = (long) Math.floor(visualTime);
        double phase = OrdinaryLoops.phase(e.speciesId().getPath(), clip, start, whole, visualTime - whole, length);
        if (Double.isFinite(phase)) {
            lockedVisualTime = visualTime;
            lockedId = e.getId();
            lockedTick = tick;
            lockedStart = start;
            lockedPartial = partial;
        }
        return phase;
    }

    public static double renderedTime(TerminidEntity e, long tick, float partial) {
        return lockedId == e.getId() && lockedTick == tick && lockedPartial == partial
                ? lockedVisualTime : CLOCK.visualTime(tick, partial);
    }

    static OrdinaryShotPayload.Root root(TerminidEntity e, long tick, float partial, long start,
                                         boolean clean, M55PoseFrame state) {
        boolean locked = lockedId == e.getId() && lockedTick == tick && lockedStart == start
                && lockedPartial == partial;
        var tag = e.getEntityData().get(LabPose.POSE);
        boolean full = state != null && state.kind() == M55PoseFrame.Kind.COLLAPSE
                && e instanceof BileTitanEntity
                && tag.contains("flhx") && tag.contains("frhx") && tag.contains("blhx") && tag.contains("brhx");
        full |= state != null && state.kind() == M55PoseFrame.Kind.LAB;
        if ((!clean && state == null) || (!locked && !full && (state == null || state.kind() != M55PoseFrame.Kind.DEATH))
                || (!full && !limbSupported(e)) || e.isPassenger() || e.isFullyFrozen() || e.isAutoSpinAttack()
                || e.isSleeping()) return null;
        double x = Mth.lerp((double) partial, e.xOld, e.getX());
        double y = Mth.lerp((double) partial, e.yOld, e.getY());
        double z = Mth.lerp((double) partial, e.zOld, e.getZ());
        double scale = (float) e.hitTransform().scale() * e.getScale();
        if (!(Math.abs(x) <= 3.1e7 && Math.abs(y) <= 3.1e7 && Math.abs(z) <= 3.1e7
                && scale > 0 && scale <= 256)) return null;
        return new OrdinaryShotPayload.Root(e.getId(), e.getUUID(), x, y, z, scale);
    }
}
