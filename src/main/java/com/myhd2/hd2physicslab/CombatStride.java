package com.myhd2.hd2physicslab;

import hd2lab.body.TitanPoseDriver;
import hd2lab.creature.SnapshotLegOrder;
import hd2lab.gait.AnchorRoot;
import hd2lab.gait.LegChain;
import hd2lab.math.Quat;
import hd2lab.math.Vec3;
import hd2lab.rig.LegKinematics;
import net.minecraft.nbt.CompoundTag;

import java.util.ArrayList;
import java.util.List;

/**
 * Externally driven foot solver for CombatGait.
 * integrates:
 *   - A01: damped walking blast impulse offset + tilt recovery (<= 3 s, 0 clamps)
 *   - A02: R6 AnchorRoot four-leg vertical support & lateral stabilization
 *   - A03: rate-limited slope pitch from front/rear planted supports (0.5 deg/tick)
 * All three features are independently switchable for A/B testing and share ONE
 * pose output (single bone writer per tick).
 */
final class CombatStride {
    interface Floor {
        double height(double x, double z, double y);
    }

    static final double LIFT = 0.74;
    private static final int SHORT_SWING = 6;
    private static final double STRIDE_TRIGGER = 1.12;
    private static final double[] INSET = {1.0, .84, .68, .52, .36, .22};
    private static final double[] SIDE = {0, .52, -.52};
    private static final String[] PHYSICAL = {"fl", "bl", "fr", "br"};
    private static final double MAX_PITCH_DEG = 26.0;
    private static final double PITCH_RATE_DEG = 0.5;
    private static final double MAX_IMPULSE_DV = 0.80;
    private static final double MAX_IMPULSE_OFFSET = 0.72;
    private static final double IMPULSE_OMEGA = 0.22; // settles < 0.01 blk in ~30 ticks (< 3 s)
    private static final double MAX_BLAST_TILT_DEG = 11.0;

    private final LegChain chain;
    private final LegChain.Leg[] legs = new LegChain.Leg[4];
    private final Foot[] feet = new Foot[4];
    private final boolean useImpulse;
    private final boolean useAnchor;
    private final boolean usePitch;
    private final double frontRearSpan;

    private Vec3 previous;
    private double previousYaw;
    private int pair, remaining, swingTicks;
    private boolean longStep;
    // Keep contacts server-side until the matching delayed pose actually goes out.
    record Landing(long sampleTick, Vec3 first, Vec3 second) {}
    private Landing pendingLanding;

    Landing takeLanding(CompoundTag drawn) {
        if (pendingLanding == null || drawn.getLong("sampleTick") < pendingLanding.sampleTick()) return null;
        Landing landing = pendingLanding;
        pendingLanding = null;
        return drawn.getLong("sampleTick") == landing.sampleTick() && !drawn.contains("supportTick")
                ? landing : null;
    }
    private String loss = "";
    private TitanPoseDriver tripod;

    // A02: four-leg vertical support spring
    private AnchorRoot anchorRoot;
    private double lastLiftY = LIFT;
    private double prevOffsetY = LIFT;
    private int oyBlendRemaining;

    // A03: smoothed slope pitch (degrees, positive nose-up)
    private double pitchDeg;

    // A01: walking explosion impulse state (world XZ offset/velocity, recovered via critically damped spring)
    private double impOffX, impOffZ, impVelX, impVelZ;
    private long lastImpulseTick = Long.MIN_VALUE;
    private String lastImpulseSource = "";
    long impulsesApplied, impulsesDeduped;
    double maxImpulseOffset;

    long probes, misses, steps, fallbackPlants, clamps, airTicks, waits, discontinuities;
    long searches, adjusted, unsupported, landChecks;
    double maxContactError;

    private static final class Foot {
        Vec3 plant;
        Vec3 landing;
        Vec3 restAtPlant;
        int plantAge;
    }

    CombatStride(LegChain chain) {
        this(chain, CombatGait.GAIT_IMPULSE, CombatGait.GAIT_ANCHOR, CombatGait.GAIT_PITCH);
    }

    CombatStride(LegChain chain, boolean useImpulse, boolean useAnchor, boolean usePitch) {
        this.chain = chain;
        this.useImpulse = useImpulse;
        this.useAnchor = useAnchor;
        this.usePitch = usePitch;
        for (int i = 0; i < feet.length; ++i) {
            legs[i] = TitanPoseDriver.bakedLeg(chain, i);
            feet[i] = new Foot();
        }
        double frontZ = 0.5 * (legs[0].contact().z() + legs[2].contact().z());
        double rearZ = 0.5 * (legs[1].contact().z() + legs[3].contact().z());
        this.frontRearSpan = Math.max(1.0, Math.abs(rearZ - frontZ));
    }

    void clearFeet() {
        previous = null;
        remaining = 0;
        pendingLanding = null;
        for (Foot foot : feet) {
            foot.plant = null;
            foot.landing = null;
            foot.plantAge = 0;
        }
        anchorRoot = null;
    }

    void clearImpulse() {
        impOffX = impOffZ = impVelX = impVelZ = 0.0;
        lastImpulseTick = Long.MIN_VALUE;
        lastImpulseSource = "";
    }

    double currentPitchDeg() { return pitchDeg; }
    double currentImpulseOffset() { return Math.hypot(impOffX, impOffZ); }
    double currentImpulseSpeed() { return Math.hypot(impVelX, impVelZ); }
    double currentLiftY() { return lastLiftY; }
    AnchorRoot anchorRoot() { return anchorRoot; }

    /**
     * A01: Inject a recoverable horizontal blast impulse into the walking gait.
     * Deduplicates repeated hits from the same source on the same tick.
     */
    boolean applyWalkingImpulse(double worldDx, double worldDz, double dv, long tick, String sourceKey) {
        if (!useImpulse || !(dv > 0.0) || !Double.isFinite(dv)
                || !Double.isFinite(worldDx) || !Double.isFinite(worldDz)) {
            return false;
        }
        if (sourceKey != null && tick == lastImpulseTick && sourceKey.equals(lastImpulseSource)) {
            impulsesDeduped++;
            return false;
        }
        double mag = Math.hypot(worldDx, worldDz);
        double ux, uz;
        if (mag < 1e-4) {
            // Centered blast: deterministic lateral shove so a blast underfoot is never silently dropped.
            ux = 1.0;
            uz = 0.0;
        } else {
            ux = worldDx / mag;
            uz = worldDz / mag;
        }
        double clamped = Math.min(dv, MAX_IMPULSE_DV);
        impVelX += ux * clamped;
        impVelZ += uz * clamped;
        double speed = Math.hypot(impVelX, impVelZ);
        if (speed > MAX_IMPULSE_DV) {
            double s = MAX_IMPULSE_DV / speed;
            impVelX *= s;
            impVelZ *= s;
        }
        lastImpulseTick = tick;
        lastImpulseSource = sourceKey == null ? "" : sourceKey;
        impulsesApplied++;
        return true;
    }

    private void changeLoss(String key) {
        if (loss.equals(key)) return;
        prevOffsetY = lastLiftY;
        oyBlendRemaining = GaitWindow.RELEASE;
        clearFeet();
        loss = key;
        tripod = null;
        if (key.isEmpty()) return;
        for (int i = 0; i < legs.length; i++) {
            if (key.equals(SnapshotLegOrder.boneKeyForLeg(PHYSICAL[i], true))) {
                tripod = new TitanPoseDriver(chain);
                tripod.destroy(i);
                return;
            }
        }
        throw new IllegalArgumentException("unknown limb");
    }

    private void stepImpulse() {
        if (!useImpulse || (impOffX == 0 && impOffZ == 0 && impVelX == 0 && impVelZ == 0)) return;
        double k = IMPULSE_OMEGA * IMPULSE_OMEGA;
        double c = 2.0 * IMPULSE_OMEGA;
        impVelX += -k * impOffX - c * impVelX;
        impVelZ += -k * impOffZ - c * impVelZ;
        impOffX += impVelX;
        impOffZ += impVelZ;
        double dist = Math.hypot(impOffX, impOffZ);
        if (dist > MAX_IMPULSE_OFFSET) {
            double s = MAX_IMPULSE_OFFSET / dist;
            impOffX *= s;
            impOffZ *= s;
            double radial = (impVelX * impOffX + impVelZ * impOffZ) / MAX_IMPULSE_OFFSET;
            if (radial > 0) {
                impVelX -= impOffX / MAX_IMPULSE_OFFSET * radial;
                impVelZ -= impOffZ / MAX_IMPULSE_OFFSET * radial;
            }
            dist = MAX_IMPULSE_OFFSET;
        }
        maxImpulseOffset = Math.max(maxImpulseOffset, dist);
        if (dist < 1e-4 && Math.hypot(impVelX, impVelZ) < 1e-4) {
            impOffX = impOffZ = impVelX = impVelZ = 0.0;
        }
    }

    private void updatePitch() {
        if (!usePitch) {
            pitchDeg = 0.0;
            return;
        }
        double frontSum = 0, rearSum = 0;
        int frontCount = 0, rearCount = 0;
        for (int i = 0; i < 4; i++) {
            Foot foot = feet[i];
            if (foot.plant == null || foot.landing != null) continue;
            if (legs[i].contact().z() < 0) {
                frontSum += foot.plant.y();
                frontCount++;
            } else {
                rearSum += foot.plant.y();
                rearCount++;
            }
        }
        double target = (frontCount > 0 && rearCount > 0)
                ? Math.clamp(Math.toDegrees(Math.atan2(frontSum / frontCount - rearSum / rearCount, frontRearSpan)),
                        -MAX_PITCH_DEG, MAX_PITCH_DEG)
                : 0.0;
        pitchDeg += Math.clamp(target - pitchDeg, -PITCH_RATE_DEG, PITCH_RATE_DEG);
    }

    private List<AnchorRoot.Leg> anchorLegs() {
        List<AnchorRoot.Leg> out = new ArrayList<>(4);
        for (LegChain.Leg leg : legs) {
            out.add(new AnchorRoot.Leg(leg.key(), leg.hip(), leg.contact(), leg.tip().sub(leg.contact())));
        }
        return out;
    }

    private double computeAnchorLift(Vec3 origin, Quat facing, double horizSpeed) {
        if (!useAnchor || tripod != null) return LIFT;
        List<AnchorRoot.Foot> planted = new ArrayList<>(4);
        for (int i = 0; i < 4; i++) {
            Foot f = feet[i];
            if (f.plant == null || f.landing != null) continue;
            planted.add(new AnchorRoot.Foot(legs[i].key(), f.plant, legs[i].maxReachExtended(), f.plantAge));
        }
        if (planted.isEmpty()) return lastLiftY;
        if (anchorRoot == null) {
            Vec3 start = new Vec3(origin.x(), origin.y() + LIFT, origin.z());
            anchorRoot = new AnchorRoot(anchorLegs(), AnchorRoot.Params.titan(), start);
            // Calibrate rest standing height on flat ground relative to nominal floor.
            List<AnchorRoot.Foot> flat = new ArrayList<>(4);
            for (int i = 0; i < 4; i++) {
                flat.add(new AnchorRoot.Foot(legs[i].key(),
                        new Vec3(origin.x(), origin.y(), origin.z()), legs[i].maxReachExtended(), 10));
            }
            anchorRoot.align(start, facing, flat);
        } else {
            // Entity navigation owns world XZ travel; AnchorRoot solves vertical support.
            Vec3 p = anchorRoot.position();
            anchorRoot.setPosition(new Vec3(origin.x(), p.y(), origin.z()));
            Vec3 v = anchorRoot.velocity();
            anchorRoot.setVelocity(new Vec3(0.0, v.y(), 0.0));
        }
        Quat rootRot = facing.mul(Quat.fromAxisAngle(Vec3.UNIT_X, Math.toRadians(pitchDeg)));
        anchorRoot.step(1.0, rootRot, planted, horizSpeed);
        double relY = Math.clamp(anchorRoot.position().y() - origin.y(), LIFT - 0.25, LIFT + 0.55);
        return relY;
    }

    CompoundTag step(long tick, Vec3 origin, double yaw, String missing, Floor floor) {
        return step(tick, origin, yaw, missing, floor, 1.0);
    }

    CompoundTag step(long tick, Vec3 origin, double yaw, String missing, Floor floor, double liftScale) {
        changeLoss(missing);
        if (previous != null && previous.distanceTo(origin) > 1.0) {
            clearFeet();
            discontinuities++;
        }
        Vec3 travel = previous == null ? Vec3.ZERO : origin.sub(previous);
        double horizSpeed = Math.hypot(travel.x(), travel.z());
        double turning = previous == null ? 0 : Math.abs(Math.IEEEremainder(yaw - previousYaw, 360));
        previousYaw = yaw;
        previous = origin;
        Quat facing = Quat.fromAxisAngle(Vec3.UNIT_Y, Math.toRadians(yaw));

        // Step A01 impulse spring first so both foot search and body pose use the same displaced origin.
        stepImpulse();

        // Update A03 slope pitch from currently planted anchors.
        updatePitch();

        // Compute A01 proportional blast tilt in creature-local frame (nose=-Z, +X=right/left).
        double blastPitchDeg = 0.0, blastRollDeg = 0.0;
        if (useImpulse && (impOffX != 0 || impOffZ != 0 || impVelX != 0 || impVelZ != 0)) {
            Vec3 localImp = facing.rotateInverse(new Vec3(impOffX + impVelX * 1.4, 0.0, impOffZ + impVelZ * 1.4));
            blastPitchDeg = Math.clamp(localImp.z() * 14.0, -MAX_BLAST_TILT_DEG, MAX_BLAST_TILT_DEG);
            blastRollDeg = Math.clamp(-localImp.x() * 14.0, -MAX_BLAST_TILT_DEG, MAX_BLAST_TILT_DEG);
        }

        Quat tilt = Quat.fromZyxRadians(
                Math.toRadians(pitchDeg + blastPitchDeg), 0.0, Math.toRadians(blastRollDeg));
        double targetLift = computeAnchorLift(origin, facing, horizSpeed);
        if (oyBlendRemaining > 0) {
            double f = (GaitWindow.RELEASE + 1.0 - oyBlendRemaining) / GaitWindow.RELEASE;
            targetLift = prevOffsetY + (targetLift - prevOffsetY) * f;
            oyBlendRemaining--;
        }
        lastLiftY = targetLift;
        Vec3 localImpOff = facing.rotateInverse(new Vec3(impOffX, 0.0, impOffZ));
        Vec3 translation = new Vec3(localImpOff.x(), targetLift * liftScale, localImpOff.z());
        TitanPoseDriver.Frame limp = null;
        if (tripod != null) {
            if (tripod.stance().walkTicks() < 0 && travel.lengthSqr() > 1.0e-6
                    && tripod.stance().settleTicks() == 200) tripod.startWalk();
            tripod.step();
            limp = tripod.frame();
            tilt = tilt.mul(limp.rotation());
            Vec3 limpTrans = limp.origin().add(0, -0.01, tripod.stance().walkAdvance());
            translation = new Vec3(
                    limpTrans.x() + localImpOff.x(),
                    limpTrans.y() * liftScale,
                    limpTrans.z() + localImpOff.z());
        }

        int supports = tripod == null ? 2 : 3;
        Vec3[] goal = new Vec3[4];
        boolean advance = false;
        // Let a walking body pass over the planted feet before handing off the weight.
        // Retain short corrective steps for pivots, ledges and the three-legged gait.
        boolean cruising = tripod == null && horizSpeed > .012 && turning < 1.5
                && Math.abs(travel.y()) < .35 && currentImpulseOffset() < .12;
        double threshold = cruising ? STRIDE_TRIGGER : .43;
        for (int i = 0; i < 4; i++) {
            var leg = legs[i];
            if (leg.key().equals(loss)) continue;
            Vec3 rest = leg.contact();
            Vec3 endpoint = origin.add(new Vec3(impOffX, 0, impOffZ))
                    .add(facing.rotate(new Vec3(rest.x(), 0, rest.z())));
            goal[i] = endpoint;
            if (feet[i].plant == null || !supported(feet[i].plant, origin.y(), floor)) {
                feet[i].plant = choose(leg, endpoint, origin, facing, translation, tilt, floor);
                feet[i].restAtPlant = endpoint;
                feet[i].plantAge = 0;
                if (feet[i].plant == null) {
                    waits++;
                    clearFeet();
                    return null;
                }
            }
            Vec3 offset = endpoint.sub(feet[i].restAtPlant);
            advance |= Math.hypot(offset.x(), offset.z()) > threshold || Math.abs(offset.y()) > .55;
        }

        if (advance && remaining == 0) {
            longStep = cruising;
            swingTicks = longStep ? Math.clamp((int) Math.round(1.25 / horizSpeed), 8, 14) : SHORT_SWING;
            // Aim ahead of touchdown so the next support phase straddles the rest pose.
            // Limit the lead before testing the real floor, quadrant and three-link reach.
            double lead = longStep ? Math.min(2.65 / horizSpeed, swingTicks - 1
                    + .5 * Math.max(swingTicks, STRIDE_TRIGGER / horizSpeed)) : 2;
            int slot = Math.floorMod(pair++, supports);
            int live = 0;
            for (int i = 0; i < 4; i++) {
                if (goal[i] == null) continue;
                int group = tripod == null ? (i == 0 || i == 3 ? 0 : 1) : live++;
                if (group != slot) continue;
                Vec3 next = goal[i].add(travel.x() * lead, 0, travel.z() * lead);
                Vec3 landing = choose(legs[i], next, origin, facing, translation, tilt, floor);
                if (landing == null) {
                    waits++;
                    clearFeet();
                    return null;
                }
                feet[i].landing = landing;
            }
            remaining = swingTicks;
        }

        CompoundTag pose = new CompoundTag();
        pose.putBoolean("autoGait", true);
        pose.putLong("sampleTick", tick);
        put(pose, "r", tilt);
        pose.putFloat("ox", (float) translation.x());
        pose.putFloat("oy", (float) translation.y());
        pose.putFloat("oz", (float) translation.z());
        pose.putFloat("pitch", (float) (pitchDeg + blastPitchDeg));
        pose.putFloat("roll", (float) blastRollDeg);
        if (tripod != null) pose.putString("cut", loss);

        Vec3 firstTouch = null, secondTouch = null;
        for (int i = 0; i < 4; i++) {
            var leg = legs[i];
            Foot foot = feet[i];
            TitanPoseDriver.Limb channels;
            if (goal[i] == null) {
                channels = limp.legs().get(i);
            } else {
                Vec3 contact = foot.plant;
                boolean touchdown = false;
                if (foot.landing != null) {
                    double f = (swingTicks + 1.0 - remaining) / swingTicks;
                    double ease = f * f * (3 - 2 * f);
                    // Long swings crest late, then drop faster into the planted foot.
                    double height = longStep ? Math.clamp(.42 + .20 * contact.distanceTo(foot.landing), .52, .98) : .42;
                    double arc = longStep ? f * (.58 + .42 * f) : f;
                    contact = contact.lerp(foot.landing, ease).add(0, height * Math.sin(Math.PI * arc), 0);
                    if (remaining == 1) {
                        Vec3 landed = surface(foot.landing, origin.y(), floor);
                        if (landed == null || Math.abs(landed.y() - foot.landing.y()) > .10) {
                            waits++;
                            clearFeet();
                            return null;
                        }
                        touchdown = foot.plant.distanceTo(landed) > .18;
                        foot.restAtPlant = goal[i];
                        contact = foot.plant = landed;
                        foot.landing = null;
                        foot.plantAge = 0;
                        steps++;
                    }
                } else {
                    foot.plantAge++;
                }
                Vec3 local = facing.rotateInverse(contact.sub(origin)).sub(translation).add(0, -.01, 0);
                Vec3 target = tilt.rotateInverse(local);
                if (!reachable(leg, target)) {
                    touchdown = false;
                    fallbackPlants++;
                    contact = choose(leg, goal[i], origin, facing, translation, tilt, floor);
                    if (contact == null) {
                        waits++;
                        clearFeet();
                        return null;
                    }
                    foot.plant = contact;
                    foot.restAtPlant = goal[i];
                    foot.landing = null;
                    foot.plantAge = 0;
                    target = tilt.rotateInverse(facing.rotateInverse(contact.sub(origin))
                            .sub(translation).add(0, -.01, 0));
                }
                channels = TitanPoseDriver.solve(leg, target);
                Vec3 actual = LegKinematics.sole(leg, channels.hip(), channels.mid(), channels.tibia());
                double error = actual.distanceTo(target);
                maxContactError = Math.max(maxContactError, error);
                if (!(error < .001)) {
                    clamps++;
                    clearFeet();
                    return null;
                }
                if (touchdown) {
                    if (firstTouch == null) firstTouch = contact;
                    else secondTouch = contact;
                }
            }
            put(pose, leg.key() + "h", channels.hip());
            put(pose, leg.key() + "m", channels.mid());
            put(pose, leg.key() + "t", channels.tibia());
        }
        if (remaining > 0) remaining--;
        if (firstTouch != null) pendingLanding = new Landing(tick, firstTouch, secondTouch);
        return pose;
    }

    static boolean reachable(LegChain.Leg leg, Vec3 sole) {
        double reach = sole.distanceTo(leg.hip());
        double distal = leg.contact().distanceTo(leg.knee());
        return Math.max(Math.abs(leg.femurA() - leg.femurB()), Math.abs(reach - distal)) + 2e-7
                <= Math.min(leg.femurA() + leg.femurB(), reach + distal);
    }

    private boolean supported(Vec3 contact, double y, Floor floor) {
        landChecks++;
        double h = floor.height(contact.x(), contact.z(), y);
        return Math.abs(h - contact.y()) < 1e-5;
    }

    private Vec3 choose(LegChain.Leg leg, Vec3 desired, Vec3 origin, Quat facing, Vec3 translation,
                        Quat tilt, Floor floor) {
        searches++;
        double dx = desired.x() - origin.x(), dz = desired.z() - origin.z();
        double norm = Math.max(1, Math.hypot(dx, dz));
        for (double inset : INSET) {
            for (double side : SIDE) {
                Vec3 point = origin.add(dx * inset - dz * side / norm, 0, dz * inset + dx * side / norm);
                Vec3 contact = surface(point, origin.y(), floor);
                if (contact == null) continue;
                Vec3 local = facing.rotateInverse(contact.sub(origin));
                if (local.x() * leg.contact().x() <= 0 || local.z() * leg.contact().z() <= 0) continue;
                if (!reachable(leg, tilt.rotateInverse(local.sub(translation).add(0, -.01, 0)))) continue;
                if (inset != 1.0 || side != 0) adjusted++;
                return contact;
            }
        }
        unsupported++;
        return null;
    }

    private Vec3 surface(Vec3 pos, double floorY, Floor floor) {
        probes++;
        double y = floor.height(pos.x(), pos.z(), floorY);
        if (!Double.isFinite(y)) {
            misses++;
            return null;
        }
        return new Vec3(pos.x(), y, pos.z());
    }

    private static void put(CompoundTag tag, String name, Quat q) {
        var angles = q.toEulerZyxRadians();
        tag.putFloat(name + "x", (float) angles[0]);
        tag.putFloat(name + "y", (float) angles[1]);
        tag.putFloat(name + "z", (float) angles[2]);
    }
}
