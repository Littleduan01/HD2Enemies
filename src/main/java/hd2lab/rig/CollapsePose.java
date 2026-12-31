package hd2lab.rig;

import hd2lab.gait.LegChain;
import hd2lab.math.Quat;
import hd2lab.math.Vec3;

/**
 * The pose a creature takes when its legs stop holding it up - V4 act three, route B.
 *
 * <p><b>What route B is.</b> The body's POSITION is never touched: no {@code setPos}, no teleport, no
 * velocity. Only the pose channel is written - the body's root rotation and the legs' joint angles - and
 * the client renders that. The damage-gait redesign chose this over handing the
 * position to the solver because the selling point is the readable event ("it went down"), not a
 * rigid-body-accurate landing.
 *
 * <p><b>Why a ROLL and not a pitch.</b> The first version tipped the body nose-down about X, which is
 * the only thing a pitch can do: it stands the long axis up. Measured, that put the head on the floor
 * and the abdomen <b>3.46 blocks in the air</b>, and the report from the person looking at it was
 * "就撅屁股还有点怪了" (the butt sticking up is still weird). No pitch fixes that - every angle either
 * buries the head or leaves the rear up, because a rotation about X cannot lay a horizontal long axis
 * down. A body that falls over does so about its OWN long axis (Z here), so that is what this class
 * does: roll the model onto its side, and lift it by the amount that puts the side on the floor.
 *
 * <p><b>The two numbers and where they come from.</b>
 * <ul>
 *   <li>{@link #TARGET_ROLL_DEG} = -90: exactly on its side. The body's up axis ends up horizontal, so
 *       the silhouette is the body's WIDTH (2.2 blocks) instead of its height (5.2).</li>
 *   <li>{@link #TARGET_PITCH_DEG} = -10: a small forward slump, so it does not read as a rotation
 *       demo. Zero would also work; ten degrees is what the body's own asymmetry suggests.</li>
 *   <li>{@link #TARGET_LIFT_BLOCKS} is DERIVED: minus the lowest point of the body's envelope under
 *       that rotation, so the side rests exactly on the floor. The client adds it to the root bone's
 *       position, which is why no entity position ever moves.</li>
 * </ul>
 *
 * <p><b>Legs: two rules, decided by which side they are on.</b> A leg whose hip is on the lower half
 * (drawn height below {@link #SUPPORT_HIP_Y}) is put on the floor: its femur is flattened and its
 * tibia is solved so the sole lands on the ground line - the leg lies flat beside the body, which is
 * where a collapsed creature's legs are. A leg on the upper half keeps its standing shape and sticks
 * out: a leg that has to reach 5.7 blocks down to touch anything is not lying down, it is propping the
 * body up, and that is what the first rolled prototype looked like.
 *
 * <p><b>Units and space.</b> Model space: blocks, origin at the entity position, the creature's head at
 * -Z (see {@code GaitController#yawDegrees}), up is +Y. "Drawn" below means the model after the root
 * rotation and the lift, which is what the client draws; the entity's own yaw and position are not part
 * of this class.
 *
 * <p><b>The one thing this cannot do.</b> The pose is rigid: a narrow head cannot droop onto the floor
 * when the wide torso is resting on it, and the model has no bone rotation for that. The head sits
 * about a block up on the lying body - reported here as a number rather than left to be discovered.
 */
public final class CollapsePose {

    /** Ticks from "the leg is gone" to "fully down". Two seconds at 20 tps. */
    public static final int RAMP_TICKS = 40;

    /**
     * How long the pose must hold without recovering.
     *
     * <p>The work order asks for 300 ticks. It is a check, not a timer: the pose is a terminal state
     * (there is no balance controller to stand back up, see §13.3), so nothing shorter would prove
     * anything and nothing longer would change the pose.
     */
    public static final int HOLD_TICKS = 300;

    /**
     * The ground plane in model space: the entity origin.
     *
     * <p>Learned live on 2026-10-24 in two rounds. The first value was {@code -0.7575}, borrowed from
     * the walk's {@code GROUND_OFFSET} (the walk lifts the creature because its foot spikes are baked
     * below the origin). The collapse is drawn at the entity origin with no lift of its own, so that
     * put everything 0.76 low and the front shins inside the floor - "高度有点低，前腿趴地里了". The
     * plane the player sees as the floor is {@code y = 0}, and it is the model origin.
     */
    public static final double GROUND_MODEL_Y = 0.0;

    /** The head's lowest, foremost corner, in model space (kept for the reach and the report). */
    public static final Vec3 HEAD_LOW_FRONT = new Vec3(0.0, 3.798, -1.672);

    public static final double TARGET_PITCH_DEG = 0.0;
    public static final double TARGET_ROLL_DEG = -90.0;


    /**
     * A hip higher than this (drawn) belongs to a leg on the upper side, which keeps its standing shape.
     *
     * <p>1.0 block is comfortably between the two rows this pose produces: the lower hips land at
     * 0.54-0.81 and the upper ones at 1.64-1.87.
     */
    public static final double SUPPORT_HIP_Y = 1.0;

    /**
     * The body's own envelope, as full boxes in model space.
     *
     * <p>From {@code data/hd2enemies/enemies/bile_titan.json}'s {@code hitVolumes}: the nine parts that
     * are rigid with the root. The leg segments are excluded on purpose - their positions come from the
     * solved bones, not from these boxes.
     */
    public static final double[][] BODY_BOXES = {
            // minX, minY, minZ, maxX, maxY, maxZ
            {-0.433, 3.798, -1.672, 0.433, 5.074, -0.885},   // head
            {-1.078, 3.088, -0.802, 1.100, 5.229, 2.350},    // torso_armor
            {-0.884, 2.750, -0.927, 0.856, 4.879, 1.867},    // core
            {-0.619, 2.445, 1.359, 0.616, 4.146, 2.763},     // underside
            {-0.616, 2.500, 2.862, 0.614, 3.024, 4.266},     // underside_2
            {-0.392, 2.479, 2.687, 0.367, 2.870, 4.103},     // butt
            {-0.737, 2.246, 1.149, 0.685, 3.648, 2.382},     // sac_upper
            {-0.462, 2.725, -1.114, -0.188, 3.786, -0.433},  // claw_l
            {0.182, 2.689, -1.107, 0.461, 3.784, -0.392},    // claw_r
    };

    public static final String[] BODY_PART_NAMES = {
            "head", "torso_armor", "core", "underside", "underside_2", "butt", "sac_upper",
            "claw_l", "claw_r",
    };
    /**
     * The point the fall rotates about: the torso's own centre.
     *
     * <p><b>This is the fix for what the first person watching it reported.</b> "It does not fall in
     * place, it looks like it rotates around some point" - and it was: the model was rotated about the
     * ENTITY ORIGIN, which is on the ground between the feet. A five-block-tall body treated as a lever
     * about that point swings its own centre {@code 4.16} blocks sideways, so the creature appeared to
     * be displaced off its own position rather than falling onto it. Rotating about the body's centre
     * and then dropping it is the same settled pose (checked) with a motion that stays put.
     */
    public static final Vec3 PIVOT_CENTRE = boxCentre(1);
    /**
     * Derived, not typed: minus the lowest point of the envelope under the settled rotation.
     *
     * <p>Declared after {@link #BODY_BOXES} on purpose - a static initialiser that reads a field
     * declared later sees null, and that is an {@code ExceptionInInitializerError} in whichever class
     * happens to touch this one first.
     */
    public static final double TARGET_LIFT_BLOCKS = liftFor(TARGET_PITCH_DEG, TARGET_ROLL_DEG);

    private CollapsePose() {
    }

    // ---------------------------------------------------------------- the ramp

    /**
     * The master clock: 0 (standing) to 1 (down), linear in ticks.
     *
     * <p>Deliberately NOT eased here. A fall has two motions with opposite shapes - the body DROPS as
     * the legs give way (fast, then slowing as it reaches the floor) and it TOPPLES (slow, then
     * accelerating as gravity takes it). One smoothstep applied to both was what made the first build
     * read like a machine rotating on a pivot: both motions started slowly and stopped slowly at the
     * same time. See {@link #rollScale} and {@link #dropScale}.
     */
    public static double fraction(int ticksSinceStart) {
        return ticksSinceStart <= 0 ? 0.0 : Math.min(1.0, ticksSinceStart / (double) RAMP_TICKS);
    }

    /** How far the body has rolled, as a share of the settled angle: slow, then accelerating. */
    public static double rollScale(double fraction) {
        return Math.pow(clamp01(fraction), 1.6);
    }

    /** How far the body has dropped, as a share of the settled drop: immediately, then decelerating. */
    public static double dropScale(double fraction) {
        double s = clamp01(fraction);
        return 1.0 - (1.0 - s) * (1.0 - s);
    }

    /** Body pitch (nose-down negative) at {@code ticksSinceStart} ticks into the fall. */
    public static double pitchDegAt(int ticksSinceStart) {
        return TARGET_PITCH_DEG * rollScale(fraction(ticksSinceStart));
    }

    /** Body roll about its own long axis, at {@code ticksSinceStart} ticks into the fall. */
    public static double rollDegAt(int ticksSinceStart) {
        return TARGET_ROLL_DEG * rollScale(fraction(ticksSinceStart));
    }

    /** The root rotation for a (pitch, roll) pair: roll about the body's long axis first, then pitch. */
    public static Quat rootRotation(double pitchDeg, double rollDeg) {
        return Quat.fromEulerDegrees(0.0, pitchDeg, rollDeg);
    }

    /** The root rotation at {@code ticksSinceStart} ticks into the fall. */
    public static Quat rootRotationAt(int ticksSinceStart) {
        return rootRotation(pitchDegAt(ticksSinceStart), rollDegAt(ticksSinceStart));
    }

    /**
     * How far the body has tipped, in degrees: the angle of the root rotation.
     *
     * <p>Not "the pitch": with a roll in the pose the pitch alone can be ten degrees while the body is
     * on its side. This is the angle between the body's up axis and the world's up, which is what
     * "倾角 > 45°" is actually about.
     */
    public static double tiltDeg(double pitchDeg, double rollDeg) {
        Quat rotation = rootRotation(pitchDeg, rollDeg);
        double w = Math.min(1.0, Math.abs(rotation.normalized().w()));
        return Math.toDegrees(2.0 * Math.acos(w));
    }

    /** The lift that puts the lowest body point on {@code floorY} under this rotation. */
    public static double liftFor(double pitchDeg, double rollDeg) {
        return GROUND_MODEL_Y - lowestBodyYRaw(pitchDeg, rollDeg);
    }

    // ---------------------------------------------------------------- drawing

    /** A model-space point as the client draws it: rotated about the model origin, then lifted. */
    public static Vec3 drawn(Vec3 modelPoint, double pitchDeg, double rollDeg, double liftBlocks) {
        return rootRotation(pitchDeg, rollDeg).rotate(modelPoint).add(0.0, liftBlocks, 0.0);
    }

    /** The same for a rotation the caller already has. */
    public static Vec3 drawn(Vec3 modelPoint, Quat rotation, double liftBlocks) {
        return rotation.rotate(modelPoint).add(0.0, liftBlocks, 0.0);
    }

    /** Drawn height of body corner {@code i} at the default pose. */
    public static double bodyCornerY(int i, double pitchDeg, double rollDeg, double liftBlocks) {
        return drawn(boxCorner(i, 0), pitchDeg, rollDeg, liftBlocks).y();
    }

    /** The lowest body point before any lift - the number the lift is derived from. */
    public static double lowestBodyYRaw(double pitchDeg, double rollDeg) {
        Quat rotation = rootRotation(pitchDeg, rollDeg);
        double lowest = Double.MAX_VALUE;
        for (int i = 0; i < BODY_BOXES.length; i++) {
            for (int c = 0; c < 8; c++) {
                lowest = Math.min(lowest, rotation.rotate(boxCorner(i, c)).y());
            }
        }
        return lowest;
    }

    /** The lowest drawn body point at the default pose - over all eight corners of every box. */
    public static double lowestBodyY(double pitchDeg, double rollDeg, double liftBlocks) {
        double lowest = Double.MAX_VALUE;
        for (int i = 0; i < BODY_BOXES.length; i++) {
            lowest = Math.min(lowest, lowestBodyYOf(i, pitchDeg, rollDeg, liftBlocks));
        }
        return lowest;
    }

    /** The highest drawn body point: the number that says whether anything is still in the air. */
    public static double highestBodyY(double pitchDeg, double rollDeg, double liftBlocks) {
        double highest = -Double.MAX_VALUE;
        for (int i = 0; i < BODY_BOXES.length; i++) {
            for (int c = 0; c < 8; c++) {
                highest = Math.max(highest,
                        drawn(boxCorner(i, c), pitchDeg, rollDeg, liftBlocks).y());
            }
        }
        return highest;
    }

    /** Which part owns the lowest drawn point. */
    public static String lowestBodyPart(double pitchDeg, double rollDeg, double liftBlocks) {
        int worst = -1;
        double lowest = Double.MAX_VALUE;
        for (int i = 0; i < BODY_BOXES.length; i++) {
            double y = lowestBodyYOf(i, pitchDeg, rollDeg, liftBlocks);
            if (y < lowest) {
                lowest = y;
                worst = i;
            }
        }
        return worst < 0 ? "-" : BODY_PART_NAMES[worst];
    }

    private static double lowestBodyYOf(int index, double pitchDeg, double rollDeg, double lift) {
        double lowest = Double.MAX_VALUE;
        for (int c = 0; c < 8; c++) {
            lowest = Math.min(lowest, drawn(boxCorner(index, c), pitchDeg, rollDeg, lift).y());
        }
        return lowest;
    }

    /** The drawn height of this box's lowest point. */
    public static double lowestBodyYOfPart(String part, double pitchDeg, double rollDeg, double lift) {
        int index = indexOfPart(part);
        return index < 0 ? Double.NaN : lowestBodyYOf(index, pitchDeg, rollDeg, lift);
    }

    /** The drawn height of this box's highest point - what "the butt is in the air" is measured on. */
    public static double highestBodyYOf(String part, double pitchDeg, double rollDeg, double lift) {
        int index = indexOfPart(part);
        if (index < 0) {
            return Double.NaN;
        }
        double highest = -Double.MAX_VALUE;
        for (int c = 0; c < 8; c++) {
            highest = Math.max(highest, drawn(boxCorner(index, c), pitchDeg, rollDeg, lift).y());
        }
        return highest;
    }

    private static int indexOfPart(String part) {
        for (int i = 0; i < BODY_PART_NAMES.length; i++) {
            if (BODY_PART_NAMES[i].equals(part)) {
                return i;
            }
        }
        return -1;
    }

    /** The centre of one envelope box. */
    private static Vec3 boxCentre(int index) {
        double[] box = BODY_BOXES[index];
        return new Vec3((box[0] + box[3]) * 0.5, (box[1] + box[4]) * 0.5, (box[2] + box[5]) * 0.5);
    }

    // ---------------------------------------------------------------- the motion

    /**
     * Where the model root has to be, at {@code fraction} of the way through the fall.
     *
     * <p>Two motions compose it, and they are the two halves of a real collapse:
     * <ul>
     *   <li><b>the drop</b> - the legs give way, so the body's centre falls (fast first, slowing as it
     *       reaches the floor), following {@link #dropScale};</li>
     *   <li><b>the topple</b> - the body rotates about its own centre, accelerating, following
     *       {@link #rollScale}.</li>
     * </ul>
     * Both end at the same settled pose, so only the frames in between change.
     *
     * <p>The result is clamped so the body can never be pushed through the floor on the way down: the
     * pose falls until something touches, then the rotation is what finishes it.
     */
    public static Vec3 offsetAt(double fraction, double pitchDeg, double rollDeg) {
        Quat rotation = rootRotation(pitchDeg, rollDeg);
        Vec3 centre = PIVOT_CENTRE;
        // Rotating about the body's centre rather than the entity origin: this is the shift that keeps
        // the body above its own footprint.
        Vec3 shift = centre.sub(rotation.rotate(centre));
        double restY = -lowestBodyYRaw(pitchDeg, rollDeg);
        double extraY = (restY - shift.y()) * dropScale(fraction);
        Vec3 offset = new Vec3(shift.x(), shift.y() + extraY, shift.z());
        double lowest = lowestBodyYRaw(pitchDeg, rollDeg) + offset.y();
        if (lowest < GROUND_MODEL_Y) {
            offset = new Vec3(offset.x(), GROUND_MODEL_Y - lowestBodyYRaw(pitchDeg, rollDeg),
                    offset.z());
        }
        return offset;
    }

    /** The root offset at {@code ticksSinceStart} ticks into the fall. */
    public static Vec3 offsetAt(int ticksSinceStart) {
        double f = fraction(ticksSinceStart);
        return offsetAt(f, pitchDegAt(ticksSinceStart), rollDegAt(ticksSinceStart));
    }

    /** The root offset once the fall has settled. */
    public static Vec3 settledOffset(double pitchDeg, double rollDeg) {
        Vec3 offset = offsetAt(1.0, pitchDeg, rollDeg);
        return new Vec3(offset.x(), -lowestBodyYRaw(pitchDeg, rollDeg), offset.z());
    }

    /** A model-space point as the client draws it at {@code ticksSinceStart} ticks into the fall. */
    public static Vec3 drawn(Vec3 modelPoint, int ticksSinceStart) {
        Vec3 offset = offsetAt(ticksSinceStart);
        return rootRotation(pitchDegAt(ticksSinceStart), rollDegAt(ticksSinceStart))
                .rotate(modelPoint).add(offset);
    }

    /** The body's centre as drawn at {@code ticksSinceStart} - the number "falls in place" is about. */
    public static Vec3 drawnCentre(int ticksSinceStart) {
        return drawn(PIVOT_CENTRE, ticksSinceStart);
    }
    private static Vec3 boxCorner(int index, int corner) {
        double[] box = BODY_BOXES[index];
        return new Vec3(
                (corner & 1) == 0 ? box[0] : box[3],
                (corner & 2) == 0 ? box[1] : box[4],
                (corner & 4) == 0 ? box[2] : box[5]);
    }

    // ---------------------------------------------------------------- the legs

    /**
     * One leg's solved pose: the femur's rotation, the tibia's, and whether this leg carries the body.
     *
     * <p>{@code support} is explicit rather than inferred from "is anything non-identity": the legs on
     * the upper side are NOT identity any more (they curl), but they are still not carrying anything.
     */
    public record LegPose(Quat hip, Quat tibia, boolean support) {
        public boolean folded() {
            return hip != Quat.IDENTITY || tibia != Quat.IDENTITY;
        }
    }

    /**
     * How far a leg on the UPPER side curls at the knee, in degrees.
     *
     * <p>Without this the upper legs keep their standing shape and stick out as straight spikes - the
     * report "the legs stick out stiffly". A knee fold is the only joint this rig has that can shorten a
     * leg, and the direction is not free: measured, folding the other way puts the foot 3-5 blocks under
     * the floor (the body is only 2.2 blocks tall when it is lying down and the tibia is 5.67 long), so
     * the solver picks whichever sign keeps the tip higher. At 120 degrees the tip comes back over the
     * body - 4.25 blocks from the hip against 6.10 straight - which is the "curled" read, without
     * reaching anything.
     */
    public static final double CURL_DEG = 120.0;

    /**
     * The pose of one leg in this collapse.
     *
     * <p>Lower-side legs (hip drawn below {@link #SUPPORT_HIP_Y}) are laid flat: the femur is rotated
     * until it is horizontal, then the tibia is rotated until the sole is on the ground line. The result
     * is a leg lying beside the body instead of one punching through it.
     *
     * <p>Upper-side legs keep their standing shape. That is not laziness: measured, a leg on the upper
     * side would have to reach 5.7 blocks down to touch anything, and a corpse propped up on two legs is
     * the look this replaced.
     *
     * @param fraction how far into the fall, 0..1 - the same curve the body uses
     */
    public static LegPose legPose(LegChain.Leg bind, double fraction, double pitchDeg, double rollDeg) {
        return legPose(bind, fraction, pitchDeg, rollDeg, liftFor(pitchDeg, rollDeg));
    }

    /** The same with an explicit lift, for a pose that is being tuned live. */
    public static LegPose legPose(LegChain.Leg bind, double fraction, double pitchDeg, double rollDeg,
                                  double lift) {
        Quat rotation = rootRotation(pitchDeg, rollDeg);
        Vec3 up = rotation.rotateInverse(Vec3.UNIT_Y).normalize();
        double hipY = drawn(bind.hip(), rotation, lift).y();
        if (hipY >= SUPPORT_HIP_Y) {
            // A leg on the UPPER side is not carrying anything either, but "not carrying" is not the same
            // as "straight in the air": its knee is 2.87 blocks up and the tibia is 5.67 long, so the foot
            // can simply be set down on the far side. That is what a sprawled body's legs do, and it keeps
            // the silhouette low instead of building a cage of spikes over the body.
            Quat reach = tibiaToGround(bind, Quat.IDENTITY, rotation, lift, fraction);
            return new LegPose(Quat.IDENTITY, reach, false);
        }
        // ---- femur: rotate it until it is horizontal (its own up-component is removed) ----
        //
        // The axis is NORMALISED before it is used for the sine term: `axis x v` scales with |axis|, so
        // an unnormalised axis makes the solver aim the wrong angle while looking perfectly well-formed
        // (measured: the tibia overshot the floor by 1.4 blocks and every check still passed shape-wise).
        Vec3 femur = bind.knee().sub(bind.hip());
        Vec3 femurAxis = unit(femur.cross(up));
        double femurAngle = solveAngle(femur.dot(up), up.dot(femurAxis.cross(femur)), 0.0);
        Quat hipRotation = (femurAxis.lengthSqr() < 0.5 || femurAngle == 0.0
                ? Quat.IDENTITY
                : Quat.fromAxisAngle(femurAxis, femurAngle * clamp01(fraction)));
        // ---- tibia: rotate it until the sole is on the ground line ----
        //
        // Both sides of this equation are LENGTHS in blocks: the current world-up component of the
        // segment, and the height that segment still has to lose. Dividing the target by the segment
        // length (a first attempt) makes the foot drop a factor of five too far.
        Vec3 knee = bind.hip().add(hipRotation.rotate(femur));
        Quat tibiaRotation = tibiaToGround(bind, hipRotation, rotation, lift, fraction);
        // The chain applies the tibia AFTER the femur, so a rotation solved in the world frame has to be
        // conjugated back into the femur's frame: R_tibia = R_hip^-1 * R_world * R_hip.
        Quat local = hipRotation.conjugate().mul(tibiaRotation).mul(hipRotation);
        return new LegPose(hipRotation, local, true);
    }

    /**
     * The tibia rotation that puts this leg's foot on the ground line, given its femur rotation.
     *
     * <p>One implementation for both sides of the body: the only difference between a leg that carries
     * the body and one that merely lies on it is whether the femur was flattened first.
     */
    private static Quat tibiaToGround(LegChain.Leg bind, Quat hipRotation, Quat rotation, double lift,
                                     double fraction) {
        Vec3 up = rotation.rotateInverse(Vec3.UNIT_Y).normalize();
        Vec3 knee = bind.hip().add(hipRotation.rotate(bind.knee().sub(bind.hip())));
        Vec3 tibia = hipRotation.rotate(bind.contact().sub(bind.knee()));
        double kneeY = drawn(knee, rotation, lift).y();
        Vec3 tibiaAxis = unit(tibia.cross(up));
        double tibiaAngle = solveAngle(tibia.dot(up), up.dot(tibiaAxis.cross(tibia)),
                GROUND_MODEL_Y - kneeY);
        return (tibiaAxis.lengthSqr() < 0.5 || tibiaAngle == 0.0
                ? Quat.IDENTITY
                : Quat.fromAxisAngle(tibiaAxis, tibiaAngle * clamp01(fraction)));
    }

    /**
     * The knee curl for a leg that is NOT carrying the body.
     *
     * <p>Both directions are evaluated and the one whose foot ends up higher wins - the fold is a real
     * choice, not a convention, and hard-coding a sign is how a leg ends up 4.8 blocks under the floor on
     * one side of the creature only.
     */
    private static Quat curlQuat(LegChain.Leg bind, Quat rotation, double lift, double fraction) {
        // The fold is about the WORLD's up axis, not the horizontal one the support legs use: folding a
        // 5.67-block tibia upwards swings its tip to 6.9 blocks in the air (measured), which is a taller
        // spike than the straight leg it was supposed to replace. Swinging it sideways keeps the leg at
        // its own height and lays it along the body, which is what a leg that has stopped working does.
        Vec3 up = rotation.rotateInverse(Vec3.UNIT_Y).normalize();
        Vec3 d = bind.contact().sub(bind.knee());
        if (d.cross(up).lengthSqr() < 1.0E-12) {
            return Quat.IDENTITY;
        }
        double angle = Math.toRadians(CURL_DEG) * clamp01(fraction);
        Quat positive = Quat.fromAxisAngle(up, angle);
        Quat negative = Quat.fromAxisAngle(up, -angle);
        // Whichever sign brings the tip closer to the body is the one a limp leg would take.
        double inwardPositive = inwardDistance(bind, rotation, lift, positive).lengthSqr();
        double inwardNegative = inwardDistance(bind, rotation, lift, negative).lengthSqr();
        return inwardPositive <= inwardNegative ? positive : negative;
    }

    /** The tip's horizontal offset from the body's centre, drawn. */
    private static Vec3 inwardDistance(LegChain.Leg bind, Quat rotation, double lift, Quat tilt) {
        Vec3 tip = bind.knee().add(tilt.rotate(bind.contact().sub(bind.knee())));
        Vec3 drawn = drawn(tip, rotation, lift);
        return new Vec3(drawn.x() - PIVOT_CENTRE.x(), 0.0, drawn.z() - PIVOT_CENTRE.z());
    }



    /** {@link #legPose} at the settled pose. */
    public static LegPose legPose(LegChain.Leg bind) {
        return legPose(bind, 1.0, TARGET_PITCH_DEG, TARGET_ROLL_DEG);
    }

    /** The sole of one leg in the model frame, after both joints are solved. */
    public static Vec3 soleModel(LegChain.Leg bind, double fraction, double pitchDeg, double rollDeg) {
        LegPose pose = legPose(bind, fraction, pitchDeg, rollDeg);
        return LegKinematics.sole(bind, pose.hip(), Quat.IDENTITY, pose.tibia());
    }

    /** The sole as the client draws it, at the settled pose. */
    public static Vec3 soleDrawn(LegChain.Leg bind) {
        return rootRotation(TARGET_PITCH_DEG, TARGET_ROLL_DEG)
                .rotate(soleModel(bind, 1.0, TARGET_PITCH_DEG, TARGET_ROLL_DEG))
                .add(settledOffset(TARGET_PITCH_DEG, TARGET_ROLL_DEG));
    }

    /** The knee as the client draws it, at the settled pose. */
    public static Vec3 kneeDrawn(LegChain.Leg bind) {
        LegPose pose = legPose(bind);
        Vec3 knee = bind.hip().add(pose.hip().rotate(bind.knee().sub(bind.hip())));
        return rootRotation(TARGET_PITCH_DEG, TARGET_ROLL_DEG).rotate(knee)
                .add(settledOffset(TARGET_PITCH_DEG, TARGET_ROLL_DEG));
    }

    /**
     * The whole pose for one tick, as the numbers the pose channel publishes (radians, ZYX).
     *
     * @return {@code [leg][0] = femur triple, [leg][1] = tibia triple}, in chain order
     */
    public static double[][][] publishedLegs(LegChain chain, int ticks, double pitchDeg,
                                             double rollDeg) {
        return publishedLegs(chain, ticks, pitchDeg, rollDeg, liftFor(pitchDeg, rollDeg));
    }

    /** The same with an explicit lift. */
    public static double[][][] publishedLegs(LegChain chain, int ticks, double pitchDeg,
                                             double rollDeg, double lift) {
        double[][][] out = new double[chain.size()][2][3];
        double s = fraction(ticks);
        for (int i = 0; i < chain.size(); i++) {
            LegPose pose = legPose(chain.legs().get(i), s, pitchDeg, rollDeg, lift);
            out[i][0] = pose.hip().toEulerZyxRadians();
            out[i][1] = pose.tibia().toEulerZyxRadians();
        }
        return out;
    }

    // ---------------------------------------------------------------- helpers

    /** The client's root-bone transform, as the pose channel asks for it. */
    public static RootPitch rootPitch(double pitchDeg, double rollDeg) {
        Quat rotation = rootRotation(pitchDeg, rollDeg);
        Vec3 pivot = LegKinematics.ROOT_PIVOT_BLOCKS;
        Vec3 offset = rotation.rotate(pivot).sub(pivot);
        return new RootPitch(0.0, rotation, rotation.conjugate(),
                offset.x(), offset.y(), offset.z());
    }

    /**
     * Solves {@code c cos(phi) + s sin(phi) = target} for the smaller of the two angles.
     *
     * <p>One closed form, used for both joints: the femur solves it against zero (horizontal), the tibia
     * against the height its sole still has to lose. The smaller root is the rotation a joint would
     * actually take; the other one is the same joint folded the long way round.
     */
    static double solveAngle(double c, double s, double target) {
        double radius = Math.hypot(c, s);
        if (radius < 1.0E-12 || !Double.isFinite(radius)) {
            return 0.0;
        }
        double ratio = Math.max(-1.0, Math.min(1.0, target / radius));
        double phase = Math.atan2(s, c);
        double a = phase - Math.acos(ratio);
        double b = phase + Math.acos(ratio);
        return Math.abs(a) <= Math.abs(b) ? a : b;
    }

    /** A unit vector, or zero when the input is degenerate - never a NaN axis into a quaternion. */
    private static Vec3 unit(Vec3 v) {
        return v.lengthSqr() < 1.0E-12 ? Vec3.ZERO : v.normalize();
    }

    private static double clamp01(double value) {
        return value <= 0.0 ? 0.0 : Math.min(1.0, value);
    }
}
