package com.myhd2.hd2enemies.combat.bile;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.Arrays;

/**
 * Pure math utilities shared by server CCD damage and client acid simulation/rendering:
 * <ul>
 *   <li>Exact discrete-tick parabolic ballistic solver (accounts for both gravity and air drag).</li>
 *   <li>Exact analytic 3D segment-to-AABB squared distance and closest points (zero tunneling gaps).</li>
 * </ul>
 */
public final class BileAcidMath {
    private BileAcidMath() {
    }

    /**
     * Solves the initial velocity vector (blocks/tick) so that a packet integrated by
     * {@code v = (v + (0, -gravity, 0)) * drag; p = p + v;} reaches {@code target} from
     * {@code origin} at the chosen nominal flight speed.
     */
    public static Vec3 solveLaunchVelocity(Vec3 origin, Vec3 target, double nominalSpeed,
                                           double gravity, double drag) {
        double dx = target.x - origin.x;
        double dy = target.y - origin.y;
        double dz = target.z - origin.z;
        double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (dist < 1.0E-4D) {
            return new Vec3(0.0D, -0.15D, 0.0D);
        }
        double speed = Math.clamp(nominalSpeed, 0.45D, 2.0D);
        int flightTicks = Math.clamp((int) Math.round(dist / (speed * 0.90D)), 4, 34);

        // Exact closed-form transfer sums for discrete integration:
        //   v_k = d * v_{k-1} - d * g_vec
        //   p_N = p_0 + sum_{k=1..N} v_k = p_0 + A * v_0 - B * g_vec
        double aSum = 0.0D;
        double bSum = 0.0D;
        double dPow = 1.0D;
        double gAcc = 0.0D;
        for (int k = 1; k <= flightTicks; k++) {
            dPow *= drag;
            aSum += dPow;
            gAcc = (gAcc + 1.0D) * drag;
            bSum += gAcc;
        }
        double invA = 1.0D / Math.max(1.0E-4D, aSum);
        double vx = dx * invA;
        double vz = dz * invA;
        double vy = (dy + gravity * bSum) * invA;

        // Clamp unrealistic vertical lob angles while keeping natural parabolic arc.
        double horiz = Math.hypot(vx, vz);
        double maxVy = Math.max(0.45D, horiz * 0.85D);
        vy = Math.clamp(vy, -1.35D, maxVy);

        double mag = Math.sqrt(vx * vx + vy * vy + vz * vz);
        if (mag > 1.90D) {
            double s = 1.90D / mag;
            vx *= s;
            vy *= s;
            vz *= s;
        }
        return new Vec3(vx, vy, vz);
    }

    /**
     * Result of an exact 3D line-segment to AABB closest-point query.
     *
     * @param distanceSq squared Euclidean distance (0 when intersecting)
     * @param segPoint   closest point on segment [a, b]
     * @param boxPoint   closest point inside/on the AABB
     */
    public record ClosestResult(double distanceSq, Vec3 segPoint, Vec3 boxPoint) {
    }

    /**
     * Exact analytic minimum squared distance between segment {@code [a, b]} and {@code box}.
     *
     * <p>The squared distance from {@code P(t) = a + t*(b - a)} to an AABB is a convex piecewise
     * quadratic on {@code t in [0, 1]} whose active face set only changes when {@code P_axis(t)}
     * crosses {@code box.min} or {@code box.max}. Evaluating the closed-form quadratic minimum on
     * each sub-interval yields the exact global minimum with zero discretization gaps.
     */
    public static ClosestResult closestSegmentToAabb(Vec3 a, Vec3 b, AABB box) {
        double dx = b.x - a.x;
        double dy = b.y - a.y;
        double dz = b.z - a.z;

        double[] knots = new double[8];
        int count = 0;
        knots[count++] = 0.0D;
        knots[count++] = 1.0D;
        count = addKnot(knots, count, a.x, dx, box.minX);
        count = addKnot(knots, count, a.x, dx, box.maxX);
        count = addKnot(knots, count, a.y, dy, box.minY);
        count = addKnot(knots, count, a.y, dy, box.maxY);
        count = addKnot(knots, count, a.z, dz, box.minZ);
        count = addKnot(knots, count, a.z, dz, box.maxZ);
        Arrays.sort(knots, 0, count);

        double bestT = 0.0D;
        double bestDistSq = pointToAabbDistSq(a.x, a.y, a.z, box);

        for (int i = 0; i < count - 1; i++) {
            double t0 = knots[i];
            double t1 = knots[i + 1];
            if (t1 - t0 < 1.0E-9D) continue;
            double mid = 0.5D * (t0 + t1);
            double mx = a.x + dx * mid;
            double my = a.y + dy * mid;
            double mz = a.z + dz * mid;

            // On (t0, t1), the active clamped coordinates are constant, so f(t) = q2*t^2 + 2*q1*t + const.
            double q2 = 0.0D;
            double q1 = 0.0D;
            if (mx < box.minX) {
                q2 += dx * dx;
                q1 += (a.x - box.minX) * dx;
            } else if (mx > box.maxX) {
                q2 += dx * dx;
                q1 += (a.x - box.maxX) * dx;
            }
            if (my < box.minY) {
                q2 += dy * dy;
                q1 += (a.y - box.minY) * dy;
            } else if (my > box.maxY) {
                q2 += dy * dy;
                q1 += (a.y - box.maxY) * dy;
            }
            if (mz < box.minZ) {
                q2 += dz * dz;
                q1 += (a.z - box.minZ) * dz;
            } else if (mz > box.maxZ) {
                q2 += dz * dz;
                q1 += (a.z - box.maxZ) * dz;
            }

            double candidateT;
            if (q2 > 1.0E-12D) {
                candidateT = Math.clamp(-q1 / q2, t0, t1);
            } else {
                // Segment lies strictly inside box on this interval -> distance is 0.
                candidateT = mid;
            }
            double px = a.x + dx * candidateT;
            double py = a.y + dy * candidateT;
            double pz = a.z + dz * candidateT;
            double dSq = pointToAabbDistSq(px, py, pz, box);
            if (dSq < bestDistSq) {
                bestDistSq = dSq;
                bestT = candidateT;
                if (bestDistSq <= 1.0E-12D) break;
            }
        }
        // Check endpoint t = 1 as well.
        double endDistSq = pointToAabbDistSq(b.x, b.y, b.z, box);
        if (endDistSq < bestDistSq) {
            bestDistSq = endDistSq;
            bestT = 1.0D;
        }

        double sx = a.x + dx * bestT;
        double sy = a.y + dy * bestT;
        double sz = a.z + dz * bestT;
        double bx = Math.clamp(sx, box.minX, box.maxX);
        double by = Math.clamp(sy, box.minY, box.maxY);
        double bz = Math.clamp(sz, box.minZ, box.maxZ);
        return new ClosestResult(bestDistSq, new Vec3(sx, sy, sz), new Vec3(bx, by, bz));
    }

    public static ClosestResult closestPointToAabb(Vec3 p, AABB box) {
        double bx = Math.clamp(p.x, box.minX, box.maxX);
        double by = Math.clamp(p.y, box.minY, box.maxY);
        double bz = Math.clamp(p.z, box.minZ, box.maxZ);
        double dx = p.x - bx;
        double dy = p.y - by;
        double dz = p.z - bz;
        return new ClosestResult(dx * dx + dy * dy + dz * dz, p, new Vec3(bx, by, bz));
    }

    private static int addKnot(double[] knots, int count, double origin, double delta, double plane) {
        if (Math.abs(delta) < 1.0E-9D) return count;
        double t = (plane - origin) / delta;
        if (t > 0.0D && t < 1.0D && count < knots.length) {
            knots[count++] = t;
        }
        return count;
    }

    private static double pointToAabbDistSq(double x, double y, double z, AABB box) {
        double dx = x < box.minX ? box.minX - x : (x > box.maxX ? x - box.maxX : 0.0D);
        double dy = y < box.minY ? box.minY - y : (y > box.maxY ? y - box.maxY : 0.0D);
        double dz = z < box.minZ ? box.minZ - z : (z > box.maxZ ? z - box.maxZ : 0.0D);
        return dx * dx + dy * dy + dz * dz;
    }
}
