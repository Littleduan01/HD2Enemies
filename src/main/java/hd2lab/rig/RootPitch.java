package hd2lab.rig;

import hd2lab.math.Quat;
import hd2lab.math.Vec3;

/**
 * The contract for drawing a body that is <b>pitched</b>, in the one place both the harness and the
 * client can reach.
 *
 * <p><b>What the engine does, and therefore what the client must do.</b> The gait rotates the whole
 * creature about its ROOT - the model origin, at the ground - and then solves the legs from the pitched
 * hips. The pose channel publishes each joint's rotation <i>in creature space</i>, i.e. with the root
 * rotation divided out. On the client, Minecraft places the model at the entity position and rotates it
 * by the entity's yaw only. So unless the client rotates the root by the pitch as well, every drawn
 * point is the pitched point turned back: a front foot (1.5 blocks forward, 4.5 below the root) is
 * drawn about 1.6 blocks up and back, and a rear foot is drawn down and forward.
 *
 * <p>That is not a subtle error, and it was reported from the live session on 2026-10-24 in exactly
 * those terms - "the front legs hang in the air and the rear ones go through the step". It is also what
 * {@link #posX()} exists for: the mesh's root bone ({@code boss}) is pivoted 4.671 blocks above the
 * model origin, so rotating THAT bone rotates about the hips, not about the root, and swings the feet
 * by a further 1.9 blocks. The offset {@code (R - I) * pivot} moves the rotation's centre onto the
 * model origin, and then the bone rotation is exactly the engine's root rotation.
 *
 * <p>The hips need nothing: their published rotations are already relative to the pitched root, and
 * dividing the pitch out of them again would cancel the tilt for the legs while the torso kept it.
 *
 * <p>The rotation order assumed here - position offset, then rotate about the bone's own pivot - is
 * GeckoLib's ({@code RenderUtil.rotateMatrixAroundBone}: translate to the pivot, rotate, translate
 * back), and {@code PosePitchTests} checks the whole composition against the engine's own solved
 * contacts on a stair walk. Whether GeckoLib applies it in that order is a live observation; the live
 * pose keeps a switch for that reason.
 *
 * <p>Units are whatever the caller uses consistently: the harness passes blocks (the leg chain is in
 * blocks), the client passes model units (a GeckoLib bone's pivot and position are both model units).
 */
public record RootPitch(double degrees, Quat rotation, Quat inverse, double posX, double posY,
                        double posZ) {

    /**
     * @param pitchDeg positive is nose-up, the same sign {@code GaitController#pitchDegrees()} reports
     * @param pivot    the root bone's pivot, in the caller's units
     */
    public static RootPitch of(double pitchDeg, Vec3 pivot) {
        Quat rotation = Quat.fromEulerDegrees(0.0, pitchDeg, 0.0);
        // (R - I) * pivot: the offset that turns "rotate about the bone's pivot" into "rotate about the
        // model origin", which is where the engine's root is. Zero at zero pitch, which is why a level
        // body needs none of this.
        Vec3 pos = rotation.rotate(pivot).sub(pivot);
        return new RootPitch(pitchDeg, rotation, rotation.conjugate(), pos.x(), pos.y(), pos.z());
    }

    public static RootPitch none() {
        return new RootPitch(0.0, Quat.IDENTITY, Quat.IDENTITY, 0.0, 0.0, 0.0);
    }

    /**
     * The root pitch for a body quaternion, for the channel that carries the rotation instead of the
     * angle.
     *
     * @param body  the snapshot's body rotation: yaw about Y and pitch about X, no roll
     * @param pivot the root bone's pivot, in the caller's units
     */
    public static RootPitch fromBodyQuaternion(Quat body, Vec3 pivot) {
        return of(Math.toDegrees(pitchRadiansOfBody(body)), pivot);
    }

    /**
     * The pitch of a body rotation that is {@code Ry(yaw) * Rx(pitch)} - <b>for any yaw</b>.
     *
     * <p><b>Why this is not {@code toEulerZyxRadians()[0]}.</b> That triple is the ZYX decomposition of
     * the whole rotation, which is not unique: for a body turned more than 90 degrees about Y, the
     * decomposition puts the leftover half turn into X and Z, so its X component is
     * {@code pitch +/- 180} - the same rotation, expressed as an upside-down root. The client applied
     * exactly that, which meant R1c's snapshot path drew the model root rotated 180 degrees whenever the
     * creature walked in the northern half-plane (measured over yaw -180..180 x pitch -30..30: worst
     * error 180.00 degrees at yaw -180). It is invisible on a level body walking the one heading a test
     * happens to use, and it is a 9-block foot error when it is not.
     *
     * <p>With roll known to be zero the pitch can be recovered exactly: writing
     * {@code R = Ry(a)Rx(p)}, the first column is {@code (cos a, 0, -sin a)} and the two rows that
     * carry {@code p} are {@code (cos a sin p, cos a cos p)} and {@code (sin a sin p, sin a cos p)}.
     * Whichever of {@code cos a} / {@code sin a} is the larger is used, scaled to positive, so the
     * division never happens near zero.
     */
    public static double pitchRadiansOfBody(Quat body) {
        double[] m = body.normalized().toMatrix3();
        // m is row-major: m[0]=m00 m[1]=m01 m[2]=m02 m[6]=m20 m[7]=m21 m[8]=m22.
        if (Math.abs(m[0]) >= Math.abs(m[6])) {
            double sign = Math.signum(m[0]);
            return Math.atan2(m[7] * sign, m[8] * sign);
        }
        double sign = -Math.signum(m[6]);
        return Math.atan2(m[1] * sign, m[2] * sign);
    }

    public boolean isIdentity() {
        return Math.abs(degrees) < 1.0E-9;
    }
}
