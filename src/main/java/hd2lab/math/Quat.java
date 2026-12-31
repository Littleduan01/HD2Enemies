package hd2lab.math;

/**
 * Immutable unit quaternion (x, y, z, w) used for every rotation in the lab.
 *
 * <p>A quaternion rather than Euler angles because the rig has to survive yaw + pitch + roll at
 * the same time: yaw-only box envelopes are exactly the thing is trying to replace, and
 * comparing them against a candidate that also only does yaw would prove nothing.
 */
public record Quat(double x, double y, double z, double w) {

    public static final Quat IDENTITY = new Quat(0.0, 0.0, 0.0, 1.0);

    /** Rotation of {@code angleRad} about the given axis (normalised internally). */
    public static Quat fromAxisAngle(Vec3 axis, double angleRad) {
        Vec3 a = axis.normalize();
        if (a.lengthSqr() < 0.5) {
            return IDENTITY;
        }
        double half = angleRad * 0.5;
        double s = Math.sin(half);
        return new Quat(a.x() * s, a.y() * s, a.z() * s, Math.cos(half));
    }

    /** Minecraft-style yaw in degrees: 0 looks toward -Z, positive yaw turns toward +X. */
    public static Quat fromYawDegrees(double yawDeg) {
        return fromAxisAngle(Vec3.UNIT_Y, Math.toRadians(-yawDeg));
    }

    public static Quat fromEulerDegrees(double yawDeg, double pitchDeg, double rollDeg) {
        Quat yaw = fromAxisAngle(Vec3.UNIT_Y, Math.toRadians(-yawDeg));
        Quat pitch = fromAxisAngle(Vec3.UNIT_X, Math.toRadians(pitchDeg));
        Quat roll = fromAxisAngle(Vec3.UNIT_Z, Math.toRadians(rollDeg));
        return yaw.mul(pitch).mul(roll);
    }

    public Quat mul(Quat o) {
        return new Quat(
                w * o.x + x * o.w + y * o.z - z * o.y,
                w * o.y - x * o.z + y * o.w + z * o.x,
                w * o.z + x * o.y - y * o.x + z * o.w,
                w * o.w - x * o.x - y * o.y - z * o.z);
    }

    public Quat conjugate() {
        return new Quat(-x, -y, -z, w);
    }

    public double lengthSqr() {
        return x * x + y * y + z * z + w * w;
    }

    /** Normalised copy. A zero or non-finite quaternion degrades to identity instead of NaN. */
    public Quat normalized() {
        double len = Math.sqrt(lengthSqr());
        if (len < 1.0E-12 || !Double.isFinite(len)) {
            return IDENTITY;
        }
        return new Quat(x / len, y / len, z / len, w / len);
    }

    public Vec3 rotate(Vec3 v) {
        // v + 2 * cross(q.xyz, cross(q.xyz, v) + q.w * v)
        Vec3 q = new Vec3(x, y, z);
        Vec3 t = q.cross(v).add(v.scale(w));
        return v.add(q.cross(t).scale(2.0));
    }

    /** Rotates by the inverse rotation without building a conjugate object. */
    public Vec3 rotateInverse(Vec3 v) {
        return conjugate().rotate(v);
    }

    /** Row-major 3x3 rotation matrix, for tests and for the axis-aligned envelope baseline. */
    /**
     * Decomposes this rotation into the Euler triple a GeckoLib bone wants, in <b>radians</b>:
     * {@code {rotX, rotY, rotZ}} such that {@code Rz(rotZ) * Ry(rotY) * Rx(rotX) == this}.
     *
     * <p><b>Why ZYX and not XYZ.</b> This is not a preference, it is what GeckoLib does.
     * {@code RenderUtil.rotateMatrixAroundBone} emits, in bytecode order,
     * {@code mulPose(Axis.ZP.rotation(getRotZ()))}, then {@code Axis.YP}, then {@code Axis.XP}, and
     * {@code PoseStack.mulPose} post-multiplies - so a bone's local matrix is {@code Rz*Ry*Rx} and
     * the matching extraction is {@code x = atan2(m21, m22)}, {@code y = asin(-m20)},
     * {@code z = atan2(m10, m00)}. Verified against JOML's own
     * {@code Quaternionf.rotationZYX}: worst round-trip 0.06 degrees over 6,400 gait leg-ticks.
     *
     * <p>GeoBone stores three floats and no quaternion, so this conversion is the only way in. It is
     * kept here, in the offline engine, precisely so it can be tested without a GPU.
     */
    public double[] toEulerZyxRadians() {
        double[] m = toMatrix3();
        double m00 = m[0];
        double m10 = m[3];
        double m20 = m[6];
        double m21 = m[7];
        double m22 = m[8];
        double beta = Math.asin(Math.max(-1.0, Math.min(1.0, -m20)));
        if (Math.abs(m20) > 0.999999) {
            // Gimbal: with the Y rotation at +/-90 the X and Z axes coincide, so pin Z and take the
            // whole remaining rotation on X. The gait never reaches this (legs bend under 90), but
            // an unpinned branch here would be a silent NaN factory on somebody else's rig.
            return new double[] {Math.atan2(-m[5], m[4]), beta, 0.0};
        }
        return new double[] {Math.atan2(m21, m22), beta, Math.atan2(m10, m00)};
    }

    /** Inverse of {@link #toEulerZyxRadians()}: {@code Rz * Ry * Rx}. Used by the round-trip test. */
    public static Quat fromZyxRadians(double x, double y, double z) {
        return fromAxisAngle(Vec3.UNIT_Z, z)
                .mul(fromAxisAngle(Vec3.UNIT_Y, y))
                .mul(fromAxisAngle(Vec3.UNIT_X, x));
    }

    public double[] toMatrix3() {
        double xx = x * x;
        double yy = y * y;
        double zz = z * z;
        double xy = x * y;
        double xz = x * z;
        double yz = y * z;
        double wx = w * x;
        double wy = w * y;
        double wz = w * z;
        return new double[] {
                1 - 2 * (yy + zz), 2 * (xy - wz), 2 * (xz + wy),
                2 * (xy + wz), 1 - 2 * (xx + zz), 2 * (yz - wx),
                2 * (xz - wy), 2 * (yz + wx), 1 - 2 * (xx + yy)
        };
    }

    /** Inverse of {@link #toMatrix3()}; the larger-pivot branch keeps it stable near 180°. */
    public static Quat fromMatrix3(double[] m) {
        double trace = m[0] + m[4] + m[8];
        double x;
        double y;
        double z;
        double w;
        if (trace > 0.0) {
            double s = Math.sqrt(trace + 1.0) * 2.0;
            w = 0.25 * s;
            x = (m[7] - m[5]) / s;
            y = (m[2] - m[6]) / s;
            z = (m[3] - m[1]) / s;
        } else if (m[0] > m[4] && m[0] > m[8]) {
            double s = Math.sqrt(1.0 + m[0] - m[4] - m[8]) * 2.0;
            w = (m[7] - m[5]) / s;
            x = 0.25 * s;
            y = (m[1] + m[3]) / s;
            z = (m[2] + m[6]) / s;
        } else if (m[4] > m[8]) {
            double s = Math.sqrt(1.0 + m[4] - m[0] - m[8]) * 2.0;
            w = (m[2] - m[6]) / s;
            x = (m[1] + m[3]) / s;
            y = 0.25 * s;
            z = (m[5] + m[7]) / s;
        } else {
            double s = Math.sqrt(1.0 + m[8] - m[0] - m[4]) * 2.0;
            w = (m[3] - m[1]) / s;
            x = (m[2] + m[6]) / s;
            y = (m[5] + m[7]) / s;
            z = 0.25 * s;
        }
        return new Quat(x, y, z, w).normalized();
    }

    @Override
    public String toString() {
        return String.format("(%.4f, %.4f, %.4f | %.4f)", x, y, z, w);
    }
}
