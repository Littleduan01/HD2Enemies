package hd2lab.body;

/**
 * One constraint row group that the XPBD solver alternates over.
 *
 * <p>Three hooks rather than one because the phases are genuinely different:
 * <ul>
 *   <li>{@link #applyForces} runs BEFORE integration and may change velocities (motors, damping);</li>
 *   <li>{@link #solve} runs AFTER integration, possibly many times, and may only change POSITIONS
 *       (XPBD corrections are positional; the velocity is recovered by differentiating them);</li>
 *   <li>{@link #storeLambda} is optional bookkeeping so a constraint with compliance can report the
 *       force it applied - which is the entire basis of the joint-load damage channel.</li>
 * </ul>
 */
public interface Constraint {

    /** Velocity phase: motors and dampers inject angular impulses. Default is a rigid joint. */
    default void applyForces(double h) {
    }

    /** One Gauss-Seidel iteration of the position rows. */
    void solve(double h);

    /** Force this constraint applied during the last substep, in the lab's torque unit. */
    default double lastForce() {
        return 0.0;
    }

    /** Clears per-substep accumulators. Called once before the iteration loop. */
    default void resetSubstep() {
    }
}
