package com.myhd2.hd2physicslab;
public enum NativeAction {
    STOMP("animation.bile_titan.0xcaf04b3ad0568115", 5, 60),
    RAPID("animation.bile_titan.rapid_stomp", 5, 41),
    SNAP("animation.bile_titan.snap_prepare", 2, 10),
    SNAP_SPRAY("animation.bile_titan.0x4d741784542357ee", 12, 90),
    WINDUP("animation.bile_titan.0xa5f7eab244e1204f", 2, 30),
    SPRAY("animation.bile_titan.0x4d741784542357ee", 32, 110),
    PREPARE("animation.behemoth_charger.0x1c61925f16cbbabf", 5, 14),
    START("animation.behemoth_charger.0x5a32f4c9defb7fb0", 20, 25),
    BRAKE("animation.behemoth_charger.0x7ec0e6be11eb776d", 5, 30);
    public final String clip;
    private final int offset;
    private final int end;
    NativeAction(String clip, int offset, int end) {
        this.clip = clip;
        this.offset = offset;
        this.end = end;
    }
    public boolean stomp() { return this == STOMP || this == RAPID; }
    public static NativeAction first(String clip) {
        if (STOMP.clip.equals(clip)) return STOMP;
        if (RAPID.clip.equals(clip)) return RAPID;
        if (SNAP.clip.equals(clip)) return SNAP;
        if (PREPARE.clip.equals(clip)) return PREPARE;
        if (BRAKE.clip.equals(clip)) return BRAKE;
        if (WINDUP.clip.equals(clip)) return WINDUP;
        return null;
    }
    public NativeAction stage(double age) {
        if (this == SNAP && age >= SNAP.end) return SNAP_SPRAY;
        if (this == WINDUP && age >= WINDUP.end) return SPRAY;
        if (this == PREPARE && age >= PREPARE.end) return START;
        return this;
    }
    public double sample(String actual, long epoch, double visual, double length) {
        double age = visual - epoch;
        double phase = age - offset;
        return epoch >= 0 && clip.equals(actual) && Double.isFinite(length)
                && phase >= 1 && phase < length && age < end ? phase : Double.NaN;
    }
    public double visualTime(long epoch, double phase) { return epoch + offset + phase; }
    public boolean bile() { return this == WINDUP || this == SPRAY || this == SNAP || this == SNAP_SPRAY; }
}
