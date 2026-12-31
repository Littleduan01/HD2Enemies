package hd2lab.body;

import hd2lab.math.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * The V3 solver: XPBD with small steps, rigid positional joints, explicit motor torques.
 *
 * <p>One substep is exactly the paper's order - velocity phase, integrate, solve positions, recover
 * velocity from the corrected positions. The last step is what makes it XPBD rather than plain
 * PBD: the constraints move POSITIONS, and the velocity that results is whatever those positions
 * imply. A motor therefore cannot be a position constraint without also being a velocity
 * constraint, which is why motors live in the velocity phase as clamped torques instead.
 *
 * <p>Every constant here is in the lab's one unit system (blocks, ticks, {@code dt = 1.0},
 * gravity 0.024525). Mixing in a metre per second anywhere would move every number in the M1
 * report by a factor of twenty - that mistake already happened once in the gait controller's
 * history, and it cost a day.
 */
public final class XpbdSolver {

    /** 9.81 m/s^2 over (20 ticks/s)^2. The lab integrates per tick, not per second. */
    public static final double GRAVITY_MAGNITUDE = 9.81 / 400.0;

    private final List<RigidBody> bodies = new ArrayList<>();
    private final List<Constraint> constraints = new ArrayList<>();
    private Vec3 gravity = new Vec3(0.0, -GRAVITY_MAGNITUDE, 0.0);
    private int substeps = 8;
    private int iterations = 8;
    private long steps;
    private int nonFiniteEvents;

    public void add(RigidBody body) {
        bodies.add(body);
    }

    public void add(Constraint constraint) {
        constraints.add(constraint);
    }

    public void setGravity(Vec3 gravity) {
        this.gravity = gravity;
    }

    public Vec3 gravity() {
        return gravity;
    }

    public void setSubsteps(int substeps) {
        if (substeps < 1) {
            throw new IllegalArgumentException("substeps must be >= 1");
        }
        this.substeps = substeps;
    }

    public int substeps() {
        return substeps;
    }

    public void setIterations(int iterations) {
        this.iterations = iterations;
    }

    public int iterations() {
        return iterations;
    }

    public void step(double dt) {
        double h = dt / substeps;
        for (int s = 0; s < substeps; s++) {
            for (Constraint constraint : constraints) {
                constraint.applyForces(h);
            }
            for (RigidBody body : bodies) {
                body.applyGravity(h, gravity);
                body.beginSubstep();
                body.integrate(h);
            }
            for (Constraint constraint : constraints) {
                constraint.resetSubstep();
            }
            for (int iteration = 0; iteration < iterations; iteration++) {
                for (Constraint constraint : constraints) {
                    constraint.solve(h);
                }
            }
            for (RigidBody body : bodies) {
                body.recoverVelocity(h);
            }
        }
        steps++;
        if (!allFinite()) {
            nonFiniteEvents++;
        }
    }

    public boolean allFinite() {
        for (RigidBody body : bodies) {
            if (!body.position().isFinite() || !body.velocity().isFinite()
                    || !body.angularVelocity().isFinite()
                    || !Double.isFinite(body.orientation().x()) || !Double.isFinite(body.orientation().y())
                    || !Double.isFinite(body.orientation().z()) || !Double.isFinite(body.orientation().w())) {
                return false;
            }
        }
        return true;
    }

    public int nonFiniteEvents() {
        return nonFiniteEvents;
    }

    public long steps() {
        return steps;
    }

    public double kineticEnergy() {
        double sum = 0.0;
        for (RigidBody body : bodies) {
            sum += body.kineticEnergy();
        }
        return sum;
    }

    /**
     * Potential energy relative to y = 0, in the same unit as the kinetic term. Uses the magnitude
     * of gravity, which is only correct while gravity points down - the lab never tilts it, and a
     * silently wrong energy would make the rest test a tautology.
     */
    public double potentialEnergy() {
        double g = gravity.length();
        double sum = 0.0;
        for (RigidBody body : bodies) {
            sum += body.mass() * g * body.position().y();
        }
        return sum;
    }

    public double totalEnergy() {
        return kineticEnergy() + potentialEnergy();
    }

    public List<RigidBody> bodies() {
        return bodies;
    }

    public List<Constraint> constraints() {
        return constraints;
    }
}
