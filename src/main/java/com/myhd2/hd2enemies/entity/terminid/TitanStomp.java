package com.myhd2.hd2enemies.entity.terminid;

/** Server tick windows, including the five-tick locomotion transition. */
public enum TitanStomp {
    SINGLE(60), RAPID(41);

    public static final int FOLLOW_AT = 36;
    public static final int SNAP_TICKS = 10;
    public final int duration;

    TitanStomp(int duration) {
        this.duration = duration;
    }

    public static TitanStomp choose(double distance, boolean bothFrontFeet) {
        return bothFrontFeet && distance <= 4.5 ? RAPID : SINGLE;
    }

    public static boolean inSprayArc(double horizontal, double forward) {
        // No instant spin. The windup can track another 15 degrees before aim locks.
        return horizontal >= 4 && horizontal <= 18 && forward >= horizontal * .82;
    }

    /** Commit in advance. The second foot independently snapshots the original target. */
    public int lockTick(int strike) {
        return this == SINGLE ? 18 : strike == 1 ? 5 : 21;
    }

    public int contactTick(int strike) {
        return this == SINGLE ? 35 : strike == 1 ? 14 : 32;
    }

    public double radius() {
        return this == SINGLE ? 1.35 : 1.05;
    }

    public double falloff(double dx, double dz, double targetWidth, double scale) {
        double distance = Math.max(0, Math.hypot(dx, dz) - targetWidth * .5);
        return Math.max(0, 1 - distance / (scale * radius()));
    }

    /** One contact beat per foot. No lingering damage while the leg retracts. */
    public int swing(int age) {
        if (age == contactTick(1)) return 1;
        return this == RAPID && age == contactTick(2) ? 2 : 0;
    }

    public boolean impact(int age) {
        return swing(age) != 0;
    }
}
