package com.myhd2.hd2physicslab;

import hd2lab.creature.CreatureSnapshot;
import hd2lab.creature.SnapshotBuffer;
import hd2lab.creature.SnapshotLegOrder;
import hd2lab.creature.SnapshotSequencer;
import hd2lab.gait.LegChain;
import hd2lab.math.Quat;
import hd2lab.math.Vec3;
import hd2lab.rig.LegKinematics;
import hd2lab.rig.RootPitch;
import net.minecraft.nbt.CompoundTag;

/**
 * A04: Opt-in same-tick parity comparison between the entity-data pose tag and the
 * quantized CreatureSnapshot wire encoding. Never adds a second render delay.
 */
public final class CombatParity {
    private final SnapshotBuffer buffer = new SnapshotBuffer();
    private long sent;
    private long totalBytes;
    private double worstError;
    private double lastSwitchJump;

    void clear() {
        buffer.clear();
        sent = 0;
        totalBytes = 0;
        worstError = 0.0;
        lastSwitchJump = 0.0;
    }

    public double worstError() { return worstError; }
    public double lastSwitchJump() { return lastSwitchJump; }
    public double bytesPerSecond() { return sent == 0 ? 0.0 : CreatureSnapshot.encodedSizeBytes() * 20.0; }
    public long rejectedOutOfOrder() { return buffer.rejectedOutOfOrder(); }
    public long rejectedDuplicate() { return buffer.rejectedDuplicate(); }

    public CreatureSnapshot encode(int entityId, long serverTick, double x, double y, double z,
                                   double yawDeg, CompoundTag tag) {
        int[] joints = new int[CreatureSnapshot.JOINT_COUNT];
        for (int slot = 0; slot < SnapshotLegOrder.BONE_KEYS.size(); slot++) {
            String key = SnapshotLegOrder.BONE_KEYS.get(slot);
            if (!tag.contains(key + "hx")) continue;
            int base = slot * SnapshotLegOrder.SCALARS_PER_LEG;
            putJoint(joints, base + SnapshotLegOrder.JOINT_HIP, tag, key + "h");
            putJoint(joints, base + SnapshotLegOrder.JOINT_MID, tag, key + "m");
            putJoint(joints, base + SnapshotLegOrder.JOINT_TIBIA, tag, key + "t");
        }
        double pitchDeg = tag.getFloat("pitch");
        // Encode zero roll to match RootPitch.pitchRadiansOfBody's roll-free contract.
        Quat body = Quat.fromEulerDegrees(yawDeg, pitchDeg, 0.0);
        return new CreatureSnapshot(entityId, SnapshotSequencer.next(), serverTick,
                (float) x, (float) y, (float) z,
                (float) body.x(), (float) body.y(), (float) body.z(), (float) body.w(),
                0f, 0f, 0f, 0f, 0f, 0f,
                (byte) 1, 0, 0, 0, joints);
    }

    public double observe(LegChain chain, int entityId, long serverTick,
                          double x, double y, double z, double yawDeg, CompoundTag tag) {
        if (chain == null || tag == null || !tag.contains("flhx")) return Double.NaN;
        CreatureSnapshot snap = encode(entityId, serverTick, x, y, z, yawDeg, tag);
        if (buffer.add(snap)) {
            sent++;
            totalBytes += CreatureSnapshot.encodedSizeBytes();
        }
        CreatureSnapshot aligned = buffer.sampleAt(serverTick);
        if (aligned == null) return Double.NaN;
        double err = maxFootError(chain, x, y, z, yawDeg, tag, aligned);
        worstError = Math.max(worstError, err);
        CreatureSnapshot delayed = buffer.sample(serverTick);
        if (delayed != null) {
            lastSwitchJump = maxFootError(chain, x, y, z, yawDeg, tag, delayed);
        }
        return err;
    }

    public static double maxFootError(LegChain chain, double x, double y, double z, double yawDeg,
                                      CompoundTag tag, CreatureSnapshot snap) {
        RootPitch tagPitch = RootPitch.of(tag.getFloat("pitch"), LegKinematics.ROOT_PIVOT_BLOCKS);
        double snapPitchDeg = Math.toDegrees(RootPitch.pitchRadiansOfBody(
                new Quat(snap.quatX(), snap.quatY(), snap.quatZ(), snap.quatW())));
        RootPitch snapPitch = RootPitch.of(snapPitchDeg, LegKinematics.ROOT_PIVOT_BLOCKS);
        Vec3 root = new Vec3(x, y, z);
        Quat yaw = Quat.fromYawDegrees(yawDeg);
        double worst = 0.0;
        int[] joints = snap.jointAngles();
        for (String key : SnapshotLegOrder.BONE_KEYS) {
            if (!tag.contains(key + "hx")) continue;
            LegChain.Leg bind = chain.leg(key);
            int slot = SnapshotLegOrder.slotOf(key) * SnapshotLegOrder.SCALARS_PER_LEG;
            Vec3 a = LegKinematics.drawn(root, yaw, tagPitch, LegKinematics.ROOT_PIVOT_BLOCKS,
                    LegKinematics.sole(bind, tagZyx(tag, key + "h"), tagZyx(tag, key + "m"), tagZyx(tag, key + "t")));
            Vec3 b = LegKinematics.drawn(root, yaw, snapPitch, LegKinematics.ROOT_PIVOT_BLOCKS,
                    LegKinematics.sole(bind,
                            snapZyx(joints, slot + SnapshotLegOrder.JOINT_HIP),
                            snapZyx(joints, slot + SnapshotLegOrder.JOINT_MID),
                            snapZyx(joints, slot + SnapshotLegOrder.JOINT_TIBIA)));
            worst = Math.max(worst, a.distanceTo(b));
        }
        return worst;
    }

    private static void putJoint(int[] dst, int offset, CompoundTag tag, String prefix) {
        dst[offset] = CreatureSnapshot.quantize(tag.getFloat(prefix + "x"));
        dst[offset + 1] = CreatureSnapshot.quantize(tag.getFloat(prefix + "y"));
        dst[offset + 2] = CreatureSnapshot.quantize(tag.getFloat(prefix + "z"));
    }

    private static double[] tagZyx(CompoundTag tag, String prefix) {
        return new double[]{tag.getFloat(prefix + "x"), tag.getFloat(prefix + "y"), tag.getFloat(prefix + "z")};
    }

    private static double[] snapZyx(int[] joints, int slot) {
        return new double[]{
                CreatureSnapshot.dequantize(joints[slot]),
                CreatureSnapshot.dequantize(joints[slot + 1]),
                CreatureSnapshot.dequantize(joints[slot + 2])};
    }
}
