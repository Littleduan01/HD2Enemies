package com.myhd2.hd2enemies.combat;

/**
 * Per-actor marks for the four armour zones. This consumes the effective damage from
 * TerminidDamagePipeline and never changes damage, penetration, part HP or onDestroyed.
 * Two visual bits per zone: intact (00), breach (01), shattered (11).
 * Only the high spare bits of the render/pose key use this convention. The gameplay
 * broken mask, including all 57 Titan entries, is always a separate value.
 */
public final class CarapaceState {
    public static final int REAR_LEFT = 0, REAR_RIGHT = 1, CHEST_LEFT = 2, CHEST_RIGHT = 3;
    public static final int SLOTS = 4;
    private final float[] absorbed = new float[SLOTS];
    private int bits;

    public static String plate(int zone) {
        return zone >= CHEST_LEFT ? "torso_armor" : "rear_armor";
    }

    public static String id(int zone) {
        return plate(zone) + ((zone & 1) == 0 ? "_l" : "_r");
    }

    public static long flag(int zone, boolean heavy) {
        return 1L << (56 + 2 * zone + (heavy ? 1 : 0));
    }

    /** Bone identity wins over contact X, which can cross the midline during a roll. */
    public static int zone(String part, String bone, double modelX) {
        boolean chest = "torso_armor".equals(part);
        boolean rear = "rear_armor".equals(part);
        if (bone != null) {
            // A shot through the breach, or into surviving shell after its shared
            // pool ran out, is credited to core but still belongs to this zone.
            if ("core".equals(part)) {
                chest = bone.startsWith("backplate") || bone.startsWith("thorax_ribs")
                        || bone.startsWith("shield1_") || bone.startsWith("shield2_");
                rear = bone.startsWith("shield3_") || bone.startsWith("shield4_")
                        || bone.startsWith("shield5_") || bone.startsWith("shield6_");
            }
            if (bone.endsWith("_l") || bone.contains("_l_shell") || bone.contains("_l__")) modelX = 1;
            if (bone.endsWith("_r") || bone.contains("_r_shell") || bone.contains("_r__")) modelX = -1;
        }
        if (!chest && !rear) return -1;
        return (chest ? CHEST_LEFT : REAR_LEFT) + (modelX < 0 ? 1 : 0);
    }

    public byte bits() { return (byte) bits; }
    public float absorbed(int zone) { return absorbed[zone]; }

    /** First penetrating hit opens a small wound. Full per-side accumulation shatters it. */
    public void strike(int zone, float dealt, float capacity, boolean justBroken) {
        if (!(dealt > 0) || !Float.isFinite(dealt) || !(capacity > 0) || !Float.isFinite(capacity)) return;
        absorbed[zone] = justBroken ? capacity : Math.min(capacity, absorbed[zone] + dealt);
        bits |= (absorbed[zone] >= capacity ? 3 : 1) << (2 * zone);
    }

    public void reset(int zone) {
        absorbed[zone] = 0;
        bits &= ~(3 << (2 * zone));
    }

    public static int tier(byte flags, int zone) {
        int pair = (Byte.toUnsignedInt(flags) >>> (2 * zone)) & 3;
        return pair == 0 ? 0 : pair == 1 ? 1 : 2;
    }
}
