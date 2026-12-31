package hd2lab.body;

import hd2lab.math.Vec;
import hd2lab.math.Vec3;

/**
 * A revolute joint: two ball joints a short distance apart, plus an angle limit and a motor.
 *
 * <p><b>Axis.</b> Callers pass the axis in A's local frame. B is assumed to be assembled with the
 * same axis, which is what "the leg hangs straight down at t = 0" means.
 *
 * <p><b>The angle is measured, never stored.</b> {@link #angle()} decomposes the relative rotation
 * {@code qA^-1 * qB} and projects it onto the axis. A joint that reported "I am at 12 degrees" from
 * its own integrator would keep saying so after the solver had bent it, and the solver's answer is
 * the authoritative one.
 *
 * <p><b>The motor is an explicit clamped PD torque, not a position constraint.</b> A real limb
 * muscle applies torque and lets the body decide where it ends up, and a torque has a closed-form
 * step response, so the test can predict the rise time analytically.
 *
 * <p><b>Allocation-free</b> in {@link #solve} and {@link #applyForces}.
 */
public final class HingeJoint implements Constraint {

    private final RigidBody a;
    private final RigidBody b;
    private final Vec3 axisLocal;
    private final BallJoint low;
    private final BallJoint high;

    private boolean limitsEnabled;
    private double minAngle = -Math.PI;
    private double maxAngle = Math.PI;

    private boolean motorEnabled;
    private double targetAngle;
    private double stiffness;
    private double damping;
    private double maxTorque;

    private double lastTorque;
    private double limitLambda;
    private boolean compliantDriveEnabled;
    private double compliantTarget;
    private final AngularDrive compliantDrive = new AngularDrive();

    private final Vec worldAxis = new Vec();

    private HingeJoint(RigidBody a, RigidBody b, Vec3 axisLocal, BallJoint low, BallJoint high) {
        this.a = a;
        this.b = b;
        this.axisLocal = axisLocal;
        this.low = low;
        this.high = high;
    }

    /**
     * Builds a hinge at the coincident pair ({@code anchorA} on A, {@code anchorB} on B), with the
     * two ball joints offset by {@code separation} along the axis.
     *
     * <p>Both pairs must be coincident at assembly, so the offsets are applied to BOTH bodies with
     * the same sign. Getting this asymmetric makes the joint demand a rotation the geometry cannot
     * satisfy, and the solver answers with a permanent torque.
     */
    public static HingeJoint of(RigidBody a, Vec3 anchorA, RigidBody b, Vec3 anchorB, Vec3 axis,
            double separation) {
        Vec3 ax = axis.normalize();
        Vec3 half = ax.scale(separation * 0.5);
        BallJoint low = new BallJoint(a, anchorA.add(half), b, anchorB.add(half));
        BallJoint high = new BallJoint(a, anchorA.sub(half), b, anchorB.sub(half));
        return new HingeJoint(a, b, ax, low, high);
    }

    // ---------------------------------------------------------------- motor / limits

    public HingeJoint motor(double target, double stiffness, double damping, double maxTorque) {
        compliantDriveEnabled = false;
        compliantDrive.reset();
        this.motorEnabled = true;
        this.targetAngle = target;
        this.stiffness = stiffness;
        this.damping = damping;
        this.maxTorque = maxTorque;
        return this;
    }

    public void setTarget(double target) {
        this.targetAngle = target;
        this.compliantTarget = target;
    }

    /** Enables a compliant XPBD position drive, independent of the legacy torque PD motor. */
    public HingeJoint drive(double target, double stiffness, double maxTorque) {
        compliantTarget = target;
        compliantDrive.configure(stiffness, maxTorque);
        compliantDrive.reset();
        compliantDriveEnabled = true;
        motorEnabled = false;
        lastTorque = 0.0;
        return this;
    }

    public void disableMotor() {
        motorEnabled = false;
        compliantDriveEnabled = false;
        compliantDrive.reset();
        lastTorque = 0.0;
    }

    public HingeJoint limits(double min, double max) {
        this.limitsEnabled = true;
        this.minAngle = min;
        this.maxAngle = max;
        return this;
    }

    public boolean motorEnabled() {
        return motorEnabled || compliantDriveEnabled;
    }

    public double targetAngle() {
        return compliantDriveEnabled ? compliantTarget : targetAngle;
    }

    public double maxTorque() {
        return compliantDriveEnabled ? compliantDrive.maxTorque() : maxTorque;
    }

    public double stiffness() {
        return compliantDriveEnabled ? compliantDrive.stiffness() : stiffness;
    }

    public double damping() {
        return damping;
    }

    public RigidBody bodyA() {
        return a;
    }

    public RigidBody bodyB() {
        return b;
    }

    // ---------------------------------------------------------------- measurement

    /** Signed relative angle about the axis, radians, in (-pi, pi]. Allocation-free. */
    public double angle() {
        double ax = a.qx();
        double ay = a.qy();
        double az = a.qz();
        double aw = a.qw();
        // qRel = conj(qA) * qB
        double bx = b.qx();
        double by = b.qy();
        double bz = b.qz();
        double bw = b.qw();
        double rx = aw * bx - ax * bw - ay * bz + az * by;
        double ry = aw * by + ax * bz - ay * bw - az * bx;
        double rz = aw * bz - ax * by + ay * bx - az * bw;
        double rw = aw * bw + ax * bx + ay * by + az * bz;
        double projection = rx * axisLocal.x() + ry * axisLocal.y() + rz * axisLocal.z();
        return 2.0 * Math.atan2(projection, rw);
    }

    /** World-space hinge axis, written into the shared scratch vector. */
    private Vec worldAxis() {
        a.rotateTo(axisLocal.x(), axisLocal.y(), axisLocal.z(), worldAxis);
        return worldAxis;
    }

    private double relativeAxialVelocity(Vec axis) {
        return axis.x * (b.wx() - a.wx()) + axis.y * (b.wy() - a.wy()) + axis.z * (b.wz() - a.wz());
    }

    /** Torque the motor applied during the last substep, in mass*block^2/tick^2. */
    @Override
    public double lastForce() {
        return compliantDriveEnabled ? compliantDrive.lastTorque() : lastTorque;
    }

    public double limitForce() {
        return limitLambda;
    }

    // ---------------------------------------------------------------- solver

    @Override
    public void resetSubstep() {
        limitLambda = 0.0;
        compliantDrive.reset();
    }

    @Override
    public void applyForces(double h) {
        if (!motorEnabled) {
            lastTorque = 0.0;
            return;
        }
        Vec axis = worldAxis();
        double torque = stiffness * (targetAngle - angle()) - damping * relativeAxialVelocity(axis);
        if (maxTorque > 0.0) {
            torque = Math.max(-maxTorque, Math.min(maxTorque, torque));
        }
        lastTorque = torque;
        a.applyAngularImpulseD(-axis.x * torque * h, -axis.y * torque * h, -axis.z * torque * h);
        b.applyAngularImpulseD(axis.x * torque * h, axis.y * torque * h, axis.z * torque * h);
    }

    @Override
    public void solve(double h) {
        low.solve(h);
        high.solve(h);
        solveLimit();
        if (compliantDriveEnabled) {
            Vec axis = worldAxis();
            compliantDrive.solve(a, b, -axis.x, -axis.y, -axis.z,
                    axis.x, axis.y, axis.z, angle() - compliantTarget, h);
        }
    }

    /**
     * One-sided angle limit, solved as a projection.
     *
     * <p>Only one direction is ever corrected, so there is no lambda accumulation to get wrong: an
     * angle inside the range produces no row at all, and an angle outside it is projected back onto
     * the boundary. The limit is perfectly inelastic - a knee stops, it does not bounce.
     */
    private void solveLimit() {
        if (!limitsEnabled) {
            return;
        }
        double theta = angle();
        double c;
        if (theta > maxAngle) {
            c = theta - maxAngle;
        } else if (theta < minAngle) {
            c = theta - minAngle;
        } else {
            return;
        }
        Vec axis = worldAxis();
        double k = a.invInertiaQuadratic(axis.x, axis.y, axis.z)
                + b.invInertiaQuadratic(axis.x, axis.y, axis.z);
        if (k < 1.0E-12) {
            return;
        }
        double lambda = -c / k;
        a.applyAngularCorrection(-axis.x, -axis.y, -axis.z, lambda);
        b.applyAngularCorrection(axis.x, axis.y, axis.z, lambda);
        limitLambda += Math.abs(lambda);
    }

    /** Worst anchor residual of the two ball joints, in blocks - the joint's own error metric. */
    public double residual() {
        return Math.max(low.residual(), high.residual());
    }
}
