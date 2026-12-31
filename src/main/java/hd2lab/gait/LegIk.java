package hd2lab.gait;

import hd2lab.math.Quat;
import hd2lab.math.Transform;
import hd2lab.math.Vec3;

/**
 * Closed-form two-bone IK for one leg: given where the hip ended up and where the foot must be,
 * solve the knee. No solver iterations, no matrices - a triangle has a closed form, and a
 * deterministic answer matters more here than generality (a leg that solves differently on two
 * identical ticks is a leg that slides on its own).
 *
 * <p><b>Reach is a first-class result, not an error.</b> The titan's legs sit at 85-88 % of full
 * extension in the bind pose ({@code data/leg_chain_report.txt}), so "the target is farther than
 * the leg can reach" is a normal outcome of walking, not an edge case. When it happens the tip is
 * clamped onto the reach sphere and {@link Solution#clampedBy()} says which limit was hit. That
 * clamp is <b>the</b> source of foot slip in this experiment: the anchor stays where it was
 * planted, the foot cannot follow it, and the residual shows up in the slip metric instead of
 * being hidden.
 *
 * <p><b>The knee's bend plane is the bind plane.</b> The pole reference is the bind-pose
 * {@code knee - hip} offset, projected perpendicular to the hip→ankle direction. Anything else
 * ("knees bend outward", "bend about the body's X axis") needs a per-leg special case and flips
 * a knee through the leg when a target crosses the axis.
 */
public final class LegIk {

    private static final double EPS = 1.0E-9;

    /**
     * @param reachable  true when the target was inside {@code [|l1-l2|, l1+l2]} - i.e. the ankle
     *                   is exactly on its target
     * @param clampedBy  {@code 0} none, {@code +1} over-extended, {@code -1} too close
     * @param reachRatio {@code |hip->target| / (l1 + l2)}: how much of the leg the pose is using
     */
    public record Solution(Vec3 hip, Vec3 knee, Vec3 tip, double reachRatio, boolean reachable,
                           int clampedBy) {
    }

    private LegIk() {
    }

    /**
     * Solves the leg so that the <b>ankle pivot</b> ({@code tip}) reaches {@code targetTip}.
     *
     * <p>The foot itself is not part of the solve on purpose: which point of the foot must be
     * still is a modelling decision (see {@code GaitController}), and folding it in here would
     * hide that decision inside the geometry.
     *
     * @param hip       world position of the hip pivot
     * @param targetTip world position the ankle pivot should occupy
     * @param poleWorld world direction the knee should bend toward (the bind {@code knee-hip}
     *                  vector, rotated by the body)
     */
    public static Solution solve(Vec3 hip, Vec3 targetTip, Vec3 poleWorld, double l1, double l2) {
        Vec3 d = targetTip.sub(hip);
        double dist = d.length();
        double maxReach = l1 + l2;
        double minReach = Math.abs(l1 - l2);

        Vec3 dir;
        if (dist < EPS) {
            // Degenerate: the target is at the hip. Pick a direction that is not "up" so the
            // result is still a defined leg rather than NaN.
            dir = new Vec3(0.0, -0.1, -1.0).normalize();
            dist = EPS;
        } else {
            dir = d.scale(1.0 / dist);
        }

        double clampedDist = dist;
        int clampedBy = 0;
        if (dist > maxReach) {
            clampedDist = maxReach;
            clampedBy = 1;
        } else if (dist < minReach) {
            clampedDist = minReach;
            clampedBy = -1;
        }

        Vec3 tip = hip.add(dir.scale(clampedDist));
        double a = (l1 * l1 - l2 * l2 + clampedDist * clampedDist) / (2.0 * clampedDist);
        double h = Math.sqrt(Math.max(0.0, l1 * l1 - a * a));

        Vec3 pole = poleWorld.sub(dir.scale(poleWorld.dot(dir)));
        if (pole.lengthSqr() < 1.0E-12) {
            // Pole parallel to the leg axis: any perpendicular will do, but it must be stable.
            Vec3 fallback = Math.abs(dir.y()) < 0.9 ? Vec3.UNIT_Y : Vec3.UNIT_X;
            pole = fallback.sub(dir.scale(fallback.dot(dir)));
            if (pole.lengthSqr() < 1.0E-12) {
                pole = Vec3.UNIT_Z.sub(dir.scale(dir.z()));
            }
        }
        pole = pole.normalize();

        Vec3 knee = hip.add(dir.scale(a)).add(pole.scale(h));
        return new Solution(hip, knee, tip, dist / maxReach, clampedBy == 0, clampedBy);
    }

    /**
     * Result of the extendable-femur solve: the usual {@link Solution} plus how far the hip->knee
     * link had to unfold, and the resulting interior angle at {@code mid}.
     *
     * <p>{@code midAngle}` is the number the client's {@code leg2} bone needs. It is reported here
     * rather than written anywhere because the V2 pose protocol only carries two rotations per leg;
     * wiring a third joint through the network and the GeckoLib mixin is the next step, not this one.
     */
    public record Extended(Solution solution, double l1Used, double l1Min, double l1Max,
                           double midAngle, double midAngleBind) {
        public boolean extended() {
            return l1Used > l1Min + 1.0E-9;
        }

        /** How much of the femur's unfold budget this pose used, 0..1. */
        public double unfoldFraction() {
            double span = l1Max - l1Min;
            return span < 1.0E-9 ? 0.0 : (l1Used - l1Min) / span;
        }
    }

    /**
     * Two-bone solve whose <b>first link can lengthen</b>.
     *
     * <p>V2.0 froze the {@code mid} joint, so the hip->knee link was fixed at its folded length
     * (1.88). The rig actually has two femur segments (1.32 + 2.36), so when the target is beyond
     * {@code l1Min + l2} the link may unfold toward {@code l1Max} instead of clamping the foot in
     * mid-air. This is the "the legs have three joints and can extend" fix, kept additive: when the
     * target is inside the folded reach the answer is bit-identical to {@link #solve}.
     *
     * @param l1Min folded hip->knee length (the TSV's {@code l1})
     * @param l1Max straightened hip->knee length ({@code femurA + femurB})
     */
    public static Extended solveExtended(Vec3 hip, Vec3 targetTip, Vec3 poleWorld,
                                         double l1Min, double l1Max, double l2,
                                         double midAngleBind) {
        double dist = targetTip.sub(hip).length();
        double l1 = l1Min;
        if (dist > l1Min + l2) {
            l1 = Math.min(l1Max, dist - l2 + 1.0E-6);
        }
        Solution s = solve(hip, targetTip, poleWorld, l1, l2);
        double mid = midAngleFor(l1, l1Min, l1Max, midAngleBind);
        return new Extended(s, l1, l1Min, l1Max, mid, midAngleBind);
    }

    /**
     * Interior angle at {@code mid} for a given hip->knee length, from the law of cosines on the
     * two femur segments.
     *
     * <p>The segment lengths are recovered from {@code l1Min}, {@code l1Max} and the bind angle:
     * at bind the triangle is closed, so the two segments and the included angle are fixed. This
     * keeps the helper callable with plain doubles (the offline harness and any future runtime code
     * both have the chain, but not necessarily the {@code Leg} record).
     */
    public static double midAngleFor(double femurLength, double l1Min, double l1Max,
                                     double midAngleBind) {
        // femurA + femurB = l1Max; the bind triangle gives the split by the law of cosines:
        // l1Min^2 = a^2 + b^2 - 2ab cos(bind), with a + b = l1Max.
        // Solve for a (one root is the physical one; the other swaps a and b).
        double sum = l1Max;
        double cosBind = Math.cos(midAngleBind);
        double denom = 2.0 * (1.0 + cosBind);
        if (Math.abs(denom) < 1.0E-9) {
            return midAngleBind;
        }
        // a + b = sum and a^2 + b^2 - 2ab cos = l1Min^2  =>  2(1+cos) a^2 - 2(1+cos) sum a + sum^2 - l1Min^2 = 0
        double disc = sum * sum - 4.0 * (sum * sum - l1Min * l1Min) / denom;
        double a = (sum - Math.sqrt(Math.max(0.0, disc))) / 2.0;
        // fall back to the numeric chain if the closed form is degenerate
        if (!Double.isFinite(a) || a <= 0.0 || a >= sum) {
            a = sum / 2.0;
        }
        double b = sum - a;
        double c = Math.max(Math.abs(a - b) + 1.0E-6, Math.min(a + b - 1.0E-6, femurLength));
        return Math.acos((a * a + b * b - c * c) / (2.0 * a * b));
    }


    /**
     * Shortest rotation taking {@code from} onto {@code to}.
     *
     * <p>The antiparallel branch is explicit because the general formula degenerates there
     * ({@code |from x to| -> 0}, so the axis is undefined) and a silent identity would fold a leg
     * inside out.
     */
    public static Quat rotationBetween(Vec3 from, Vec3 to) {
        Vec3 u = from.normalize();
        Vec3 v = to.normalize();
        if (u.lengthSqr() < 0.5 || v.lengthSqr() < 0.5) {
            return Quat.IDENTITY;
        }
        Vec3 cross = u.cross(v);
        double dot = u.dot(v);
        if (cross.lengthSqr() < 1.0E-12) {
            if (dot > 0.0) {
                return Quat.IDENTITY;
            }
            Vec3 helper = Math.abs(u.x()) < 0.9 ? Vec3.UNIT_X : Vec3.UNIT_Y;
            return Quat.fromAxisAngle(u.cross(helper).normalize(), Math.PI);
        }
        return Quat.fromAxisAngle(cross, Math.atan2(cross.length(), dot));
    }

    /**
     * The creature-space bone transform for a rigid group: rotate about {@code bindPoint} by
     * {@code rot} and land {@code bindPoint} on {@code posedPoint}.
     *
     * <p>This is the shape {@code PhysicsPose.bakeWithBones} wants (a map from a primitive's name
     * to a creature-space transform). A GeckoLib adapter needs the <b>parent-relative</b>
     * rotation instead - for the knee that is {@code rotLeg1^-1 * rotKnee} - and the controller
     * exposes both, so the conversion is a lookup rather than a re-derivation.
     */
    public static Transform place(Vec3 bindPoint, Vec3 posedPoint, Quat rot) {
        return new Transform(rot, posedPoint.sub(rot.rotate(bindPoint)));
    }
}
