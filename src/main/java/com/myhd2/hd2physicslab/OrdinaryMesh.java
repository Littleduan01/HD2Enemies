package com.myhd2.hd2physicslab;

import com.myhd2.hd2enemies.climb.SurfaceClimb;
import com.myhd2.hd2enemies.climb.SurfacePose;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.entity.terminid.BileTitanEntity;
import com.myhd2.hd2enemies.entity.terminid.HiveGuardEntity;
import com.myhd2.hd2physicslab.net.M55PoseFrame;
import com.myhd2.hd2physicslab.net.MeshClockPulse;
import com.myhd2.hd2physicslab.net.OrdinaryShotPayload;
import com.myhd2.hd2physicslab.net.StaticMeshShotPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;

final class OrdinaryMesh {
    private static boolean configured;

    static boolean enabled() { return configured && MeshHit.enabled(); }
    static void configure(boolean on) { configured = on; }

    static boolean compatible(ServerPlayer player) {
        return player.connection.hasChannel(OrdinaryShotPayload.Mode.TYPE)
                && player.connection.hasChannel(OrdinaryShotPayload.TYPE)
                && player.connection.hasChannel(MeshClockPulse.TYPE);
    }

    static void sync(ServerPlayer player) {
        if (player.connection.hasChannel(OrdinaryShotPayload.Mode.TYPE)) {
            PacketDistributor.sendToPlayer(player, new OrdinaryShotPayload.Mode(enabled() && compatible(player)));
        }
    }

    static void pulse(ServerPlayer player) {
        if (enabled() && player.tickCount % 10 == 0 && compatible(player)) {
            PacketDistributor.sendToPlayer(player, new MeshClockPulse(player.serverLevel().getGameTime()));
        }
    }

    static void switchChanged(MinecraftServer server) {
        if (!configured) return;
        MeshTargetHistory.clear();
        RenderTimeServer.clear();
        for (var player : server.getPlayerList().getPlayers()) sync(player);
    }

    private static boolean ordinaryTarget(TerminidEntity e) {
        return enabled() && NetworkPhysics.permits(e) && !e.isRemoved() && !e.level().isClientSide()
                && MeshClips.supports(e.speciesId().getPath())
                && !e.isInvulnerable() && (!e.isNoGravity() || SurfaceClimb.active(e))
                && !e.isPassenger() && !e.isSleeping()
                && !e.isAutoSpinAttack() && !e.isFullyFrozen() && e.debugClip().isEmpty()
                && !e.isEmerging() && !e.isCallingReinforcement() && !Collapse.isCollapsed(e.getUUID())
                && (e.brokenMask() == 0 || OrdinaryLimbs.pose(e.definition(), e.brokenMask())
                        != OrdinaryLimbs.Pose.UNSUPPORTED);
    }

    static boolean actor(TerminidEntity e) {
        return ordinaryTarget(e) && e.getEntityData().get(LabPose.POSE).isEmpty();
    }

    static String crawlClock(TerminidEntity e) {
        String species = e.speciesId().getPath();
        if (!MeshClips.smallSpecies(species) || !ordinaryTarget(e) || !e.isAlive() || e.isDying()
                || e instanceof HiveGuardEntity guard && guard.isShielding()) return null;
        return OrdinaryLimbs.pose(e.definition(), e.brokenMask()).clip(species);
    }

    static boolean shieldClock(HiveGuardEntity guard) {
        return guard.isShielding() && guard.brokenMask() == 0 && ordinaryTarget(guard)
                && guard.isAlive() && !guard.isDying()
                && (!guard.isNoAi() || guard.isStaggered());
    }

    static boolean bracing(TerminidEntity e) {
        return e instanceof HiveGuardEntity guard && shieldClock(guard)
                && !guard.isNoAi() && !guard.isStaggered() && e.getEntityData().get(LabPose.POSE).isEmpty();
    }

    static boolean track(TerminidEntity e) {
        if (!actor(e) || !e.isAlive()) return false;
        AnimClock.Entry clock = AnimClock.entry(e.getId());
        if (clock == null || clock.forced()) return false;
        if (e.brokenMask() != 0 || OrdinaryLimbs.isCrawl(clock.clip())) {
            return clock.action() == null && !e.isNoAi() && !e.isDying() && !e.isStaggered()
                    && !(e instanceof HiveGuardEntity guard && guard.isShielding())
                    && !(e instanceof BileTitanEntity titan && titan.isSpittingBile())
                    && OrdinaryLimbs.matches(e, clock.clip())
                    && (OrdinaryLimbs.isCrawl(clock.clip())
                        || OrdinaryLoops.supports(e.speciesId().getPath(), clock.clip()));
        }
        if (clock.action() != null && clock.action().bile()) {
            return e instanceof BileTitanEntity titan && !titan.isStaggered() && !titan.isDying()
                    && titan.sprayEpoch() == clock.startTick();
        }
        if (e.isNoAi()) return false;
        if (GuardBrace.CLIP.equals(clock.clip())) return bracing(e);
        if (clock.action() != null) return !StaticEligibility.hasPoseOverride(e);
        return StaticEligibility.stationaryPoseBlocker(e) == null
                && OrdinaryLoops.supports(e.speciesId().getPath(), clock.clip());
    }

    record Pose(Vec3 origin, float yaw, double phase, M55ShotPose state, NativeAction action, String rejection,
                SurfacePose surface) {
        Pose(Vec3 origin, float yaw, double phase, M55ShotPose state, NativeAction action, String rejection) {
            this(origin, yaw, phase, state, action, rejection, SurfacePose.GROUND);
        }

        static Pose reject(String reason) { return new Pose(null, 0, Double.NaN, null, null, reason); }
    }

    static Pose pose(TerminidEntity e, RenderTimeServer.Entry shot) {
        var frame = shot.target(e);
        var root = shot.root(e);
        if (frame == null) return Pose.reject("identity");
        if (root == null) return Pose.reject("no-valid-root");
        if (frame.brokenMask() != e.visualMask()) return Pose.reject("mask-changed");
        if (!(Math.abs(frame.renderTime() - shot.recvTick()) <= 1.0)) return Pose.reject("time");
        if (!(Math.abs(MeshHit.renderScaleOf(e) - root.scale()) <= 1.0e-6)) return Pose.reject("scale");
        if (frame.statePose() != null && frame.statePose().kind() == M55PoseFrame.Kind.LAB) {
            return LabReactions.resolve(e, frame, root, shot.recvTick());
        }
        if (!LabReactions.clip(e).isEmpty()) return Pose.reject("lab-draw-missing");
        if (!actor(e)) return Pose.reject("ineligible-or-overlay");
        if (frame.statePose() != null) {
            if (e.brokenMask() != 0 || !(e.position().distanceToSqr(root.x(), root.y(), root.z()) < 0.01 * 0.01))
                return Pose.reject("state-mask-or-motion");
            M55ShotPose action = M55ShotPose.resolveOrdinary(e, frame, shot.recvTick());
            return action == null ? Pose.reject("state-unverified")
                    : new Pose(e.position(), frame.yaw(), action.phase(), action, null, null);
        }
        if (!frame.poseSupported()) return Pose.reject("unverified-draw");
        if (!track(e)) return Pose.reject("untracked");
        var clock = AnimClock.entry(e.getId());
        long tick = (long) Math.floor(frame.renderTime());
        boolean shield = GuardBrace.CLIP.equals(clock.clip());
        if (clock.startTick() != frame.animationStart()) return Pose.reject("epoch");
        if (clock.action() == null && (shield ? !GuardBrace.stable(frame.renderTime(), clock.startTick())
                : tick - clock.startTick() < 6)) return Pose.reject("transition");
        double partial = frame.renderTime() - tick;
        var visual = new StaticMeshShotPayload.Frame(e.getId(), tick, (float) partial, clock.startTick(),
                frame.yaw(), root.x(), root.y(), root.z(), root.scale());
        var projection = MeshTargetHistory.project(e, visual, clock.startTick());
        if (projection.origin() == null) return Pose.reject(projection.rejection());
        String sp = e.speciesId().getPath();
        double age = frame.renderTime() - clock.startTick();
        NativeAction stage = clock.action() == null ? null : clock.action().stage(age);
        double phase;
        if (stage != null) {
            if (stage != clock.action().stage(shot.recvTick() - clock.startTick()))
                return Pose.reject("changed-stage");
            phase = stage.sample(stage.clip, clock.startTick(), frame.renderTime(), ServerPose.clipLength(sp, stage.clip));
        } else if (shield) {
            phase = age;
        } else {
            phase = OrdinaryLoops.phase(sp, clock.clip(), clock.startTick(), tick, partial,
                    ServerPose.clipLength(sp, clock.clip()));
        }
        return Double.isFinite(phase)
                ? new Pose(projection.origin(), frame.yaw(), phase, null, stage, null, projection.surface())
                : Pose.reject("unsupported-phase");
    }
}
