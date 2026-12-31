package hd2lab.gait;

import hd2lab.math.Quat;
import hd2lab.math.Vec3;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The leg-driven root (R6 / V2.4): the body's position is the <b>output</b> of four feet that are
 * fixed in the world, a leg spring on each, and gravity - not a plan the legs follow.
 *
 * <p><b>What it replaces.</b> The anchor-off path takes the body's {@code y} from the mean height of
 * the foot anchors (rate-limited to 0.25 blocks/tick) and its {@code x/z} from the dead-reckoned
 * {@code nominalX/Z} plus a one-way reach guard. In that arrangement the legs are <i>output</i>: the
 * body can arrive two blocks up before any foot has gone there, and a planted foot can be dragged
 * without ever pushing the body. Here the causal arrow is reversed:
 *
 * <pre>
 *   planted anchors (world)  ->  leg length / reach constraints  ->  body position  ->  pose
 * </pre>
 *
 * <p><b>Two channels, and why it is two.</b> The obvious model - one axial spring per leg from the
 * hip to the foot - is what the work order's §5 describes, and it was built and measured first. It
 * does not survive contact with this rig, for a reason that is visible in {@code leg_chain.tsv}: the
 * feet are splayed <b>4.09 blocks out and 4.05 down</b>, so a leg points 45 degrees. An axial spring
 * then couples the two jobs a leg has:
 * <ul>
 *   <li>every time a foot is planted half a stride ahead, the leg is stretched and pulls the body
 *       <b>forward and down in equal measure</b> - measured, the body lurched 0.6 blocks forward and
 *       0.1 down within 3 ticks of the landing, at 5.7x gravity;</li>
 *   <li>when the support changes from four feet to two (a trot), the vertical load per leg doubles,
 *       so the body sags by {@code g / (2 k u_y)} - 0.44 blocks at the stiffness the sweep picks -
 *       and as it sinks the leg direction rotates toward horizontal, the vertical component shrinks,
 *       and the sag runs away. Measured: the body reached <b>-8.9 blocks</b>, below its own feet,
 *       where a compressed leg pushes it further down.</li>
 * </ul>
 *
 * <p>So each planted foot drives the body through three channels, which is what a real limb does with
 * its joints (extend the knee to hold the hip up, swing the hip to push the body forward, lock the
 * abduction so the foot stays a footprint) and what a single spring cannot:
 * <ul>
 *   <li><b>vertical</b>: a spring holding the body at {@code standHeight} above <i>that foot's own
 *       ground</i>. A foot planted on a step pulls the body up; a foot planted lower releases it down.
 *       This is the channel M2 and M3 are about, and it is the one R6 exists for.</li>
 *   <li><b>abduction (lateral)</b>: a spring around the foot's bind sideways offset - the foot as a
 *       footprint. Without it the body swings 1-2 blocks either side of its heading, because every
 *       fore-aft push on a 45 degree leg has a lateral component and a trot has no third foot to stop
 *       it.</li>
 *   <li><b>flexion (fore-aft)</b>: NOT a spring. A spring around the bind offset accelerates the body
 *       while the foot is ahead and brakes it as soon as the foot passes, i.e. a lurch per stance -
 *       measured +0.08 then -0.13 blocks/tick inside one stance ("accelerating jelly, then braking to
 *       a stop"). Removing the brake makes it run away (0.61 blocks/tick), and damping it costs the
 *       walk (c_f 0.089 -> 0.110 blocks/tick, 0.224 -> 0.0435). So the fore-aft term is a
 *       <b>muscle</b>: a damper whose reference is the speed the gait intends, applied only while
 *       feet are planted. P3 measured the same thing one level down on 2026-10-21 ("the contact
 *       springs decide the direction of the push, a speed controller decides the magnitude").</li>
 * </ul>
 * The three are added, not mixed: nothing rotates the body (pitch stays the kinematic channel
 * {@code GaitController} publishes) and no force is invented from a plan. And a freshly planted foot
 * ramps in over {@link #LOAD_TAKEUP_TICKS} ticks: without that, the landing alone is 0.32 blocks/tick
 * of velocity in one tick.
 *
 * <p><b>What is given up.</b> The horizontal speed is commanded (through the planted feet), not
 * emergent. That is a partial retreat from the work order's §5 and it is the one place where the
 * measurement overruled the design: the vertical and the lateral are the legs' own springs, the
 * fore-aft is a muscle. The passive alternative that remains - a compression-only strut, i.e. a
 * pendulum walker - is a larger piece of work and is not in R6.
 *
 * <p><b>What the numbers are.</b> See {@link Params#titan()} and the sweep in
 * {@code hd2lab.harness.LegDrivenTests}. Units are one tick and one block: gravity is
 * {@code 9.81 m/s^2 = 0.0245 blocks/tick^2} at 20 ticks/s, stiffness is acceleration per block
 * {@code [1/tick^2]}, damping acceleration per block/tick {@code [1/tick]}. {@code mass} is used for
 * one thing only - converting the momentum-unit impulse inlet ({@code BodyDynamics}-compatible,
 * 1000 kg x blocks/tick) into a velocity change - so an R4 blast arrives with the same scale it has
 * on the P3 body.
 *
 * <p><b>Determinism.</b> No RNG, no clock, no hash-order iteration (the legs are a list in chain
 * order, feet are matched by key). The same inputs give the same ticks, which is what makes the A/B
 * against the anchor-off path a comparison and not two anecdotes.
 *
 * <p><b>Not modelled, on purpose</b> (work order §5, §7): lateral stability. A trot puts two feet on
 * the ground, a support polygon needs three, and a line segment has no area - this class makes no
 * claim that the creature "does not fall over", only that it does not fall <i>through</i>. R4 recorded
 * the two-feet fact and R6 was told to record it rather than fix it.
 */
public final class AnchorRoot {

    private static final double EPS = 1.0E-9;

    /**
     * Ticks over which a freshly planted foot ramps up to its full share of the load.
     *
     * <p>Measured on 2026-10-24, this is not cosmetic. A foot that lands half a stride ahead is
     * {@code k_f * stride/2 = 0.16} blocks/tick^2 of force <b>the instant it touches down</b>, and
     * with a pair landing together that is 0.32 blocks/tick of velocity added in one tick - a
     * visible lurch, and the largest term in the body's fore-aft surge (+0.36 against a 0.08 mean).
     * A real limb does not do that: the foot lands, then the leg takes up the load over a few
     * ticks. Four ticks is a fifth of a step (the swing is 16), which is the scale a compliance of
     * this size should have; the schedule is linear because there is no measurement that would
     * justify a shape.
     */
    private static final int LOAD_TAKEUP_TICKS = 4;

    /**
     * The mechanical parameters. See the class comment for the unit system and why there are four
     * spring constants instead of one.
     *
     * @param gravity              blocks/tick^2 (9.81 m/s^2 = 0.024525 at 20 ticks/s)
     * @param verticalStiffness    acceleration per block of height error, per leg [1/tick^2]
     * @param verticalDamping      acceleration per block/tick of vertical speed, per leg [1/tick]
     * @param foreAftStiffness     acceleration per block the foot is off its bind offset along the
     *                             heading, per leg [1/tick^2]. <b>Shipped as 0 on purpose:</b> a
     *                             spring here rings (see the class comment). The field stays so the
     *                             behaviour can be measured rather than argued about.
     * @param foreAftDamping       the muscle: acceleration per block/tick of the body's speed
     *                             <i>relative to the intended speed</i>, per leg [1/tick]
     * @param lateralStiffness     acceleration per block the foot is off its bind offset ACROSS the
     *                             heading, per leg [1/tick^2]. The abduction axis: a leg resists
     *                             being swung sideways much harder than it resists flexing.
     * @param lateralDamping       acceleration per block/tick of the body's speed across the heading,
     *                             per leg [1/tick]
     * @param mass                 only for the impulse inlet, in the units BodyDynamics uses
     * @param reachFraction        the share of {@code maxReach} a planted leg may use before the body
     *                             is pulled back. The release rule lifts feet at {@code reachSafe}
     *                             (0.95), so this is the hard backstop behind it, not the trigger.
     * @param substeps             integration steps per tick. 4 is free (a few vector ops) and keeps
     *                             the sweep stable at four times the default stiffness.
     */
    public record Params(double gravity, double verticalStiffness, double verticalDamping,
                         double foreAftStiffness, double foreAftDamping, double lateralStiffness,
                         double lateralDamping, double mass, double reachFraction, int substeps) {

        /**
         * The measured defaults: chosen by {@code LegDrivenTests}' sweep, not by taste.
         *
         * <p>The vertical pair is the one that decides whether the creature stands: at 0.30 a
         * two-foot stance sags {@code 0.0245 / (2 x 0.30) = 0.041} blocks, which is 4 cm on a
         * nine-block animal and is why the sweep could not use the stiffness an axial spring needed.
         * The horizontal pair is much softer on purpose - it is a pull, not a support, and the walk's
         * forward speed is a consequence of where the feet are, so making it stiff only makes the
         * body lurch.
         */
        public static Params titan() {
            // 9.81 m/s^2 with one tick = 0.05 s.
            return new Params(9.81 / 400.0, 0.30, 1.095, 0.00, 0.30, 0.12, 0.55, 1000.0, 0.97, 4);
        }

        public Params withVertical(double stiffness, double damping) {
            return new Params(gravity, stiffness, damping, foreAftStiffness, foreAftDamping,
                    lateralStiffness, lateralDamping, mass, reachFraction, substeps);
        }

        public Params withForeAft(double stiffness, double damping) {
            return new Params(gravity, verticalStiffness, verticalDamping, stiffness, damping,
                    lateralStiffness, lateralDamping, mass, reachFraction, substeps);
        }

        public Params withLateral(double stiffness, double damping) {
            return new Params(gravity, verticalStiffness, verticalDamping, foreAftStiffness,
                    foreAftDamping, stiffness, damping, mass, reachFraction, substeps);
        }

        /** Damping ratio of one leg's vertical spring: {@code c / (2 sqrt(k))}. 1.0 is critical. */
        public double verticalDampingRatio() {
            double omega = Math.sqrt(Math.max(verticalStiffness, 0.0));
            return omega < EPS ? Double.NaN : verticalDamping() / (2.0 * omega);
        }

        /** The same for the flexion (fore-aft) spring. */
        public double foreAftDampingRatio() {
            double omega = Math.sqrt(Math.max(foreAftStiffness, 0.0));
            return omega < EPS ? Double.NaN : foreAftDamping() / (2.0 * omega);
        }

        /** The same for the abduction (lateral) spring. */
        public double lateralDampingRatio() {
            double omega = Math.sqrt(Math.max(lateralStiffness, 0.0));
            return omega < EPS ? Double.NaN : lateralDamping() / (2.0 * omega);
        }
    }

    /**
     * One leg's geometry in the creature frame.
     *
     * @param hipLocal         the femur's attachment: the point the vertical channel lifts and the
     *                         point the horizontal channel measures from
     * @param ankleOffsetLocal {@code tip - contact} in bind pose: the ankle pivot sits this far above
     *                         the sole, and the IK (and the release rule) are measured on it
     */
    public record Leg(String key, Vec3 hipLocal, Vec3 contactLocal, Vec3 ankleOffsetLocal) {
    }

    /**
     * A planted foot this tick: the world point that does not move, the leg's full reach, and how
     * long it has been planted.
     *
     * @param plantAge ticks since touchdown, 0 on the tick it lands. Used for the load take-up: a
     *                 foot does not take its full share of the body's weight in the tick it touches
     *                 down (see {@link #LOAD_TAKEUP_TICKS}).
     */
    public record Foot(String key, Vec3 anchor, double maxReach, int plantAge) {
    }

    /**
     * What one planted foot did on the tick just stepped - the row of the diagnostics table.
     *
     * @param height    the body's height above this foot's ground
     * @param heightError {@code height - standHeight}: positive means this leg is pulling (or being
     *                  stretched) upward, negative means it is holding the body up from below
     * @param reach     the horizontal distance from the hip to the foot
     * @param force     the two channels summed, in blocks/tick^2 (per unit mass)
     * @param projection how far the body was pulled back this tick to keep this foot reachable;
     *                  0.0 on a normal tick
     * @param ankleRatio {@code |hip - ankleTarget| / maxReach}: the IK's own measure, so a value
     *                  over 1 means the foot is already clamped and a slip is being booked
     */
    public record Pull(String key, double height, double heightError, double reach, Vec3 force,
                       double projection, double ankleRatio) {
    }

    private final List<Leg> legs;
    private final Params params;


    /** Per-leg standing height above that foot's ground, measured at {@link #align}. */
    private final Map<String, Double> standHeight = new LinkedHashMap<>();

    private Vec3 position;
    private Vec3 velocity = Vec3.ZERO;
    private Vec3 pendingImpulse = Vec3.ZERO;
    private final List<Pull> pulls = new ArrayList<>();

    private long projectionTicks;
    private double projectionMax;
    private double projectionTotal;
    private double projectionWorstThisTick;
    private String projectionLeg = "-";
    private double maxHeightError;

    public AnchorRoot(List<Leg> legs, Params params, Vec3 startPosition) {
        this.legs = List.copyOf(legs);
        this.params = params;
        this.position = startPosition;
    }

    /**
     * Measures the two rest quantities from the pose the body is standing in, and clears the motion.
     *
     * <p><b>Horizontal rest</b> is the bind-pose horizontal distance from the hip to the sole -
     * 4.09 blocks for this rig. It is measured, not typed: a different creature has a different
     * splay, and a typed constant would quietly become the thing the gait is tuned around.
     *
     * <p><b>Stand height</b> is how far the root sits above <i>that</i> foot's ground in the starting
     * pose - the same 0.157 blocks for all four feet on flat ground, and different per foot on a
     * slope, which is exactly what makes the vertical channel terrain-aware without a rule.
     *
     * <p>The body is replaced at {@code rootPos} with zero velocity. Callers that want the gait to
     * start already moving (the controller does; the from-rest measurement does not) set the velocity
     * afterwards.
     */
    public void align(Vec3 rootPos, Quat rot, List<Foot> feet) {
        this.position = rootPos;
        this.velocity = Vec3.ZERO;
        standHeight.clear();
        for (Foot foot : feet) {
            Leg leg = leg(foot.key());
            if (leg == null) {
                continue;
            }
            standHeight.put(foot.key(), rootPos.y() - foot.anchor().y());
        }
        resetCounters();
    }

    public void resetCounters() {
        projectionTicks = 0;
        projectionMax = 0.0;
        projectionTotal = 0.0;
        projectionWorstThisTick = 0.0;
        projectionLeg = "-";
        maxHeightError = 0.0;
    }

    /**
     * One tick: gravity and the planted feet's two channels, then the reach projection.
     *
     * @param dt   ticks (1.0 in this lab; the substepping happens inside)
     * @param rot  root rotation, so the hips move with pitch and yaw
     * @param feet the planted feet <b>this</b> tick. A foot in the air contributes nothing - the
     *             swing leg is not a support and must not pull the body toward a landing point
     */
    public void step(double dt, Quat rot, List<Foot> feet) {
        step(dt, rot, feet, 0.0);
    }

    /**
     * @param desiredSpeed the speed the gait intends to walk at, blocks/tick. The flexion damper
     *                     measures the body's fore-aft speed against THIS instead of against the
     *                     ground, which is what makes a planted leg push up to a speed rather than
     *                     oscillate about a rest length. 0 means "no drive" (used by the probes).
     */
    public void step(double dt, Quat rot, List<Foot> feet, double desiredSpeed) {
        if (feet == null || feet.isEmpty()) {
            // Nothing planted: gravity only. Kept explicit rather than silently returning, because
            // "the body fell because every foot was in the air" is a real outcome worth seeing.
            velocity = velocity.add(new Vec3(0.0, -params.gravity() * dt, 0.0));
            position = position.add(velocity.scale(dt));
            pulls.clear();
            return;
        }
        // The impulse lands once per tick, before the integration: a momentum injected at the step,
        // exactly where the R4 runtime event feeds it (and the same units the P3 body took).
        if (pendingImpulse.lengthSqr() > 0.0) {
            velocity = velocity.add(pendingImpulse.scale(1.0 / params.mass()));
            pendingImpulse = Vec3.ZERO;
        }
        int substeps = Math.max(1, params.substeps());
        double h = dt / substeps;
        // The body's two horizontal axes, in the world, projected onto the ground plane: the creature's
        // forward is -Z in its own frame and its lateral axis is +X, so these follow the yaw (and are
        // projected so pitch cannot put a vertical component into a horizontal spring).
        Vec3 fwdRaw = rot.rotate(new Vec3(0.0, 0.0, -1.0));
        Vec3 fwd = new Vec3(fwdRaw.x(), 0.0, fwdRaw.z());
        fwd = fwd.lengthSqr() > EPS ? fwd.normalize() : new Vec3(0.0, 0.0, -1.0);
        Vec3 rightRaw = rot.rotate(Vec3.UNIT_X);
        Vec3 right = new Vec3(rightRaw.x(), 0.0, rightRaw.z());
        right = right.lengthSqr() > EPS ? right.normalize() : Vec3.UNIT_X;
        for (int sub = 0; sub < substeps; sub++) {
            Vec3 total = new Vec3(0.0, -params.gravity(), 0.0);
            for (Foot foot : feet) {
                Leg leg = leg(foot.key());
                if (leg == null) {
                    continue;
                }
                Vec3 hip = position.add(rot.rotate(leg.hipLocal()));
                // Load take-up: the leg's springs arrive over a few ticks, its damper at once (a
                // damper cannot inject a step force, so it needs no ramp).
                double takeup = takeupOf(foot);
                // ---- vertical channel: hold the body at this foot's stand height ----
                double target = foot.anchor().y() + standHeightOf(foot.key());
                double heightError = position.y() - target;
                double vy = velocity.y();
                double vertical = -(takeup * params.verticalStiffness() * heightError
                        + params.verticalDamping() * vy);
                total = total.add(new Vec3(0.0, vertical, 0.0));
                // ---- two horizontal axes, because a leg has two of them --------------------
                //
                // FLEXION (fore-aft): the foot's offset along the heading, measured from its bind
                // offset. A foot planted half a stride ahead is farther ahead than bind, and that
                // pulls the body forward; a foot that has fallen behind brakes it. This is the axis
                // the walk is made of.
                //
                // ABDUCTION (lateral): the same spring across the heading. This is the axis the rider
                // reported on 2026-10-24 ("it looks like ice skating: the left leg pushes left and
                // the body slides right"). With ONE radial spring per leg the lateral part of that
                // push is unavoidable, because the foot is 4 blocks out: measured, the body swung
                // 1-2 blocks either side of its heading while advancing 0.075 blocks/tick. A leg's
                // abduction is much stiffer than its flexion (it cannot swing the body sideways), and
                // it is what makes a planted foot a footprint rather than an ice skate.
                Vec3 toFoot = foot.anchor().sub(hip);
                double errF = toFoot.dot(fwd) - foreAftRestOf(foot.key(), leg);
                double errR = toFoot.dot(right) - lateralRestOf(foot.key(), leg);
                // THE DAMPER'S REFERENCE IS THE GAIT'S INTENDED SPEED, NOT THE GROUND.
                //
                // Measured on 2026-10-24, in this order: one radial spring per leg makes the body
                // slither sideways (31.4 blocks of sideways travel per 44.5 forward); a two-axis
                // spring fixes that and then the fore-aft axis rings - +0.08 then -0.13 blocks/tick
                // inside one stance, the rider's "like accelerating jelly and then braking to a
                // stop"; making the leg push only when the foot is behind (no braking at all) runs
                // away to 0.61 blocks/tick, because nothing sets the speed then.
                //
                // What sets the speed is the muscle, and P3 already measured the shape of it: the
                // springs decide the FORCE DIRECTION, a speed controller decides the MAGNITUDE.
                // Here the same thing is one term - the flexion damper's reference is the speed the
                // gait intends, so a planted leg pushes the body up to that speed and no further. The
                // body's height and its tracks are still the legs' own; only "how fast" is commanded,
                // which is exactly what a leg does when it is asked to walk.
                double forceF = takeup * params.foreAftStiffness() * errF
                        - params.foreAftDamping() * (velocity.dot(fwd) - desiredSpeed);
                double forceR = takeup * params.lateralStiffness() * errR
                        - params.lateralDamping() * velocity.dot(right);
                total = total.add(fwd.scale(forceF)).add(right.scale(forceR));
            }
            // Semi-implicit Euler: velocity first, then position with the NEW velocity. One line
            // different from explicit Euler and the difference is the stability range of the sweep.
            velocity = velocity.add(total.scale(h));
            position = position.add(velocity.scale(h));
        }

        // ---- the reach constraint: the body gives, the foot does not -------------------------
        //
        // The task's §5.3. This is the same budget the release rule lifts feet at (reachSafe 0.95);
        // the fraction here is 0.97 so the release rule stays the thing that decides to STEP, and
        // this only exists so that a step the release rule was too slow for cannot turn into an IK
        // clamp. Measured on the ankle, because that is the point LegIk clamps and the point the
        // release rule measures - measuring the sole instead would leave a 0.77-block blind spot.
        // 0.98 was tried first and left two stance clamps on the single step-down: the material-sole
        // fixed point can need a few centimetres more ankle reach than the bind offset predicts, so
        // the backstop sits a little further inside the release budget than the budget itself.
        // 0.97 cleared that fixture; the four-step staircase still records two clamps, which is part
        // of the descent GAP in results/v5.24 and is not claimed as fixed here.
        projectionWorstThisTick = 0.0;
        projectionLeg = "-";
        pulls.clear();
        double limit = params.reachFraction();
        for (Foot foot : feet) {
            Leg leg = leg(foot.key());
            if (leg == null) {
                continue;
            }
            Vec3 hip = position.add(rot.rotate(leg.hipLocal()));
            Vec3 ankle = foot.anchor().add(rot.rotate(leg.ankleOffsetLocal()));
            Vec3 d = hip.sub(ankle);
            double length = d.length();
            double maxReach = Math.max(foot.maxReach(), EPS);
            double projection = 0.0;
            if (length > limit * maxReach) {
                // One pass, in chain order: pulling the body toward one foot can push it out of
                // another's budget, and the honest thing is to record the residual (the ankleRatio
                // below) rather than iterate it away. The next tick gets another chance.
                projection = length - limit * maxReach;
                Vec3 u = d.scale(1.0 / length);
                position = position.add(u.scale(-projection));
                double radial = velocity.dot(u);
                if (radial > 0.0) {
                    // An inelastic stop: without this the body would be projected back every tick
                    // while gravity and the springs kept feeding it outward motion.
                    velocity = velocity.sub(u.scale(radial));
                }
                projectionTicks++;
                projectionTotal += projection;
                projectionMax = Math.max(projectionMax, projection);
                if (projection > projectionWorstThisTick) {
                    projectionWorstThisTick = projection;
                    projectionLeg = foot.key();
                }
                d = hip.sub(ankle);
                length = d.length();
            }
            // The per-leg report, measured where the body ended up: the same two-axis spring the
            // integration used, so the table cannot disagree with the physics.
            hip = position.add(rot.rotate(leg.hipLocal()));
            Vec3 toFoot = foot.anchor().sub(hip);
            double reach = Math.hypot(toFoot.x(), toFoot.z());
            double target = foot.anchor().y() + standHeightOf(foot.key());
            double heightError = position.y() - target;
            maxHeightError = Math.max(maxHeightError, Math.abs(heightError));
            Vec3 force = new Vec3(0.0,
                    -(params.verticalStiffness() * heightError + params.verticalDamping() * velocity.y()),
                    0.0);
            double errF = toFoot.dot(fwd) - foreAftRestOf(foot.key(), leg);
            double errR = toFoot.dot(right) - lateralRestOf(foot.key(), leg);
            force = force.add(fwd.scale(params.foreAftStiffness() * errF
                            - params.foreAftDamping() * (velocity.dot(fwd) - desiredSpeed)))
                    .add(right.scale(params.lateralStiffness() * errR
                            - params.lateralDamping() * velocity.dot(right)));
            pulls.add(new Pull(foot.key(), position.y() - foot.anchor().y(), heightError, reach,
                    force, projection, length / maxReach));
        }
    }

    /** 0 -> 1 over the first {@link #LOAD_TAKEUP_TICKS} ticks of a stance. */
    private static double takeupOf(Foot foot) {
        int age = Math.max(0, foot.plantAge());
        return Math.min(1.0, (age + 1) / (double) LOAD_TAKEUP_TICKS);
    }

    private double standHeightOf(String key) {
        Double s = standHeight.get(key);
        return s == null ? 0.0 : s;
    }

    /**
     * The foot's bind offset ALONG the heading for this leg: {@code (contact - hip) . (0,0,-1)}.
     *
     * <p>Body-frame by construction, so it needs no alignment and it rotates with the body's yaw -
     * a turn moves the feet's targets with it, which is what a footprint does.
     */
    private static double foreAftRestOf(String key, Leg leg) {
        return leg.contactLocal().sub(leg.hipLocal()).dot(new Vec3(0.0, 0.0, -1.0));
    }

    /** The same across the heading: {@code (contact - hip) . (1,0,0)}. */
    private static double lateralRestOf(String key, Leg leg) {
        return (leg.contactLocal().sub(leg.hipLocal())).dot(Vec3.UNIT_X);
    }

    private Leg leg(String key) {
        for (Leg leg : legs) {
            if (leg.key().equals(key)) {
                return leg;
            }
        }
        return null;
    }

    /** Inject momentum, in the same units {@code BodyDynamics.step} takes. Consumed by the next step. */
    public void applyImpulse(Vec3 impulse) {
        if (impulse != null) {
            pendingImpulse = pendingImpulse.add(impulse);
        }
    }

    public Vec3 pendingImpulse() {
        return pendingImpulse;
    }

    public Vec3 position() {
        return position;
    }

    public Vec3 velocity() {
        return velocity;
    }

    public void setVelocity(Vec3 v) {
        this.velocity = v == null ? Vec3.ZERO : v;
    }

    public void setPosition(Vec3 p) {
        this.position = p;
    }

    public Params params() {
        return params;
    }

    /** The measured standing height above each foot's ground, in blocks. Diagnostics. */
    public double standHeight(String key) {
        return standHeightOf(key);
    }

    /** The bind offset of this leg's foot along the heading, in blocks. Diagnostics. */
    public double foreAftRest(String key) {
        Leg leg = leg(key);
        return leg == null ? Double.NaN : foreAftRestOf(key, leg);
    }

    /** The bind offset of this leg's foot across the heading, in blocks. Diagnostics. */
    public double lateralRest(String key) {
        Leg leg = leg(key);
        return leg == null ? Double.NaN : lateralRestOf(key, leg);
    }

    /** Per-leg report for the tick just stepped, in chain order. */
    public List<Pull> pulls() {
        return pulls;
    }

    public int planted() {
        return pulls.size();
    }

    /** How far the body was pulled back this tick to keep a foot reachable; 0 on a normal tick. */
    public double projectionThisTick() {
        return projectionWorstThisTick;
    }

    /** Which foot asked for it. "-" when nothing did. */
    public String projectionLeg() {
        return projectionLeg;
    }

    public long projectionTicks() {
        return projectionTicks;
    }

    public double projectionMax() {
        return projectionMax;
    }

    public double projectionTotal() {
        return projectionTotal;
    }

    /** Largest {@code |body height - foot stand height|} seen on any planted foot so far. */
    public double maxHeightError() {
        return maxHeightError;
    }

    /** The current height above the mean anchor height. */
    public double heightAboveAnchors(List<Foot> feet) {
        if (feet == null || feet.isEmpty()) {
            return Double.NaN;
        }
        double sum = 0.0;
        for (Foot foot : feet) {
            sum += foot.anchor().y();
        }
        return position.y() - sum / feet.size();
    }

    @Override
    public String toString() {
        return "AnchorRoot(p=(%.3f,%.3f,%.3f) v=(%.4f,%.4f,%.4f) planted=%d kv=%.3f cv=%.3f"
                + " kf=%.3f cf=%.3f kl=%.3f cl=%.3f)"
                .formatted(position.x(), position.y(), position.z(), velocity.x(), velocity.y(),
                        velocity.z(), pulls.size(), params.verticalStiffness(),
                        params.verticalDamping(), params.foreAftStiffness(),
                        params.foreAftDamping(), params.lateralStiffness(),
                        params.lateralDamping());
    }
}
