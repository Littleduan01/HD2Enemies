package hd2lab.body;

import hd2lab.math.Vec;
import hd2lab.math.Vec3;

/**
 * Point-versus-plane contact with Coulomb friction, in XPBD form.
 *
 * <p><b>Why this is not {@link PlaneContact}.</b> That one is a frictionless fixture for measuring
 * an impact. M2 asks whether a leg can push a body, and without friction the answer is trivially no:
 * the foot slides and nothing is transmitted. This class carries the one thing that makes ground
 * reaction possible - a tangential budget proportional to the normal impulse.
 *
 * <p><b>The model.</b> Normal row: project the point back above the plane and accumulate
 * {@code lambdaN}. Tangential rows: pull the point back toward the anchor it had when it touched
 * down, with the accumulated tangential impulse clamped to {@code +/- mu * lambdaN}. That clamp is
 * Coulomb's law; everything else is Gauss-Seidel. The anchor is dropped when the point separates, so
 * slip is never carried across a flight phase.
 *
 * <p><b>Allocation-free</b> in {@link #solve}: the row math is doubles plus two scratch vectors.
 */
public final class FrictionContact implements Constraint {

    /** Contact is considered live until the point is this far above the plane, so a resting foot
     *  does not lose and regain its anchor every tick. */
    private static final double RELEASE_DISTANCE = 0.02;

    private final RigidBody body;
    private final Vec3 localAnchor;
    private final double planeY;
    private final double friction;

    private boolean touching;
    private double anchorX;
    private double anchorZ;

    /** A destroyed limb contributes nothing: no normal force, no friction, no support. */
    private boolean enabled = true;

    private double lambdaN;
    private double lambdaX;
    private double lambdaZ;

    private double penetration;
    /** Largest tangential residual seen this step: how far the point got from its anchor. */
    private double slip;

    private final Vec r = new Vec();
    private double pointX;
    private double pointY;
    private double pointZ;

    public FrictionContact(RigidBody body, Vec3 localAnchor, double planeY, double friction) {
        this.body = body;
        this.localAnchor = localAnchor;
        this.planeY = planeY;
        this.friction = friction;
    }

    public boolean touching() {
        return touching;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
        if (!enabled) {
            this.touching = false;
            this.lambdaN = 0.0;
            this.lambdaX = 0.0;
            this.lambdaZ = 0.0;
        }
    }

    /** World position of this contact point. Allocates - cold path only. */
    public Vec3 point() {
        updatePoint();
        return new Vec3(pointX, pointY, pointZ);
    }

    /** Current contact point, allocation-free. Valid after {@link #solve}. */
    public double pointX() {
        return pointX;
    }

    public double pointY() {
        return pointY;
    }

    public double pointZ() {
        return pointZ;
    }

    public double penetration() {
        return penetration;
    }

    public double slip() {
        return slip;
    }

    /** Normal impulse accumulated in the last substep - the friction budget's source. */
    public double normalImpulse() {
        return lambdaN;
    }

    /** Friction actually demanded as a fraction of the budget. Above 1 means it slipped. */
    public double frictionDemand() {
        if (lambdaN <= 0.0) {
            return 0.0;
        }
        return Math.hypot(lambdaX, lambdaZ) / (friction * lambdaN);
    }

    /** Forgets the current anchor. Used after a settling phase that is not part of the measurement. */
    public void resetAnchor() {
        touching = false;
        lambdaN = 0.0;
        lambdaX = 0.0;
        lambdaZ = 0.0;
        slip = 0.0;
    }

    @Override
    public void resetSubstep() {
        lambdaN = 0.0;
        lambdaX = 0.0;
        lambdaZ = 0.0;
    }

    private void updatePoint() {
        body.rotateTo(localAnchor.x(), localAnchor.y(), localAnchor.z(), r);
        pointX = body.px() + r.x;
        pointY = body.py() + r.y;
        pointZ = body.pz() + r.z;
    }

    @Override
    public void solve(double h) {
        if (!enabled) {
            return;
        }
        updatePoint();
        double c = pointY - planeY;
        if (c > RELEASE_DISTANCE) {
            touching = false;
            return;
        }
        if (!touching) {
            touching = true;
            anchorX = pointX;
            anchorZ = pointZ;
        }
        if (c < 0.0) {
            penetration = Math.max(penetration, -c);
            // gq = r x Y = (-r.z, 0, r.x)
            double gx = -r.z;
            double gz = r.x;
            double k = body.invMass() + body.invInertiaQuadratic(gx, 0.0, gz);
            if (k < 1.0E-12) {
                return;
            }
            double delta = -c / k;
            lambdaN += delta;
            body.translateBy(0.0, delta * body.invMass(), 0.0);
            body.applyAngularCorrection(gx, 0.0, gz, delta);
            updatePoint();
        }
        if (lambdaN > 0.0 && friction > 0.0) {
            double budget = friction * lambdaN;
            solveTangential(true, pointX - anchorX, budget);
            updatePoint();
            solveTangential(false, pointZ - anchorZ, budget);
            updatePoint();
            slip = Math.max(slip, Math.hypot(pointX - anchorX, pointZ - anchorZ));
        }
    }

    private void solveTangential(boolean isX, double error, double budget) {
        double gx;
        double gy;
        double gz;
        // The correction TRANSLATES ALONG THE TANGENT AXIS and rotates by invIw * gq. Translating
        // along gq instead (which is what the first version of this rewrite did) moves the foot in a
        // direction perpendicular to the one being corrected, and the cart flies: 12.9 blocks of
        // travel with no command, four creatures on their sides in a quarter of a second.
        double ex;
        double ez;
        if (isX) {
            // r x X = (0, r.z, -r.y)
            gx = 0.0;
            gy = r.z;
            gz = -r.y;
            ex = 1.0;
            ez = 0.0;
        } else {
            // r x Z = (r.y, -r.x, 0)
            gx = r.y;
            gy = -r.x;
            gz = 0.0;
            ex = 0.0;
            ez = 1.0;
        }
        double k = body.invMass() + body.invInertiaQuadratic(gx, gy, gz);
        if (k < 1.0E-12) {
            return;
        }
        double delta = -error / k;
        double current = isX ? lambdaX : lambdaZ;
        double next = Math.max(-budget, Math.min(budget, current + delta));
        double applied = next - current;
        if (isX) {
            lambdaX = next;
        } else {
            lambdaZ = next;
        }
        double w = applied * body.invMass();
        body.translateBy(ex * w, 0.0, ez * w);
        body.applyAngularCorrection(gx, gy, gz, applied);
    }
}
