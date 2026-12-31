package com.myhd2.hd2physicslab;

import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.entity.terminid.BileTitanEntity;
import com.myhd2.hd2enemies.entity.terminid.HiveGuardEntity;
import com.myhd2.hd2enemies.entity.terminid.WarriorEntity;
import com.myhd2.hd2physicslab.net.DamageClips;
import com.myhd2.hd2physicslab.net.M55PoseFrame;
import com.myhd2.hd2physicslab.net.M55PoseFrame.Kind;
import com.myhd2.hd2physicslab.net.OrdinaryShotPayload;
import com.myhd2.hd2physicslab.net.RenderTimePayload.TargetFrame;
import com.myhd2.hd2physicslab.net.StaticMeshShotPayload;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.phys.Vec3;

record M55ShotPose(Kind kind, String clip, double phase, double[][] transforms,
                   Vec3 origin, String cutRoot, String driver) {
    private M55ShotPose(Kind kind, String clip, double phase, double[][] transforms) {
        this(kind, clip, phase, transforms, null, null, null);
    }

    private static final String WARRIOR = "warrior";
    private static final String TITAN = "bile_titan";
    private static final String TITAN_IDLE = "animation.bile_titan.0x10fff9985c880370";
    private static final String WARRIOR_IDLE = "animation.warrior.0xeb54f68a7fb21ecf";
    private static final double FRAME_WINDOW = 1.0;
    private static final double MAX_ACTION_DELAY = 4.0;
    private static final double BASE_PHASE_TOLERANCE = 1.0e-4;
    private static final double RENDER_YAW_STEP = 360.0 / 256.0 + 0.01;

    static boolean supports(TerminidEntity target) {
        if (target.level().isClientSide() || target.isRemoved() || target.isEmerging()) {
            return false;
        }
        if (target instanceof WarriorEntity warrior) {
            var damage = warrior.meshDamagePose();
            if (damage == null || damage.startTick() < 0) {
                return false;
            }
            if (warrior.isDying()) {
                return M55PoseFrame.isDeathClip(damage.clip());
            }
            double age = (double) target.level().getGameTime() - damage.startTick();
            return warrior.isAlive() && M55PoseFrame.isStaggerClip(damage.clip()) && age >= 0.0
                    && age <= ServerPose.clipLength(WARRIOR, damage.clip()) + MAX_ACTION_DELAY + FRAME_WINDOW;
        }
        if (target instanceof BileTitanEntity && target.isAlive() && !target.isDying()
                && (Collapse.isCollapsed(target.getUUID())
                    || OrdinaryMesh.enabled() && TitanPoseHistory.moving(target))) return true;
        return false;
    }

    private static boolean damageState(TerminidEntity target) {
        if (target.isPassenger() || target.collapsed() || target.brokenMask() != 0
                || !target.debugClip().isEmpty() || target.isCallingReinforcement()
                || !target.getEntityData().get(LabPose.POSE).isEmpty()
                || target instanceof HiveGuardEntity guard && guard.isShielding()
                || target instanceof BileTitanEntity titan && titan.isSpittingBile()) return false;
        if (target.isDying()) return target.deathStartTick() >= 0
                && DamageClips.of(target.speciesId().getPath()) != null;
        return target.isAlive() && target.isStaggered() && target.neutralStaggerStartTick() >= 0
                && (!(target instanceof BileTitanEntity) || target.getLastHurtByMob() == null)
                && DamageClips.of(target.speciesId().getPath()) != null;
    }

    static M55ShotPose resolve(TerminidEntity target, TargetFrame frame, long receivedTick,
                               OrdinaryShotPayload.Root root) {
        if (frame == null || frame.statePose() == null
                || frame.entityId() != target.getId() || frame.brokenMask() != target.visualMask()
                || !Float.isFinite(frame.yaw()) || !Double.isFinite(frame.renderTime())
                || Math.abs(frame.renderTime() - receivedTick) > FRAME_WINDOW || !supports(target)) {
            return null;
        }
        if (frame.statePose().kind() == Kind.LAB || !LabReactions.clip(target).isEmpty()) return null;
        if (target instanceof WarriorEntity) return warriorDamage(target, frame);
        if (target instanceof BileTitanEntity && frame.statePose().kind() == Kind.COLLAPSE) {
            return titanPose(target, frame, receivedTick, root);
        }
        return null;
    }

    static M55ShotPose resolveOrdinary(TerminidEntity target, TargetFrame frame, long receivedTick) {
        if (!OrdinaryMesh.actor(target) || !damageState(target) || frame.statePose() == null
                || frame.entityId() != target.getId() || frame.brokenMask() != target.visualMask()
                || !(Math.abs(frame.renderTime() - receivedTick) <= FRAME_WINDOW)) return null;
        return fixtureDamage(target, frame);
    }

    private static M55ShotPose fixtureDamage(TerminidEntity target, TargetFrame frame) {
        if (!(target.position().distanceToSqr(target.xOld, target.yOld, target.zOld) <= 1.0e-12)
                || !(RenderTimeServer.wrapDelta(frame.yaw(), 180.0 - target.yBodyRot) <= RENDER_YAW_STEP)) {
            return null;
        }
        var clips = DamageClips.of(target.speciesId().getPath());
        if (clips == null) return null;
        M55PoseFrame pose = frame.statePose();
        boolean dying = target.isDying();
        long start = dying ? target.deathStartTick() : target.neutralStaggerStartTick();
        String action = dying ? clips.death() : clips.stagger();
        double length = ServerPose.clipLength(clips.species(), action);
        if (start < 0 || !clips.accepts(pose, dying, frame.renderTime() - start, length)) return null;
        if (dying) {
            return new M55ShotPose(Kind.DEATH, action, pose.actionPhase(),
                    ServerPose.oneShotTransforms(clips.species(), action, pose.actionPhase(), null));
        }
        var clock = AnimClock.entry(target.getId());
        if (clock == null || clock.forced() || !clips.idle().equals(clock.clip())
                || clock.startTick() != frame.animationStart()
                || frame.renderTime() - clock.startTick() < 6.0) return null;
        long tick = (long) Math.floor(frame.renderTime());
        double baseLength = ServerPose.clipLength(clips.species(), clips.idle());
        double phase = ClipPhase.sampleProbe(clips.species(), clips.idle(), clock.startTick(),
                tick, frame.renderTime() - tick, baseLength, 5.0);
        if (!validPhase(pose.basePhase(), baseLength) || !Double.isFinite(phase)
                || Math.abs(phase - pose.basePhase()) > BASE_PHASE_TOLERANCE) return null;
        return new M55ShotPose(Kind.STAGGER, action, pose.actionPhase(),
                ServerPose.layeredOneShotTransforms(clips.species(), clips.idle(), phase,
                        action, pose.actionPhase(), null));
    }

    private static M55ShotPose warriorDamage(TerminidEntity target, TargetFrame frame) {
        if (!(target instanceof WarriorEntity warrior)
                || Collapse.isCollapsed(target.getUUID())
                || !target.getEntityData().get(LabPose.POSE).isEmpty() || target.isPassenger()
                || target.distanceToSqr(target.xOld, target.yOld, target.zOld) > 1.0e-8) {
            return null;
        }
        M55PoseFrame state = frame.statePose();
        Kind expected = warrior.isDying() ? Kind.DEATH : Kind.STAGGER;
        var damage = warrior.meshDamagePose();
        if (state.kind() != expected || damage == null || damage.startTick() < 0
                || !damage.clip().equals(state.actionClip())) {
            return null;
        }
        double actionPhase = state.actionPhase();
        double length = ServerPose.clipLength(WARRIOR, damage.clip());
        double renderAge = frame.renderTime() - damage.startTick();
        double actionDelay = renderAge - actionPhase;
        boolean heldDeath = expected == Kind.DEATH && actionPhase == length && actionDelay >= 0.0;
        if (!validPhase(actionPhase, length) || actionDelay < -FRAME_WINDOW
                || (!heldDeath && actionDelay > MAX_ACTION_DELAY)) {
            return null;
        }
        if (expected == Kind.DEATH) {
            return new M55ShotPose(expected, damage.clip(), actionPhase,
                    ServerPose.oneShotTransforms(WARRIOR, damage.clip(), actionPhase, null));
        }
        var clock = AnimClock.entry(target.getId());
        if (clock == null || clock.startTick() != frame.animationStart()
                || !clock.clip().equals(state.baseClip())) {
            return null;
        }
        if (clock.forced() || !WARRIOR_IDLE.equals(clock.clip())) {
            return null;
        }
        double baseLength = ServerPose.clipLength(WARRIOR, clock.clip());
        if (!validPhase(state.basePhase(), baseLength)
                || !ClipPhase.supports(WARRIOR, clock.clip(), false, baseLength)) {
            return null;
        }
        long renderTick = (long) Math.floor(frame.renderTime());
        double basePhase = ClipPhase.sample(WARRIOR, clock.startTick(), renderTick,
                frame.renderTime() - renderTick, baseLength);
        if (!Double.isFinite(basePhase) || Math.abs(state.basePhase() - basePhase) > BASE_PHASE_TOLERANCE) {
            return null;
        }
        return new M55ShotPose(expected, damage.clip(), actionPhase,
                ServerPose.layeredOneShotTransforms(WARRIOR, clock.clip(), basePhase,
                        damage.clip(), actionPhase, null));
    }

    private static M55ShotPose titanPose(TerminidEntity target, TargetFrame frame, long receive,
                                          OrdinaryShotPayload.Root root) {
        BileTitanEntity titan = (BileTitanEntity) target;
        if (titan.isStaggered() || titan.isSpittingBile() || titan.isPassenger() || !titan.isAlive() || titan.isDying()
                || RenderTimeServer.wrapDelta(frame.yaw(), 180.0 - titan.yBodyRot) > RENDER_YAW_STEP) {
            return reject(titan, frame, receive, titan.isSpittingBile() ? "spray" : titan.isStaggered()
                    ? "stagger" : titan.isPassenger() ? "passenger" : !titan.isAlive() || titan.isDying() ? "death" : "yaw");
        }
        M55PoseFrame state = frame.statePose();
        var clock = AnimClock.entry(titan.getId());
        if (clock == null || clock.forced() || clock.startTick() != frame.animationStart()
                || !clock.clip().equals(state.baseClip())
                || !state.pitchEnabled() || !validPhase(state.basePhase(), ServerPose.clipLength(TITAN, clock.clip()))) {
            return reject(titan, frame, receive, clock == null ? "no-clock" : clock.forced() ? "forced"
                    : clock.startTick() != frame.animationStart() ? "epoch" : !clock.clip().equals(state.baseClip())
                    ? "base-clip" : !state.pitchEnabled() ? "pitch-off" : "phase");
        }
        var sample = TitanPoseHistory.select(titan, state.poseTick(), frame.renderTime(), receive);
        if (sample == null) return reject(titan, frame, receive, "history");
        CompoundTag tag = sample.tag();
        var driver = sample.driver();
        boolean gait = driver == TitanPoseHistory.Driver.GAIT;
        if (gait ? !CombatGait.bound(titan) || !tag.getBoolean("autoGait")
                || !OrdinaryLoops.supports(TITAN, clock.clip()) : !TITAN_IDLE.equals(clock.clip())) {
            return reject(titan, frame, receive, "driver-clip");
        }
        boolean falling = driver == TitanPoseHistory.Driver.COLLAPSE;
        boolean tripod = driver == TitanPoseHistory.Driver.TRIPOD;
        if (falling != Collapse.isCollapsed(titan.getUUID()) || tripod) {
            return reject(titan, frame, receive, "owner-changed");
        }
        Vec3 origin = titan.position();
        double phase = 0;
        double[][] transforms;
        if (falling) {
            if (!titan.isNoAi() || origin.distanceToSqr(titan.xOld, titan.yOld, titan.zOld) > 1.0e-12) return null;
            if (root == null) {
                if (frame.renderTime() - sample.tick() < 2.0 || !tag.equals(titan.getEntityData().get(LabPose.POSE))
                        || tag.contains("cut")) return null;
            } else if (root.id() != titan.getId() || !root.uuid().equals(titan.getUUID())
                    || !(Math.abs(root.scale() - MeshHit.renderScaleOf(titan)) <= 1.0e-6)
                    || !(origin.distanceToSqr(root.x(), root.y(), root.z()) < 0.01 * 0.01)) return null;
            transforms = M55Pose.collapseTransforms(tag, true, TITAN_IDLE, 0);
        } else {
            if (!OrdinaryMesh.enabled() || root == null || !root.uuid().equals(titan.getUUID())
                    || root.id() != titan.getId() || tripod != titan.isNoAi()) return null;
            long tick = (long) Math.floor(frame.renderTime());
            var visual = new StaticMeshShotPayload.Frame(titan.getId(), tick, (float) (frame.renderTime() - tick),
                    clock.startTick(), frame.yaw(), root.x(), root.y(), root.z(), root.scale());
            origin = MeshTargetHistory.origin(titan, visual, clock.startTick());
            if (origin == null) return reject(titan, frame, receive, "origin-projection");
            if (tripod) {
                transforms = M55Pose.tripodTransforms(tag, TITAN_IDLE);
            } else {
                phase = OrdinaryLoops.phase(TITAN, clock.clip(), clock.startTick(), tick,
                        frame.renderTime() - tick, ServerPose.clipLength(TITAN, clock.clip()));
                if (tick - clock.startTick() < 6 || !Double.isFinite(phase)
                        || Math.abs(phase - state.basePhase()) > BASE_PHASE_TOLERANCE) {
                    return reject(titan, frame, receive, "phase-transition");
                }
                transforms = gait ? M55Pose.collapseTransforms(tag, true, clock.clip(), phase)
                        : M55Pose.leanTransforms(tag, TITAN_IDLE, phase);
            }
        }
        return new M55ShotPose(Kind.COLLAPSE, clock.clip(), phase, transforms, origin,
                M55Pose.cutRoot(tag.getString("cut")), driver.name().toLowerCase(java.util.Locale.ROOT));
    }

    private static M55ShotPose reject(TerminidEntity e, TargetFrame frame, long recv, String why) {
        if (MeshTimings.recording()) {
            com.mojang.logging.LogUtils.getLogger().info(
                    "[exp8-reject] dim={} id={} uuid={} draw={} recv={} tag={} reason={}",
                    e.level().dimension().location(), e.getId(), e.getUUID(), frame.renderTime(), recv,
                    frame.statePose().poseTick(), why);
        }
        return null;
    }

    private static boolean validPhase(double phase, double length) {
        return Double.isFinite(length) && length > 0.0 && Double.isFinite(phase)
                && phase >= 0.0 && phase <= length;
    }
}
