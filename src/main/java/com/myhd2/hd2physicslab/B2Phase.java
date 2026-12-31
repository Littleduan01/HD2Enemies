package com.myhd2.hd2physicslab;
public final class B2Phase {
    public static final String WARRIOR_WALK = "animation.warrior.0x3a4c47e510f2e37e";
    public static final long TRANSITION_TICKS = 4;
    public static final double LENGTH_TICKS = 13.0;
    private B2Phase() {}
    public static boolean supports(String species, String forcedClip, String actualClip, double length) {
        return verifiedClip(species, forcedClip) && WARRIOR_WALK.equals(actualClip)
                && Math.abs(length - LENGTH_TICKS) < 1e-6;
    }
    static boolean verifiedClip(String species, String clip) {
        return "warrior".equals(species) && WARRIOR_WALK.equals(clip);
    }
    public static double sample(long startTick, long worldTick, double partialTick) {
        if (startTick < 0 || worldTick < startTick || !Double.isFinite(partialTick)
                || partialTick < 0.0 || partialTick > 1.0) {
            return Double.NaN;
        }
        double age = (worldTick - startTick) + partialTick - TRANSITION_TICKS;
        return age < 0.0 ? Double.NaN : age % LENGTH_TICKS;
    }
}
