package hd2lab.rig;

/**
 * What an impulse does to a standing titan: a lurch, or the ground - V4, items C and B.
 *
 * <p><b>Why this is one class and not two features.</b> A bullet that lands, a grenade that goes off
 * beside it and a charge that explodes under it are the same question asked with different numbers:
 * <i>how much velocity did that put into the body, and did it carry the centre of mass past its own
 * feet?</i> The work order says the physical consequence of projectiles must reuse the existing chain
 * rather than build a second one ; the same is true of
 * blasts. So there is one response law, two ways of parametrising it (see {@link Law}), and one pose
 * channel on the other side.
 *
 * <p><b>Three bodies, three thresholds - and which of them a backend uses is the switch's whole job.</b>
 * All three are in this class because the comparison is the finding:
 * <ul>
 *   <li><b>the passive articulated rig</b> ({@link Law#ARTICULATED}) falls at
 *       <b>0.035 blocks/tick</b> from the side, measured by {@code ImpulseTests} on every run. Its
 *       feet slip and its legs fold, so it collapses through its support polygon instead of rotating
 *       about the edge of one.</li>
 *   <li><b>a rigid body on the same footprint</b> ({@link #rigidBodyToppleDv}) needs
 *       <b>0.098</b> - 2.8x more. That is a single closed-form number, and it is the one the first
 *       draft of this file got wrong by a factor of four before the suite was written.</li>
 *   <li><b>the actively corrected spring body</b> ({@link Law#SPRING}) absorbs <b>0.80</b> without
 *       going over - measured by R4's explosion suite on R6's gait with {@code refuseOpposing}. It
 *       has no topple model at all: it lurches and stays up. That is the DEGRADED backend, and the
 *       switch in {@code /hd2physics backend} chooses between it and the articulated one.</li>
 * </ul>
 * The ordering (0.035 &lt; 0.098 &lt; 0.80) is the useful part: a body that is actively held up is
 * twenty times harder to knock over than a passive one, and twenty times less interesting.
 *
 * <p><b>What neither law does.</b> No position, no velocity, no damage: the result is a pair of
 * angles for the pose channel and a yes/no for {@link Response#down()}. The body stays exactly where
 * the entity says it is - the same route-B rule act three was accepted on
 * .
 *
 * <p><b>Units.</b> {@code dv} is a velocity change in blocks per tick, which is how R4 already
 * expresses a blast ({@code LabGait.blastEpicentreDv = 0.35}). Mass cancels out of the topple
 * condition, so it is not an input; where a mass would be needed (a bullet's momentum) the caller
 * passes the velocity change it implies.
 */
public final class PostureImpulse {

    /** Which response law the running server uses. Chosen by the config / {@code /hd2physics}. */
    public enum Law {
        /** The passive, physically-falling body; thresholds measured on the 13-body rig. Default. */
        ARTICULATED,
        /** The actively corrected spring body: lurches, never topples. The degraded backend. */
        SPRING,
    }

    // ---------------------------------------------------------------- the articulated law

    /**
     * Sideways topple threshold, blocks/tick: the solver holds 0.03 and falls at 0.04.
     *
     * <p>Midway between the two measured steps, so the constant is both a pass and a fail at the
     * ends of the bracket. {@code ImpulseTests} re-runs the two steps and fails if the bracket
     * moves - i.e. if somebody retunes the rig, this number has to be re-derived rather than
     * silently keeping a threshold that describes a body that no longer exists.
     */
    public static final double ARTICULATED_TOPPLE_DV_SIDE = 0.035;

    /** Fore-and-aft topple threshold, blocks/tick: the solver holds 0.06 and falls at 0.07. */
    public static final double ARTICULATED_TOPPLE_DV_FRONT = 0.065;

    /** Peak lurch just below the threshold, in degrees - measured 4.6-4.9, rounded up to 5. */
    public static final double ARTICULATED_MAX_LEAN_DEG = 5.0;

    // ---------------------------------------------------------------- the spring law

    /**
     * The shove R6's spring body absorbs without going over, blocks/tick.
     *
     * <p>{@code RUNTIME/SIM} already: R4's explosion suite measured 0.80 with {@code refuseOpposing}
     * on, and that same note says an actively corrected body is harder to shove over than a passive
     * articulated one. This law therefore has NO topple threshold - it does not fall, it leans. That
     * is what makes it the degraded backend rather than a second opinion about the same fall.
     */
    public static final double SPRING_ABSORB_DV = 0.80;

    /** Peak lurch for the spring law, degrees - POC: the spring body has no measured lean ceiling. */
    public static final double SPRING_MAX_LEAN_DEG = 8.0;

    // ---------------------------------------------------------------- the geometry (rigid-body reference)

    /**
     * Centre of mass above the ground, blocks: the torso_armor box centre
     * ({@link CollapsePose#PIVOT_CENTRE}). Not a new number - the same pivot the fall rotates about.
     */
    public static final double COM_HEIGHT = CollapsePose.PIVOT_CENTRE.y();

    /** Half the standing footprint across the body (the V3 rig's feet: 1.4 wide). */
    public static final double SUPPORT_HALF_SIDE = 0.7;

    /** Half the standing footprint fore-and-aft (the V3 rig's feet: 2.6 long). */
    public static final double SUPPORT_HALF_FRONT = 1.3;

    /** Minecraft's gravity in blocks per tick squared. Kept here so the estimate is reproducible. */
    public static final double GRAVITY = 0.08;

    // ---------------------------------------------------------------- the lurch

    /** How long a lurch lasts, in ticks. Short on purpose: a body that keeps swaying reads as damaged. */
    public static final int LEAN_TICKS = 16;

    /** Rise ticks of the lurch: the push is over in a moment, the return is what takes time. */
    public static final int LEAN_RISE_TICKS = 4;

    // ---------------------------------------------------------------- the input scale

    /**
     * HD2 damage per block/tick of implied velocity change, for a projectile.
     *
     * <p>{@code POC}. Derived so that the ends land where the game says they should: an AR-61's 105
     * is 0.013 blocks/tick - below every threshold, so a rifle round does not topple a titan, which
     * is right: a rifle kills by volume, not by knockback. A Recoilless' 600 is 0.075 and the
     * Railgun's 1500 is 0.188, which both do. A calibration against HD2 data does not exist for this
     * quantity (HD2 has no knockback number), so it is stated as a placeholder rather than dressed
     * up as a measurement.
     */
    public static final double DAMAGE_PER_DV = 8000.0;

    /**
     * Velocity change a blast gives the body at its epicentre, blocks/tick.
     *
     * <p>The same scale R4 put on the gait ({@code LabGait.blastEpicentreDv}), and the same falloff
     * shape: {@code dv = epicentre * (1 - d/r) * (r/4)}, where the {@code r/4} normalises TNT
     * (radius 4) to exactly the epicentre value. A direct hit is 0.35 - ten times the articulated
     * threshold - so a direct hit knocks a titan down and the edge of the blast does not.
     */
    public static final double BLAST_EPICENTRE_DV = 0.35;

    public static final double BLAST_NORMALISING_RADIUS = 4.0;

    private PostureImpulse() {
    }

    // ---------------------------------------------------------------- results

    /**
     * One impulse, answered: does it go down, and if not, how does it lurch?
     *
     * @param down        true when the body ends on the ground - the caller then starts the
     *                    accepted collapse pose, it does not create a second kind of fall
     * @param peakLeanDeg the peak of the lurch (0 when {@code down}, the fall owns the pose then)
     * @param rollDeg     body roll at the peak, degrees (negative tips toward +X, see class doc)
     * @param pitchDeg    body pitch at the peak, degrees (negative tips toward -Z, the head)
     * @param dv          the velocity change this response was computed from, after the lever
     * @param scaleDv     what it was compared against: the topple threshold (articulated) or the
     *                    absorbed shove (spring), for the log
     * @param leanTicks   how long the lurch lasts; {@link #leanDegAt} is the curve
     */
    public record Response(boolean down, double peakLeanDeg, double rollDeg, double pitchDeg,
                           double dv, double scaleDv, int leanTicks, Law law) {

        public static Response none(Law law) {
            return new Response(false, 0.0, 0.0, 0.0, 0.0, 0.0, 0, law);
        }

        /** Whether this response changes the pose at all. */
        public boolean visible() {
            return down || peakLeanDeg > 1.0E-9;
        }
    }

    // ---------------------------------------------------------------- the laws

    /**
     * The threshold at which this law's body goes over, for a push in the given direction.
     *
     * <p>Infinite for {@link Law#SPRING}: that body does not fall. The direction still matters for
     * the leap of the lurch, which is why the support footprint is a shape rather than one number:
     * a titan is 1.4 blocks wide and 2.6 long, so it is easier to tip sideways than end over end.
     *
     * @param rightComponent unit push's component along the body's right (+ = pushed to its right)
     * @param forwardComponent unit push's component along the body's facing (+ = pushed forward)
     */
    public static double toppleDv(Law law, double rightComponent, double forwardComponent) {
        if (law == Law.SPRING) {
            return Double.POSITIVE_INFINITY;
        }
        double[] unit = unitPush(rightComponent, forwardComponent);
        if (unit == null) {
            return Double.POSITIVE_INFINITY;
        }
        double r = unit[0];
        double f = unit[1];
        double side = ARTICULATED_TOPPLE_DV_SIDE;
        double front = ARTICULATED_TOPPLE_DV_FRONT;
        // The support ellipse, applied to the threshold: at the cardinal ends this is exactly the
        // measured constant, and a diagonal push is between the two.
        return 1.0 / Math.sqrt((r / side) * (r / side) + (f / front) * (f / front));
    }

    /** The velocity change the lurch is scaled against - the threshold, or the absorbed shove. */
    public static double leanScaleDv(Law law, double rightComponent, double forwardComponent) {
        return law == Law.SPRING ? SPRING_ABSORB_DV
                : toppleDv(law, rightComponent, forwardComponent);
    }

    /**
     * The closed-form topple impulse of a rigid body resting on a support edge.
     *
     * <p>A point mass at height {@code h} over a base half-width {@code b} has to rise by
     * {@code hypot(h,b) - h} to pass over the edge, so {@code w_min = sqrt(2 g dh / (h^2+b^2))}.
     * A velocity change applied at the centre of mass gives {@code w = dv h / (h^2+b^2)}, so
     * {@code dv_min = w_min (h^2+b^2) / h}. At the titan's footprint that is 0.098 blocks/tick from
     * the side, against the articulated rig's measured 0.035: the rig's feet slip, which is why the
     * difference is 2.8x and not 1x. This number is a REFERENCE, not a backend - no shipped code
     * uses it to decide a fall; {@code ImpulseTests} pins it so the comparison cannot drift.
     */
    public static double rigidBodyToppleDv(double halfBase) {
        double h = COM_HEIGHT;
        double b = Math.max(0.05, halfBase);
        double rise = Math.hypot(h, b) - h;
        double inertia = h * h + b * b;
        double omega = Math.sqrt(2.0 * GRAVITY * rise / inertia);
        return omega * inertia / h;
    }

    /** Half-extent of the support footprint along a unit push, resolved on an ellipse. */
    public static double supportHalfExtent(double rightComponent, double forwardComponent) {
        double[] unit = unitPush(rightComponent, forwardComponent);
        if (unit == null) {
            return SUPPORT_HALF_SIDE;
        }
        double r = unit[0] / SUPPORT_HALF_SIDE;
        double f = unit[1] / SUPPORT_HALF_FRONT;
        return 1.0 / Math.sqrt(r * r + f * f);
    }

    // ---------------------------------------------------------------- the response

    /**
     * Answers one impulse.
     *
     * @param law       which response law is in force
     * @param dv        velocity change the body received, blocks/tick, applied at {@code lever}
     * @param rightComponent unit push's component along the body's right
     * @param forwardComponent unit push's component along the body's facing
     * @param lever     height of the application point over the body's centre of mass, as a fraction
     *                  of {@link #COM_HEIGHT}; a leg hit is low and is worth a fraction of the same
     *                  velocity delivered at the body's middle
     */
    public static Response fromImpulse(Law law, double dv, double rightComponent,
                                       double forwardComponent, double lever) {
        if (!Double.isFinite(dv) || dv <= 0.0) {
            return Response.none(law);
        }
        double[] unit = unitPush(rightComponent, forwardComponent);
        if (unit == null) {
            return Response.none(law);
        }
        double r = unit[0];
        double f = unit[1];
        // The lever is clamped rather than rejected: a hit below the ground is a bad input, not a
        // reason to throw away the hit, and a hit above the body is the same as one at its top.
        double effectiveLever = Math.max(0.05, Math.min(1.5, Double.isFinite(lever) ? lever : 1.0));
        double effectiveDv = dv * effectiveLever;
        double scale = leanScaleDv(law, r, f);
        double fraction = Math.min(1.0, effectiveDv / scale);
        double peak = maxLeanDeg(law) * Math.pow(fraction, 0.6);
        boolean down = law == Law.ARTICULATED && effectiveDv >= scale;
        if (down) {
            // The fall owns the pose from here; its own ramp starts at the standing pose, so the
            // lurch is not also published. Keeping the peak would make a 5-degree twitch fight the
            // 40-tick fall for the first frame.
            return new Response(true, 0.0, 0.0, 0.0, effectiveDv, scale, LEAN_TICKS, law);
        }
        // Signs: a push to the body's right tips its top to the right, which is a NEGATIVE roll in the
        // pose convention (roll about +Z takes the up axis toward -X); a push forward tips it toward
        // -Z, which is a NEGATIVE pitch. See CollapsePose.rootRotation for the composition order.
        return new Response(false, peak, -peak * r, -peak * f, effectiveDv, scale, LEAN_TICKS,
                law);
    }

    public static double maxLeanDeg(Law law) {
        return law == Law.SPRING ? SPRING_MAX_LEAN_DEG : ARTICULATED_MAX_LEAN_DEG;
    }

    /**
     * The lurch's angle at {@code tick} ticks after the impulse: a fast rise, a slower return to zero.
     *
     * <p>Zero at both ends on purpose. A lurch that ends on a non-zero angle leaves the body with a
     * permanent tilt and the pose tag with a value nobody will ever clear - which reads as "the
     * creature is now slightly broken" rather than "it got hit".
     */
    public static double leanDegAt(int tick, double peakLeanDeg) {
        if (!Double.isFinite(peakLeanDeg) || tick <= 0 || tick >= LEAN_TICKS) {
            return 0.0;
        }
        if (tick <= LEAN_RISE_TICKS) {
            return peakLeanDeg * smoothstep(tick / (double) LEAN_RISE_TICKS);
        }
        double fall = (tick - LEAN_RISE_TICKS) / (double) (LEAN_TICKS - LEAN_RISE_TICKS);
        return peakLeanDeg * (1.0 - smoothstep(fall));
    }

    /** Full lean angles at {@code tick}, as the pose channel wants them: {@code {roll, pitch}}. */
    public static double[] leanAt(Response response, int tick) {
        double scale = response.peakLeanDeg() <= 0.0 ? 0.0
                : leanDegAt(tick, response.peakLeanDeg()) / response.peakLeanDeg();
        return new double[] {response.rollDeg() * scale, response.pitchDeg() * scale};
    }

    // ---------------------------------------------------------------- inputs

    /**
     * The body-local components of a horizontal world direction.
     *
     * <p>Minecraft's yaw: 0 looks toward +Z, 90 toward -X, so {@code facing = (-sin, 0, cos)} and the
     * body's right is {@code facing x up = (-cos, 0, -sin)}. Kept here rather than in the mod because
     * the sign of a lurch is exactly the kind of thing that is wrong by 180 degrees once and then
     * looks "random".
     *
     * @return {@code {rightComponent, forwardComponent}}, normalised to length 1 (or {0,0})
     */
    public static double[] bodyComponents(double worldDx, double worldDz, float yawDeg) {
        double length = Math.hypot(worldDx, worldDz);
        if (!Double.isFinite(length) || length < 1.0E-9) {
            return new double[] {0.0, 0.0};
        }
        double dx = worldDx / length;
        double dz = worldDz / length;
        double yaw = Math.toRadians(yawDeg);
        double rightX = -Math.cos(yaw);
        double rightZ = -Math.sin(yaw);
        double forwardX = -Math.sin(yaw);
        double forwardZ = Math.cos(yaw);
        return new double[] {dx * rightX + dz * rightZ, dx * forwardX + dz * forwardZ};
    }

    /** Velocity change from an HD2 weapon's damage, blocks/tick. See {@link #DAMAGE_PER_DV}. */
    public static double gunDv(float hd2Damage) {
        if (!Float.isFinite(hd2Damage) || hd2Damage <= 0.0F) {
            return 0.0;
        }
        return hd2Damage / DAMAGE_PER_DV;
    }

    /** Velocity change at {@code distance} from a blast of {@code radius}. See {@link #BLAST_EPICENTRE_DV}. */
    public static double blastDv(double distance, double radius) {
        if (!Double.isFinite(distance) || !Double.isFinite(radius) || radius <= 1.0E-6) {
            return 0.0;
        }
        if (distance >= radius) {
            return 0.0;
        }
        double falloff = Math.max(0.0, 1.0 - distance / radius);
        return BLAST_EPICENTRE_DV * falloff * (radius / BLAST_NORMALISING_RADIUS);
    }

    /**
     * Lever arm for a hit at {@code heightAboveGround}, as a fraction of the centre of mass.
     *
     * <p>A hit on a leg is worth about a tenth of the same velocity change delivered at the body's
     * middle; a hit on the back is worth more than one at the middle. Clamped here so the caller
     * cannot feed a negative height into the law.
     */
    public static double leverFor(double heightAboveGround) {
        if (!Double.isFinite(heightAboveGround)) {
            return 1.0;
        }
        return Math.max(0.05, Math.min(1.5, heightAboveGround / COM_HEIGHT));
    }

    // ---------------------------------------------------------------- helpers

    /** A normalised push, or null when there is no direction to speak of. */
    private static double[] unitPush(double rightComponent, double forwardComponent) {
        double length = Math.hypot(rightComponent, forwardComponent);
        if (!Double.isFinite(length) || length < 1.0E-9) {
            return null;
        }
        return new double[] {rightComponent / length, forwardComponent / length};
    }

    private static double smoothstep(double s) {
        double x = Math.max(0.0, Math.min(1.0, s));
        return x * x * (3.0 - 2.0 * x);
    }
}
