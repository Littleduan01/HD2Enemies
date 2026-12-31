package hd2lab.body;

/** Moves the target torso over the surviving feet using only the leg joint drives. */
public final class TripodStance {
    private static final double SHIFT_PER_TICK = 0.035;
    private static final double LOSS_DIP = 0.10;
    private static final double LOSS_LEAN = Math.toRadians(2.8);
    public static final int WALK_TICKS = TripodWalk.TICKS;
    public static final int SETTLE_TICKS = 200;
    /** Velocity feedback in ticks. A stationary setpoint alone overshoots and unloads the third foot. */
    static final double VELOCITY_LEAD = 8.0;

    private final TripodRig rig;
    private int destroyedCount;
    private int failedLeg = -1;
    private int settleTicks;
    private TripodWalk walk;
    private double targetX;
    private double targetZ;
    private double stanceX;
    private double stanceZ;

    public TripodStance(TripodRig rig) {
        this.rig = rig;
    }

    public void destroy(int legIndex) {
        TripodRig.Leg leg = rig.legs.get(legIndex);
        if (leg.destroyed()) {
            return;
        }
        if (walk != null) {
            walk.stopAirSwing();
            walk = null;
        }
        leg.destroy();
        destroyedCount++;
        settleTicks = 0;
        if (destroyedCount == 1) {
            failedLeg = legIndex;
            // Centroid of the three nominal footholds. The detached contact is excluded at once,
            // regardless of whether the other contacts have a normal impulse in this substep.
            targetX = -leg.hipLocal.x() / 3.0;
            targetZ = -leg.hipLocal.z() / 3.0;
        }
    }

    public void step() {
        if (walk != null) {
            walk.step();
            return;
        }
        if (destroyedCount == 1) {
            stanceX = approach(stanceX, targetX, SHIFT_PER_TICK);
            stanceZ = approach(stanceZ, targetZ, SHIFT_PER_TICK);
            double correctedX = stanceX - VELOCITY_LEAD * rig.torso.vx();
            double correctedZ = stanceZ - VELOCITY_LEAD * rig.torso.vz();
            // A short give at the knees precedes a lean toward the lost side. Both go through
            // the surviving joint drives while the body is moving toward the new support centre.
            double dip = LOSS_DIP * pulse(settleTicks, 18);
            double lean = Math.signum(targetX) * LOSS_LEAN * pulse(settleTicks - 5, 30);
            for (TripodRig.Leg leg : rig.legs) {
                if (!leg.destroyed()) {
                    leg.target(leg.hipLocal.x() - correctedX, -TripodRig.STAND_Y + dip,
                            leg.hipLocal.z() - correctedZ, lean);
                }
            }
        }
        rig.solver.step(1.0);
        settleTicks = Math.min(SETTLE_TICKS, settleTicks + 1);
    }

    public boolean startWalk() {
        return startWalk(Math.max(0, failedLeg));
    }

    /** Uses the same step order on an undamaged rig for a matched baseline. */
    public boolean startWalk(int referenceLeg) {
        return start(referenceLeg, null);
    }

    public boolean startFiveBlockWalk() {
        return destroyedCount == 1 && start(failedLeg, new FiveBlockCourse());
    }

    private boolean start(int referenceLeg, FiveBlockCourse course) {
        if (referenceLeg < 0 || referenceLeg >= rig.legs.size() || settleTicks < SETTLE_TICKS
                || walk != null || destroyedCount > 1 || (failedLeg >= 0 && referenceLeg != failedLeg)) {
            return false;
        }
        walk = new TripodWalk(rig, failedLeg, referenceLeg, course);
        return true;
    }

    public int completedSteps() {
        return walk == null ? 0 : walk.completed();
    }

    public int walkTicks() {
        return walk == null ? -1 : walk.elapsedTicks();
    }

    public int walkDuration() {
        return walk == null ? WALK_TICKS : walk.duration();
    }

    public int settleTicks() {
        return settleTicks;
    }

    public double walkAdvance() {
        return walk == null ? 0.0 : walk.forward();
    }

    public double stepAdvance(int step) {
        return walk == null ? 0.0 : walk.advance(step);
    }

    public double airSwingExcursion() {
        return walk == null ? 0.0 : walk.airExcursion();
    }

    private static double pulse(int age, int duration) {
        if (age <= 0 || age >= duration) {
            return 0.0;
        }
        return Math.sin(Math.PI * age / duration);
    }

    static double approach(double from, double to, double limit) {
        return from + Math.max(-limit, Math.min(limit, to - from));
    }
}
