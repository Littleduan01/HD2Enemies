package com.myhd2.hd2enemies.data;

/**
 * How a species' local hit space relates to its rendered model.
 * <p>
 * These four numbers used to be baked into {@code WarriorEntity#worldToLocal}, which was
 * fine with one enemy and a trap with two: the Warrior's left/right correction is an
 * artefact of <b>that</b> rig (the source model's {@code l_*} bones end up on the player's
 * right after the renderer's 180-degree turn), and a future model exported correctly would
 * silently inherit a mirror it does not need. Making it data means each species states its
 * own convention and nobody has to remember whose bug is whose.
 * <p>
 * <b>The Warrior's values reproduce the current verified behaviour exactly.</b> Its mirror
 * is already baked into the rotation formula's sign, so {@code mirrorX = 1} means "keep
 * doing what we do today" - do not "tidy" it to -1.
 *
 * @param mirrorX       multiplier on the local X axis; {@code -1} flips left/right
 * @param mirrorZ       multiplier on the local Z axis; {@code -1} flips front/back
 * @param yawOffsetDeg  rotation added to the body yaw before converting, in degrees
 * @param scale         render scale; world offsets are divided by this to reach model space
 *                      (the renderer draws the rig this many times bigger)
 */
public record TerminidHitTransform(
        double mirrorX,
        double mirrorZ,
        double yawOffsetDeg,
        double scale
) {

    /** Warrior's verified convention: no extra mirror, no yaw offset, 1.5x render scale. */
    public static final TerminidHitTransform DEFAULT = new TerminidHitTransform(1.0, 1.0, 0.0, 1.0);

    public TerminidHitTransform {
        // A zero or negative scale would divide the hit space into nonsense; fall back to 1.
        if (scale <= 0.0) {
            scale = 1.0;
        }
        if (mirrorX == 0.0) {
            mirrorX = 1.0;
        }
        if (mirrorZ == 0.0) {
            mirrorZ = 1.0;
        }
    }
}
