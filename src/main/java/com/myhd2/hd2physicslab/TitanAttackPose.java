package com.myhd2.hd2physicslab;

import com.myhd2.hd2enemies.entity.terminid.BileTitanEntity;
import hd2lab.math.Quat;
import net.minecraft.nbt.CompoundTag;

import java.util.HashMap;
import java.util.Map;

/** Per-entity server-authored joint rotations. Gameplay never consumes client bone data. */
public final class TitanAttackPose {
    private static final String[] BONES = {"head", "l_front_leg1", "l_front_leg2", "l_front_leg3",
            "r_front_leg1", "r_front_leg2", "r_front_leg3"};
    private record Frame(long tick, Map<String, M55Pose.Channels> channels, Map<String, M55Pose.Channels> next) {}
    // Ordinary shots allow one tick of skew. Retain the interpolation endpoints too.
    private final Frame[] history = new Frame[5];
    private Frame latest;

    public void clear() {
        java.util.Arrays.fill(history, null);
        latest = null;
    }

    public static M55Pose.Channels rotation(Quat q) {
        var a = q.toEulerZyxRadians();
        return new M55Pose.Channels((float) a[0], (float) a[1], (float) a[2], 0, 0, 0);
    }

    public static CompoundTag pack(long tick, Map<String, M55Pose.Channels> pose) {
        return pack(tick, pose, Map.of());
    }

    public static CompoundTag pack(long tick, Map<String, M55Pose.Channels> pose,
                                   Map<String, M55Pose.Channels> next) {
        var tag = new CompoundTag();
        if (pose.isEmpty()) return tag;
        tag.putLong("t", tick);
        tag.putIntArray("r", encode(pose));
        if (!next.isEmpty()) tag.putIntArray("n", encode(next));
        return tag;
    }

    private static int[] encode(Map<String, M55Pose.Channels> pose) {
        int[] bits = new int[1 + pose.size() * 3];
        int cursor = 1;
        for (int i = 0; i < BONES.length; i++) {
            var joint = pose.get(BONES[i]);
            if (joint == null) continue;
            bits[0] |= 1 << i;
            bits[cursor++] = Float.floatToIntBits(joint.rx());
            bits[cursor++] = Float.floatToIntBits(joint.ry());
            bits[cursor++] = Float.floatToIntBits(joint.rz());
        }
        if (cursor != bits.length) throw new IllegalArgumentException("Unmapped attack joint");
        return bits;
    }

    public void accept(CompoundTag tag) {
        if (tag.isEmpty()) {
            clear();
            return;
        }
        long tick = tag.getLong("t");
        var joints = decode(tag.getIntArray("r"));
        if (latest != null && (tick < latest.tick || tick > latest.tick + 1)) clear();
        latest = new Frame(tick, joints, tag.contains("n") ? decode(tag.getIntArray("n")) : Map.of());
        history[Math.floorMod(tick, history.length)] = latest;
    }

    private static Map<String, M55Pose.Channels> decode(int[] values) {
        if (values.length < 4 || values.length > 22 || (values[0] & ~127) != 0
                || 3 * Integer.bitCount(values[0]) + 1 != values.length) {
            return Map.of();
        }
        var joints = new HashMap<String, M55Pose.Channels>();
        int cursor = 1;
        for (int i = 0; i < BONES.length; i++) {
            if ((values[0] & (1 << i)) == 0) continue;
            float x = Float.intBitsToFloat(values[cursor++]);
            float y = Float.intBitsToFloat(values[cursor++]);
            float z = Float.intBitsToFloat(values[cursor++]);
            if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) {
                return Map.of();
            }
            joints.put(BONES[i], new M55Pose.Channels(x, y, z, 0, 0, 0));
        }
        return Map.copyOf(joints);
    }

    public Map<String, M55Pose.Channels> sample(double visual) {
        if (latest == null || !Double.isFinite(visual)) return Map.of();
        long tick = (long) Math.floor(visual);
        if (tick > latest.tick) {
            if (tick - latest.tick > 2) return Map.of();
            return latest.next.isEmpty() ? latest.channels : latest.next;
        }
        var a = history[Math.floorMod(tick, history.length)];
        if (a == null || a.tick != tick) return Map.of();
        // Both renderer and hit replay use the exact endpoints sent at tick t.
        // Replacing the preview with a later server sample would change historical shots.
        if (visual == tick || a.next.isEmpty()) return a.channels;
        var result = new HashMap<String, M55Pose.Channels>();
        a.channels.forEach((key, value) -> {
            var to = a.next.get(key);
            result.put(key, to == null ? value : TitanHandoff.mix(value, to, visual - tick));
        });
        return result;
    }

    static double[][] transforms(BileTitanEntity titan, String clip, double phase, double visual) {
        var pose = titan.attackPose().sample(visual);
        return pose.isEmpty() ? ServerPose.oneShotTransforms("bile_titan", clip, phase, null)
                : ServerPose.transformsWithOverrides("bile_titan", clip, phase, pose);
    }
}
