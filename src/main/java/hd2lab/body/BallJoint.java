package hd2lab.body;

import hd2lab.math.Vec;
import hd2lab.math.Vec3;

/**
 * A ball joint: one point on A and one point on B are made to coincide. Three positional rows.
 *
 * <p>This is the only joint primitive in V3/V4. A hinge is built from TWO of these a short distance
 * apart along the axis: a double ball joint kills exactly five of the six relative degrees of
 * freedom, leaving rotation about the shared axis - that IS a revolute joint.
 *
 * <p><b>Allocation-free.</b> The row math is done in doubles with three scratch vectors owned by
 * this joint. The previous version allocated ~14 {@link Vec3} records per row, which is where the
 * measured 4.6 MB/tick for four creatures came from.
 */
public final class BallJoint implements Constraint {

    private final RigidBody a;
    private final RigidBody b;
    private final Vec3 anchorA;
    private final Vec3 anchorB;

    private final Vec ra = new Vec();
    private final Vec rb = new Vec();

    public BallJoint(RigidBody a, Vec3 anchorA, RigidBody b, Vec3 anchorB) {
        this.a = a;
        this.anchorA = anchorA;
        this.b = b;
        this.anchorB = anchorB;
    }

    public RigidBody bodyA() {
        return a;
    }

    public RigidBody bodyB() {
        return b;
    }

    /** Distance between the two anchors in blocks. Zero for a satisfied joint. Cold path. */
    public double residual() {
        return b.worldPoint(anchorB).distanceTo(a.worldPoint(anchorA));
    }

    @Override
    public void solve(double h) {
        for (int axis = 0; axis < 3; axis++) {
            a.rotateTo(anchorA.x(), anchorA.y(), anchorA.z(), ra);
            b.rotateTo(anchorB.x(), anchorB.y(), anchorB.z(), rb);
            double c;
            double gax;
            double gay;
            double gaz;
            double gbx;
            double gby;
            double gbz;
            if (axis == 0) {
                c = (b.px() + rb.x) - (a.px() + ra.x);
                // gqA = -(rA x ex) = (0, -rA.z, rA.y); gqB = +(rB x ex)
                gax = 0.0;
                gay = -ra.z;
                gaz = ra.y;
                gbx = 0.0;
                gby = rb.z;
                gbz = -rb.y;
            } else if (axis == 1) {
                c = (b.py() + rb.y) - (a.py() + ra.y);
                gax = ra.z;
                gay = 0.0;
                gaz = -ra.x;
                gbx = -rb.z;
                gby = 0.0;
                gbz = rb.x;
            } else {
                c = (b.pz() + rb.z) - (a.pz() + ra.z);
                gax = -ra.y;
                gay = ra.x;
                gaz = 0.0;
                gbx = rb.y;
                gby = -rb.x;
                gbz = 0.0;
            }
            double k = a.invMass() + a.invInertiaQuadratic(gax, gay, gaz)
                    + b.invMass() + b.invInertiaQuadratic(gbx, gby, gbz);
            if (k < 1.0E-12) {
                continue;
            }
            double lambda = -c / k;
            double ma = a.invMass();
            double mb = b.invMass();
            if (axis == 0) {
                a.translateBy(-lambda * ma, 0.0, 0.0);
                b.translateBy(lambda * mb, 0.0, 0.0);
            } else if (axis == 1) {
                a.translateBy(0.0, -lambda * ma, 0.0);
                b.translateBy(0.0, lambda * mb, 0.0);
            } else {
                a.translateBy(0.0, 0.0, -lambda * ma);
                b.translateBy(0.0, 0.0, lambda * mb);
            }
            a.applyAngularCorrection(gax, gay, gaz, lambda);
            b.applyAngularCorrection(gbx, gby, gbz, lambda);
        }
    }
}
