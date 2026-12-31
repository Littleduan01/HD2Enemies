package com.myhd2.hd2physicslab;

import com.myhd2.hd2enemies.climb.SurfaceClimb;
import com.myhd2.hd2enemies.climb.SurfacePose;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2physicslab.net.StaticMeshShotPayload.Frame;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public final class MeshTargetHistory {
    private static final int SAMPLE_LIMIT = 8;
    private static final long PRIOR_TICKS = 6;
    private static final long FUTURE_TICKS = 1;
    private static final double MAX_STEP_SQUARED = 1.0;
    private static final double MAX_YAW_STEP = 15.0;
    private static final double ROOT_ERROR_SQUARED = 0.01 * 0.01;
    private static final double POSITION_LINK_ERROR_SQUARED = 1.0e-12;
    private static final double SCALE_ERROR = 1.0e-6;
    private static final double YAW_ERROR = 360.0 / 256.0 + 0.01;

    private record Sample(long tick, Vec3 position, double yaw, double scale, SurfacePose surface) {}
    private record History(ResourceKey<Level> dimension, AnimClock.Entry epoch, ArrayDeque<Sample> samples) {}
    private static final Map<UUID, History> HISTORIES = new HashMap<>();

    private MeshTargetHistory() {}

    static int size() { return HISTORIES.size(); }

    static void releaseDimension(ResourceKey<Level> dimension) {
        HISTORIES.values().removeIf(h -> h.dimension().equals(dimension));
    }

    static void record(TerminidEntity entity) {
        if (entity.level().isClientSide()) return;
        if (!OrdinaryMesh.track(entity) && !TitanPoseHistory.moving(entity)) {
            forget(entity);
            return;
        }
        append(entity, false);
    }

    static void recordTripod(TerminidEntity entity) {}

    private static void append(TerminidEntity entity, boolean tripod) {
        AnimClock.Entry epoch = AnimClock.entry(entity.getId());
        long tick = entity.level().getGameTime();
        Vec3 position = entity.position();
        double yaw = 180.0 - entity.yBodyRot;
        double scale = MeshHit.renderScaleOf(entity);
        if (epoch == null || epoch.startTick() < 0 || epoch.startTick() > tick
                || !finite(position) || !Double.isFinite(yaw) || !Double.isFinite(scale) || scale <= 0.0) {
            forget(entity);
            return;
        }
        var dimension = entity.level().dimension();
        Sample next = new Sample(tick, position, yaw, scale, SurfaceClimb.pose(entity, 1));
        History history = HISTORIES.get(entity.getUUID());
        Vec3 start = tripod && history != null ? history.samples().getLast().position()
                : new Vec3(entity.xOld, entity.yOld, entity.zOld);
        if (history == null || !history.dimension().equals(dimension) || !history.epoch().equals(epoch)
                || !continuous(history.samples().getLast(), next, start)) {
            history = new History(dimension, epoch, new ArrayDeque<>(SAMPLE_LIMIT));
            HISTORIES.put(entity.getUUID(), history);
        }
        if (history.samples().size() == SAMPLE_LIMIT) {
            history.samples().removeFirst();
        }
        history.samples().addLast(next);
    }

    static void forget(TerminidEntity entity) {
        if (!entity.level().isClientSide()) {
            HISTORIES.remove(entity.getUUID());
        }
    }

    static void clear() {
        HISTORIES.clear();
    }

    record Projection(Vec3 origin, String rejection, SurfacePose surface) {
        Projection(Vec3 origin, String rejection) { this(origin, rejection, SurfacePose.GROUND); }
    }

    private static SurfacePose surface(SurfacePose from, SurfacePose to, double f) {
        return SurfacePose.interpolate(from, to, f);
    }

    static Vec3 origin(TerminidEntity entity, Frame frame, long epoch) {
        return project(entity, frame, epoch).origin();
    }

    static Projection project(TerminidEntity entity, Frame frame, long epoch) {
        if (frame == null || frame.targetId() != entity.getId() || frame.startTick() != epoch
                || frame.tick() < epoch || entity.level().isClientSide()
                || (!OrdinaryMesh.track(entity) && !TitanPoseHistory.moving(entity)) || !entity.isAlive()) {
            return new Projection(null, "history-target");
        }
        History history = HISTORIES.get(entity.getUUID());
        if (history == null || !history.dimension().equals(entity.level().dimension())
                || history.epoch().startTick() != epoch || !history.epoch().equals(AnimClock.entry(entity.getId()))
                || history.samples().size() < 2) {
            return new Projection(null, history == null ? "history-missing"
                    : history.samples().size() < 2 ? "history-short" : "history-epoch");
        }
        Sample latest = history.samples().getLast();
        Vec3 reported = new Vec3(frame.x(), frame.y(), frame.z());
        if (!finite(reported) || !Double.isFinite(frame.yaw()) || !Double.isFinite(frame.scale())
                || frame.scale() <= 0.0
                || !(entity.position().distanceToSqr(latest.position()) <= POSITION_LINK_ERROR_SQUARED)
                || !(RenderTimeServer.wrapDelta(180.0 - entity.yBodyRot, latest.yaw()) <= 1.0e-6)
                || !sameScale(MeshHit.renderScaleOf(entity), frame.scale())) {
            return new Projection(null, "history-discontinuity");
        }
        boolean segment = false;
        boolean near = false;
        Vec3 closest = null;
        SurfacePose contact = SurfacePose.GROUND;
        double bestError = ROOT_ERROR_SQUARED;
        Sample previous = null;
        for (Sample sample : history.samples()) {
            if (previous != null && previous.tick() - frame.tick() >= -PRIOR_TICKS
                    && sample.tick() - frame.tick() <= FUTURE_TICKS
                    && sameScale(previous.scale(), frame.scale()) && sameScale(sample.scale(), frame.scale())) {
                segment = true;
                Vec3 step = sample.position().subtract(previous.position());
                double lengthSquared = step.lengthSqr();
                double yawStep = Mth.wrapDegrees(sample.yaw() - previous.yaw());
                double along = lengthSquared > 0.0
                        ? reported.subtract(previous.position()).dot(step) / lengthSquared
                        : (yawStep == 0.0 ? 0.0 : Mth.wrapDegrees(frame.yaw() - previous.yaw()) / yawStep);
                double fraction = Mth.clamp(along, 0.0, 1.0);
                Vec3 projection = previous.position().lerp(sample.position(), fraction);
                double error = reported.distanceToSqr(projection);
                double yaw = previous.yaw() + fraction * yawStep;
                near |= error < ROOT_ERROR_SQUARED;
                if (error < bestError && RenderTimeServer.wrapDelta(frame.yaw(), yaw) <= YAW_ERROR) {
                    closest = projection;
                    contact = surface(previous.surface(), sample.surface(), fraction);
                    bestError = error;
                }
            }
            previous = sample;
        }
        return new Projection(closest, closest != null ? null
                : !segment ? "history-window-scale" : near ? "history-yaw" : "history-position", contact);
    }

    private static boolean continuous(Sample previous, Sample current, Vec3 start) {
        return current.tick() - previous.tick() == 1
                && start.distanceToSqr(previous.position()) <= POSITION_LINK_ERROR_SQUARED
                && current.position().distanceToSqr(previous.position()) <= MAX_STEP_SQUARED
                && RenderTimeServer.wrapDelta(current.yaw(), previous.yaw()) <= MAX_YAW_STEP
                && sameScale(current.scale(), previous.scale());
    }

    private static boolean finite(Vec3 position) {
        return Double.isFinite(position.x) && Double.isFinite(position.y) && Double.isFinite(position.z);
    }

    private static boolean sameScale(double a, double b) {
        return Math.abs(a - b) <= SCALE_ERROR;
    }
}
