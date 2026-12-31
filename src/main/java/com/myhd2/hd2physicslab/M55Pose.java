package com.myhd2.hd2physicslab;

import hd2lab.body.TitanPoseDriver;
import hd2lab.creature.SnapshotLegOrder;
import hd2lab.gait.LegChain;
import hd2lab.math.Quat;
import hd2lab.math.Vec3;
import hd2lab.rig.LegKinematics;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;

import java.util.HashMap;
import java.util.Map;

/** Clean  M55Pose (no B05 corpsePhysics branches). */
public final class M55Pose {
    public static final Channels FROZEN = new Channels(0, 0, 0, 0, 0, 0);

    public record Channels(float rx, float ry, float rz, float px, float py, float pz) {}

    private M55Pose() {}

    public static Channels root(CompoundTag pose, double pitch, boolean pitchEnabled) {
        if (pose.getBoolean("autoGait") || pose.contains("handoff", Tag.TAG_INT)) {
            float rx = pose.getFloat("rx"), ry = pose.getFloat("ry"), rz = pose.getFloat("rz");
            Vec3 offset = TitanPoseDriver.rootBonePosition(Quat.fromZyxRadians(rx, ry, rz),
                    LegKinematics.ROOT_PIVOT_MODEL_UNITS);
            double units = LegKinematics.MODEL_UNITS_PER_BLOCK;
            return new Channels(rx, ry, rz, (float) (offset.x() - pose.getFloat("ox") * units),
                    (float) (offset.y() + pose.getFloat("oy") * units),
                    (float) (offset.z() + pose.getFloat("oz") * units));
        }
        Quat rotation = pitchEnabled ? Quat.fromEulerDegrees(0.0, pitch, pose.getFloat("roll")) : Quat.IDENTITY;
        double[] angles = rotation.toEulerZyxRadians();
        double units = LegKinematics.MODEL_UNITS_PER_BLOCK;
        Vec3 pivot = LegKinematics.ROOT_PIVOT_MODEL_UNITS;
        Vec3 pos = rotation.rotate(pivot).sub(pivot)
                .add(pose.getFloat("ox") * units, pose.getFloat("oy") * units, pose.getFloat("oz") * units);
        return new Channels((float) angles[0], (float) angles[1], (float) angles[2],
                (float) pos.x(), (float) pos.y(), (float) pos.z());
    }

    public static Channels joint(CompoundTag pose, String prefix) {
        return new Channels(pose.getFloat(prefix + "x"), pose.getFloat(prefix + "y"),
                pose.getFloat(prefix + "z"), 0, 0, 0);
    }

    public static double[][] collapseTransforms(CompoundTag pose, boolean pitchEnabled,
                                                String baseClip, double phase) {
        if (pose == null || pose.contains("handoff") || pose.getBoolean("titanTripod")
                || !pose.contains("tick", Tag.TAG_LONG)
                || !finite(pose, "pitch", "roll", "ox", "oy", "oz")) {
            throw new IllegalArgumentException("missing Bile Titan collapse root pose");
        }
        Map<String, Channels> overrides = new HashMap<>();
        overrides.put("boss", root(pose, pose.getFloat("pitch"), pitchEnabled));
        for (String key : SnapshotLegOrder.BONE_KEYS) {
            if (!finite(pose, key + "hx", key + "hy", key + "hz", key + "tx", key + "ty", key + "tz")
                    || (pose.contains(key + "mx") && !finite(pose, key + "mx", key + "my", key + "mz"))) {
                throw new IllegalArgumentException("incomplete collapse leg pose for " + key);
            }
            String prefix = LegChain.bonePrefixFor(key);
            overrides.put(prefix + "_leg1", joint(pose, key + "h"));
            overrides.put(prefix + "_leg2", pose.contains(key + "mx") ? joint(pose, key + "m") : FROZEN);
            overrides.put(prefix + "_leg3", joint(pose, key + "t"));
            overrides.put(prefix + "_leg4", FROZEN);
        }
        return ServerPose.transformsWithOverrides("bile_titan", baseClip, phase, overrides);
    }

    public static double[][] leanTransforms(CompoundTag pose, String clip, double phase) {
        if (!finite(pose, "pitch", "roll", "ox", "oy", "oz") || pose.contains("rx")
                || !pose.contains("tick", Tag.TAG_LONG)) throw new IllegalArgumentException("invalid tilt");
        for (String key : SnapshotLegOrder.BONE_KEYS) {
            if (pose.contains(key + "hx")) throw new IllegalArgumentException("mixed tilt and gait");
        }
        return ServerPose.transformsWithOverrides("bile_titan", clip, phase,
                Map.of("boss", root(pose, pose.getFloat("pitch"), true)));
    }

    public static double[][] tripodTransforms(CompoundTag pose, String clip) {
        if (!pose.getBoolean("titanTripod") || !pose.contains("tick", Tag.TAG_LONG)
                || !finite(pose, "rx", "ry", "rz")) throw new IllegalArgumentException("invalid tripod");
        Map<String, Channels> overrides = new HashMap<>();
        float x = pose.getFloat("rx"), y = pose.getFloat("ry"), z = pose.getFloat("rz");
        Vec3 offset = TitanPoseDriver.rootBonePosition(Quat.fromZyxRadians(x, y, z),
                LegKinematics.ROOT_PIVOT_MODEL_UNITS);
        overrides.put("boss", new Channels(x, y, z, (float) offset.x(), (float) offset.y(), (float) offset.z()));
        for (String key : SnapshotLegOrder.BONE_KEYS) {
            String prefix = LegChain.bonePrefixFor(key);
            int i = 1;
            for (String suffix : new String[]{"h", "m", "t"}) {
                String p = key + suffix;
                if (!finite(pose, p + "x", p + "y", p + "z"))
                    throw new IllegalArgumentException("incomplete tripod leg " + key);
                overrides.put(prefix + "_leg" + i++, joint(pose, p));
            }
            overrides.put(prefix + "_leg4", FROZEN);
        }
        return ServerPose.transformsWithOverrides("bile_titan", clip, 0.0, overrides);
    }

    public static String cutRoot(String cut) {
        if (cut.isEmpty()) return null;
        for (String key : SnapshotLegOrder.BONE_KEYS) {
            if (key.equals(cut)) return LegChain.bonePrefixFor(key) + "_leg3";
        }
        throw new IllegalArgumentException("unknown tripod cut");
    }

    private static boolean finite(CompoundTag pose, String... keys) {
        for (String key : keys) {
            if (!pose.contains(key, Tag.TAG_ANY_NUMERIC) || !Float.isFinite(pose.getFloat(key))) {
                return false;
            }
        }
        return true;
    }
}
