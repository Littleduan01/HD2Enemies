package com.myhd2.hd2enemies.combat;

/** Presentation-only progress on a Titan's exposed torso. Never participates in HP resolution. */
public final class TitanTorsoWound {
    public static final int THRESHOLD = 1000;
    private float damage;

    public float damage() { return damage; }
    public boolean severe() { return damage >= THRESHOLD; }

    public void restore(boolean open, float saved) {
        damage = open && Float.isFinite(saved) ? Math.clamp(saved, 0.0F, THRESHOLD) : 0.0F;
    }

    /** The fallback resolver, debug hits and blast transfer may supply no bone.
     * Severed limbs and ruptured sacs also route to core, but cannot deepen a torso wound. */
    public boolean record(boolean open, String part, String bone, float transferred) {
        if (!open || severe() || !"core".equals(part) || !(transferred > 0) || !Float.isFinite(transferred))
            return false;
        if (bone != null && !bone.startsWith("backplate")) return false;
        damage = Math.min(THRESHOLD, damage + transferred);
        return severe();
    }
}
