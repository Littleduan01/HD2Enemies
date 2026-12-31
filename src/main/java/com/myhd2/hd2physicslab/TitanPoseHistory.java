package com.myhd2.hd2physicslab;

import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.entity.terminid.BileTitanEntity;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

final class TitanPoseHistory {
    enum Driver { COLLAPSE, LEAN, TRIPOD, GAIT }
    record Frame(long tick, Driver driver, long mask, CompoundTag tag) {}
    private record Track(ResourceKey<Level> dimension, ArrayDeque<Frame> frames, TitanDescent slope) {}

    private static final Map<UUID, Track> TRACKS = new HashMap<>();
    private static final int CAP = 128;
    private static final int SAMPLES = 6;
    private static final int MAX_AGE = 4;

    private TitanPoseHistory() {}

    static int size() { return TRACKS.size(); }

    static void releaseDimension(ResourceKey<Level> dimension) {
        TRACKS.values().removeIf(t -> t.dimension().equals(dimension));
    }

    static void published(TerminidEntity actor, CompoundTag tag, Driver driver) {
        if (actor.level().isClientSide()) return;
        boolean chargerAllowed = CollapsePolicy.ENABLED && tag.getBoolean("charger");
        if (!(actor instanceof BileTitanEntity) && !chargerAllowed) return;
        var id = actor.getUUID();
        Track track = TRACKS.get(id);
        var dim = actor.level().dimension();
        if (track != null && track.dimension().equals(dim)) {
            if (driver == Driver.GAIT && actor instanceof BileTitanEntity titan) {
                tag = TitanDescent.publish(titan, tag, track.slope());
            } else {
                track.slope().reset();
            }
        }
        boolean mixed = switch (driver) {
            case GAIT -> TitanHandoff.remember(actor, tag);
            case LEAN -> TitanHandoff.lean(actor, tag);
            default -> {
                TitanHandoff.forget(id);
                yield false;
            }
        };
        if (mixed) {
            forget(id);
            return;
        }
        if (track == null && TRACKS.size() >= CAP) return;
        if (track == null || !track.dimension().equals(dim)) {
            track = new Track(dim, new ArrayDeque<>(SAMPLES), new TitanDescent());
            TRACKS.put(id, track);
        }
        push(track.frames(), new Frame(tag.getLong("tick"), driver, actor.visualMask(), tag.copy()));
        if (driver == Driver.TRIPOD) MeshTargetHistory.recordTripod(actor);
    }

    static void push(ArrayDeque<Frame> frames, Frame next) {
        Frame last = frames.peekLast();
        if (last != null && (last.driver() != next.driver() || last.mask() != next.mask()
                || last.tag() == null || !last.tag().getString("cut").equals(next.tag().getString("cut"))
                || next.tick() != last.tick() + 1)) {
            frames.clear();
            if (next.tick() == last.tick()) {
                frames.add(new Frame(next.tick(), next.driver(), next.mask(), null));
                return;
            }
        }
        if (frames.size() == SAMPLES) frames.removeFirst();
        frames.addLast(next);
    }

    static Frame sample(ArrayDeque<Frame> frames, long tick, double draw, long receive, long mask) {
        Frame latest = frames.peekLast();
        if (latest == null || latest.tag() == null || mask != latest.mask() || tick < 0 || tick > receive
                || !(Math.abs(draw - receive) <= 1.0) || tick > Math.floor(draw) + 1) return null;
        if (receive - tick > MAX_AGE
                && (tick != latest.tick() || latest.driver() == Driver.TRIPOD || latest.driver() == Driver.GAIT)) {
            return null;
        }
        for (Frame frame : frames) if (frame.tick() == tick) return frame;
        return null;
    }

    static Frame select(TerminidEntity actor, long tick, double draw, long receive) {
        Track track = TRACKS.get(actor.getUUID());
        if (track == null || !track.dimension().equals(actor.level().dimension())) return null;
        Frame latest = track.frames().peekLast();
        if (latest == null || latest.tag() == null || !latest.tag().equals(actor.getEntityData().get(LabPose.POSE))) {
            return null;
        }
        return sample(track.frames(), tick, draw, receive, actor.visualMask());
    }

    static boolean moving(TerminidEntity actor) {
        Track track = TRACKS.get(actor.getUUID());
        if (track == null) return false;
        Frame last = track.frames().peekLast();
        return last != null && last.tag() != null && last.driver() != Driver.COLLAPSE
                && last.tag().equals(actor.getEntityData().get(LabPose.POSE));
    }

    static boolean refreshSettled(TerminidEntity actor) {
        Track track = TRACKS.get(actor.getUUID());
        if (track == null) return false;
        Frame frame = track.frames().peekLast();
        if (frame == null) return false;
        if (frame.tag() == null || frame.mask() != actor.visualMask()) return true;
        if (frame.driver() != Driver.COLLAPSE) return false;
        return !frame.tag().getString("cut").equals(CombatGait.cut(actor));
    }

    static boolean sameDriver(TerminidEntity actor, M55ShotPose pose) {
        Track track = TRACKS.get(actor.getUUID());
        Frame last = track == null ? null : track.frames().peekLast();
        if (pose == null) return last == null;
        return last != null && last.tag() != null && last.driver().name().equalsIgnoreCase(pose.driver())
                && java.util.Objects.equals(M55Pose.cutRoot(last.tag().getString("cut")), pose.cutRoot());
    }

    static void forget(UUID id) { TRACKS.remove(id); }
    static void clear() { TRACKS.clear(); }
}
