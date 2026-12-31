package com.myhd2.hd2enemies.surface;

/**
 * Where a player stands relative to a carrier's back.
 *
 * <p><b>Not a boolean.</b> The research report and the work order both call this out, and
 * the reason is the jump: with only {@code onBack}, a player who jumps is still "on the back"
 * on the next tick (they are 0.12 blocks above the surface), so the system snaps them back
 * down and jumping is impossible. {@code AIRBORNE_FROM_SURFACE} plus a re-acquire cooldown is
 * what makes a jump a jump.
 */
public enum RideMode {
    /** Not on and not near a surface. */
    NONE,
    /** Inside the carrier's search volume but not yet standing on a patch. */
    CANDIDATE,
    /** Standing on a patch. The only mode that costs a per-tick update. */
    SUPPORTED,
    /** Jumped off. Cannot re-acquire until the cooldown expires, so the jump is not undone. */
    AIRBORNE_FROM_SURFACE,
    /** Thrown off by a shake, a crash or an eject. Also has a cooldown. */
    FORCED_DETACH
}
