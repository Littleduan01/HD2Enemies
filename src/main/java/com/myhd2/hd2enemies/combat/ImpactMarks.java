package com.myhd2.hd2enemies.combat;

import java.util.Arrays;

/** Per-actor snapshot. Bind coordinates on ONE Gecko cube face, independent of pose and entity id. */
public final class ImpactMarks {
    public static final int LIMIT = 96;
    public static final int MAX = LIMIT + 2;
    public static final ImpactMarks EMPTY = new ImpactMarks(new long[0]);
    private static final int UV = 511;
    private static final int LEVEL = 15;
    private static final double MERGE_RADIUS = .055; // model blocks
    private final long[] entries;
    private long[] byBone;

    // [bone name hash:32][cube * 6 + face:10][u:9][v:9][intensity:4].
    // The geometry loader rejects ambiguous bone keys. A different face never shares a wound.
    public record Contact(long location, double width, double height, boolean graze) {}

    public static Contact contact(String bone, int face, double u, double v,
                                  double width, double height, boolean graze) {
        if (face < 0 || face >= 1024 || !(width > 0 && height > 0)
                || !Double.isFinite(u + v + width + height)) return null;
        return new Contact((long)bone.hashCode() << 32 | (long)face << 22
                | Math.round(Math.clamp(u, 0, 1) * UV) << 13
                | Math.round(Math.clamp(v, 0, 1) * UV) << 4, width, height, graze);
    }

    public static int face(long value) { return (int)(value >>> 22) & 1023; }
    public static float u(long value) { return ((value >>> 13) & UV) / (float) UV; }
    public static float v(long value) { return ((value >>> 4) & UV) / (float) UV; }
    public static int depth(long value) { return (int)value & LEVEL; }

    private ImpactMarks(long[] values) {
        entries = values;
    }

    public static ImpactMarks restore(long[] values) {
        if (values.length == 0 || values.length > MAX) return EMPTY;
        for (long value : values) if (depth(value) < 1 || depth(value) > 7) return EMPTY;
        return new ImpactMarks(values.clone());
    }

    public long[] snapshot() { return entries.clone(); }
    public int size() { return entries.length; }

    /** Render-thread view, built once per changed snapshot. No renderer cache or actor reference. */
    public int first(int key) {
        if (byBone == null) {
            byBone = snapshot();
            Arrays.sort(byBone);
        }
        int start = Arrays.binarySearch(byBone, (long)key << 32);
        return start < 0 ? ~start : start;
    }

    public long at(int index) { return byBone[index]; }

    public ImpactMarks strike(Contact contact, boolean penetrated, boolean startedBleeding, boolean lethal) {
        long location = contact.location();
        int index = entries.length;
        double best = MERGE_RADIUS * MERGE_RADIUS;
        for (int i = 0; i < entries.length; ++i) {
            long prior = entries[i];
            if ((prior >>> 22) != (location >>> 22)) continue;
            double du = (u(prior) - u(location)) * contact.width();
            double dv = (v(prior) - v(location)) * contact.height();
            double d = du * du + dv * dv;
            if (d <= best) {
                best = d;
                index = i;
            }
        }
        boolean hole = penetrated && !contact.graze();
        if (index == entries.length) {
            // Starting a bleed can leave the Charger at 1 HP. Reserve that hit AND a direct kill.
            if (index >= (lethal ? MAX : startedBleeding ? LIMIT + 1 : LIMIT)) return this;
            long[] copy = Arrays.copyOf(entries, index + 1);
            copy[index] = location | (hole ? 4 : 1);
            return new ImpactMarks(copy);
        }
        int old = depth(entries[index]);
        int next = hole ? Math.clamp(old + 1, 4, 7) : old >= 3 ? old : old + 1;
        if (old == next) return this;
        long[] copy = entries.clone();
        copy[index] = (entries[index] & ~15L) | next;
        return new ImpactMarks(copy);
    }
}
