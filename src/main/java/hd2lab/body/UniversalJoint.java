package hd2lab.body;

import hd2lab.math.Vec;
import hd2lab.math.Vec3;

/** Two-axis joint: coincident pivots, one orthogonality row, and two measured angular drives. */
public final class UniversalJoint implements Constraint {
    private final RigidBody a;
    private final RigidBody b;
    private final Vec3 first;
    private final Vec3 second;
    private final Vec3 cross;
    private final BallJoint pivot;
    private final Vec aFirst = new Vec();
    private final Vec aSecond = new Vec();
    private final Vec aCross = new Vec();
    private final Vec bFirst = new Vec();
    private final Vec bSecond = new Vec();
    private final Vec bCross = new Vec();
    private final AngularDrive firstDrive = new AngularDrive();
    private final AngularDrive secondDrive = new AngularDrive();
    private boolean motorEnabled;
    private double firstTarget;
    private double secondTarget;

    private UniversalJoint(RigidBody a, Vec3 anchorA, RigidBody b, Vec3 anchorB,
            Vec3 firstAxis, Vec3 secondAxis) {
        this.a = a;
        this.b = b;
        this.first = firstAxis;
        this.second = secondAxis;
        this.cross = firstAxis.cross(secondAxis);
        this.pivot = new BallJoint(a, anchorA, b, anchorB);
    }

    /** Axes are local coordinates of both bodies in the neutral assembled pose. */
    public static UniversalJoint of(RigidBody a, Vec3 anchorA, RigidBody b, Vec3 anchorB,
            Vec3 firstAxis, Vec3 secondAxis) {
        if (a == null || b == null || anchorA == null || anchorB == null
                || firstAxis == null || secondAxis == null) {
            throw new IllegalArgumentException("joint bodies, anchors, and axes are required");
        }
        if (Math.abs(firstAxis.lengthSqr() - 1.0) > 1.0E-8
                || Math.abs(secondAxis.lengthSqr() - 1.0) > 1.0E-8)
            throw new IllegalArgumentException("axes must be unit directions");
        Vec3 f = firstAxis.normalize(), s = secondAxis.normalize();
        if (a == b) {
            throw new IllegalArgumentException("universal joint requires distinct bodies");
        }
        if (f.lengthSqr() < 0.99 || s.lengthSqr() < 0.99 || Math.abs(f.dot(s)) > 1.0E-8) {
            throw new IllegalArgumentException("axes must be perpendicular unit directions");
        }
        return new UniversalJoint(a, anchorA, b, anchorB, f, s);
    }

    public UniversalJoint drive(double firstTarget, double secondTarget, double stiffness,
            double maxTorque) {
        this.firstTarget = firstTarget;
        this.secondTarget = secondTarget;
        motorEnabled = true;
        firstDrive.configure(stiffness, maxTorque);
        secondDrive.configure(stiffness, maxTorque);
        return this;
    }

    public void setTargets(double first, double second) {
        firstTarget = first;
        secondTarget = second;
    }

    public void disableMotor() {
        motorEnabled = false;
        firstDrive.reset();
        secondDrive.reset();
    }

    public boolean motorEnabled() {
        return motorEnabled;
    }

    RigidBody child() {
        return b;
    }

    public double firstAngle() {
        axes();
        return Math.atan2(dot(bSecond, aCross), dot(bSecond, aSecond));
    }

    public double secondAngle() {
        axes();
        return Math.atan2(dot(aFirst, bCross), dot(aFirst, bFirst));
    }

    /** Position error between the joint anchors, in blocks. */
    public double residual() {
        return pivot.residual();
    }

    /** Signed axis orthogonality error, aFirst dot bSecond. */
    public double axisError() {
        axes();
        return dot(aFirst, bSecond);
    }

    @Override
    public void resetSubstep() {
        firstDrive.reset();
        secondDrive.reset();
    }

    @Override
    public void solve(double h) {
        pivot.solve(h);
        axes();
        // C = aFirst . bSecond. Its gradients are -(bSecond x aFirst) on A and
        // +(bSecond x aFirst) on B, maintaining axis orthogonality without a carrier body.
        double gx = bSecond.y * aFirst.z - bSecond.z * aFirst.y;
        double gy = bSecond.z * aFirst.x - bSecond.x * aFirst.z;
        double gz = bSecond.x * aFirst.y - bSecond.y * aFirst.x;
        double c = dot(aFirst, bSecond);
        double k = a.invInertiaQuadratic(-gx, -gy, -gz)
                + b.invInertiaQuadratic(gx, gy, gz);
        if (k > 1.0E-12) {
            double lambda = -c / k;
            a.applyAngularCorrection(-gx, -gy, -gz, lambda);
            b.applyAngularCorrection(gx, gy, gz, lambda);
        }
        if (motorEnabled) {
            axes();
            double angle1 = Math.atan2(dot(bSecond, aCross), dot(bSecond, aSecond));
            double angle2 = Math.atan2(dot(aFirst, bCross), dot(aFirst, bFirst));
            // First rotation is about A's first axis; the second is about B's second axis.
            firstDrive.solve(a, b, -aFirst.x, -aFirst.y, -aFirst.z, aFirst.x, aFirst.y,
                    aFirst.z, wrap(angle1 - firstTarget), h);
            secondDrive.solve(a, b, -bSecond.x, -bSecond.y, -bSecond.z, bSecond.x,
                    bSecond.y, bSecond.z, wrap(angle2 - secondTarget), h);
        }
    }

    private void axes() {
        a.rotateTo(first.x(), first.y(), first.z(), aFirst);
        a.rotateTo(second.x(), second.y(), second.z(), aSecond);
        a.rotateTo(cross.x(), cross.y(), cross.z(), aCross);
        b.rotateTo(first.x(), first.y(), first.z(), bFirst);
        b.rotateTo(second.x(), second.y(), second.z(), bSecond);
        b.rotateTo(cross.x(), cross.y(), cross.z(), bCross);
    }
    private static double dot(Vec x, Vec y) {
        return x.x * y.x + x.y * y.y + x.z * y.z;
    }

    private static double wrap(double angle) {
        while (angle > Math.PI) {
            angle -= 2.0 * Math.PI;
        }
        while (angle < -Math.PI) {
            angle += 2.0 * Math.PI;
        }
        return angle;
    }
}
