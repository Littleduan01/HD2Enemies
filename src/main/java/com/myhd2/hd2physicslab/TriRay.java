package com.myhd2.hd2physicslab;
public final class TriRay {
    private TriRay() {
    }
    public static double intersect(double ax, double ay, double az,
                                   double bx, double by, double bz,
                                   double cx, double cy, double cz,
                                   double ox, double oy, double oz,
                                   double dx, double dy, double dz) {
        double e1x = bx - ax;
        double e1y = by - ay;
        double e1z = bz - az;
        double e2x = cx - ax;
        double e2y = cy - ay;
        double e2z = cz - az;
        double px = dy * e2z - dz * e2y;
        double py = dz * e2x - dx * e2z;
        double pz = dx * e2y - dy * e2x;
        double det = e1x * px + e1y * py + e1z * pz;
        if (Math.abs(det) < 1.0e-12) {
            return Double.NaN;
        }
        double inv = 1.0 / det;
        double tx = ox - ax;
        double ty = oy - ay;
        double tz = oz - az;
        double u = (tx * px + ty * py + tz * pz) * inv;
        if (u < 0.0 || u > 1.0) {
            return Double.NaN;
        }
        double qx = ty * e1z - tz * e1y;
        double qy = tz * e1x - tx * e1z;
        double qz = tx * e1y - ty * e1x;
        double v = (dx * qx + dy * qy + dz * qz) * inv;
        if (v < 0.0 || u + v > 1.0) {
            return Double.NaN;
        }
        return (e2x * qx + e2y * qy + e2z * qz) * inv;
    }
    public static double[] closestPointTri(double px, double py, double pz,
                                           double ax, double ay, double az,
                                           double bx, double by, double bz,
                                           double cx, double cy, double cz) {
        double[] result = new double[4];
        closestPointTri(px, py, pz, ax, ay, az, bx, by, bz, cx, cy, cz, result);
        return result;
    }
    private static void closestPointTri(double px, double py, double pz,
                                        double ax, double ay, double az,
                                        double bx, double by, double bz,
                                        double cx, double cy, double cz, double[] result) {
        double abx = bx - ax;
        double aby = by - ay;
        double abz = bz - az;
        double acx = cx - ax;
        double acy = cy - ay;
        double acz = cz - az;
        double apx = px - ax;
        double apy = py - ay;
        double apz = pz - az;
        double d1 = abx * apx + aby * apy + abz * apz;
        double d2 = acx * apx + acy * apy + acz * apz;
        if (d1 <= 0.0 && d2 <= 0.0) {
            pointResult(px, py, pz, ax, ay, az, result);
            return;
        }
        double bpx = px - bx;
        double bpy = py - by;
        double bpz = pz - bz;
        double d3 = abx * bpx + aby * bpy + abz * bpz;
        double d4 = acx * bpx + acy * bpy + acz * bpz;
        if (d3 >= 0.0 && d4 <= d3) {
            pointResult(px, py, pz, bx, by, bz, result);
            return;
        }
        double vc = d1 * d4 - d3 * d2;
        if (vc <= 0.0 && d1 >= 0.0 && d3 <= 0.0) {
            double v = d1 / (d1 - d3);
            double qx = ax + abx * v;
            double qy = ay + aby * v;
            double qz = az + abz * v;
            pointResult(px, py, pz, qx, qy, qz, result);
            return;
        }
        double cpx = px - cx;
        double cpy = py - cy;
        double cpz = pz - cz;
        double d5 = abx * cpx + aby * cpy + abz * cpz;
        double d6 = acx * cpx + acy * cpy + acz * cpz;
        if (d6 >= 0.0 && d5 <= d6) {
            pointResult(px, py, pz, cx, cy, cz, result);
            return;
        }
        double vb = d5 * d2 - d1 * d6;
        if (vb <= 0.0 && d2 >= 0.0 && d6 <= 0.0) {
            double w = d2 / (d2 - d6);
            double qx = ax + acx * w;
            double qy = ay + acy * w;
            double qz = az + acz * w;
            pointResult(px, py, pz, qx, qy, qz, result);
            return;
        }
        double va = d3 * d6 - d5 * d4;
        if (va <= 0.0 && (d4 - d3) >= 0.0 && (d5 - d6) >= 0.0) {
            double w = (d4 - d3) / ((d4 - d3) + (d5 - d6));
            double qx = bx + (cx - bx) * w;
            double qy = by + (cy - by) * w;
            double qz = bz + (cz - bz) * w;
            pointResult(px, py, pz, qx, qy, qz, result);
            return;
        }
        double denom = 1.0 / (va + vb + vc);
        double v = vb * denom;
        double w = vc * denom;
        double qx = ax + abx * v + acx * w;
        double qy = ay + aby * v + acy * w;
        double qz = az + abz * v + acz * w;
        pointResult(px, py, pz, qx, qy, qz, result);
    }
    private static void pointResult(double px, double py, double pz, double x, double y, double z,
                                    double[] result) {
        result[0] = x;
        result[1] = y;
        result[2] = z;
        result[3] = distSq(px, py, pz, x, y, z);
    }
    private static double distSq(double ax, double ay, double az,
                                 double bx, double by, double bz) {
        double dx = ax - bx;
        double dy = ay - by;
        double dz = az - bz;
        return dx * dx + dy * dy + dz * dz;
    }
    public static double[] closestSegSeg(double p1x, double p1y, double p1z,
                                         double q1x, double q1y, double q1z,
                                         double p2x, double p2y, double p2z,
                                         double q2x, double q2y, double q2z) {
        double[] result = new double[3];
        closestSegSeg(p1x, p1y, p1z, q1x, q1y, q1z, p2x, p2y, p2z, q2x, q2y, q2z, result);
        return result;
    }
    private static void closestSegSeg(double p1x, double p1y, double p1z,
                                      double q1x, double q1y, double q1z,
                                      double p2x, double p2y, double p2z,
                                      double q2x, double q2y, double q2z, double[] result) {
        double d1x = q1x - p1x;
        double d1y = q1y - p1y;
        double d1z = q1z - p1z;
        double d2x = q2x - p2x;
        double d2y = q2y - p2y;
        double d2z = q2z - p2z;
        double rx = p1x - p2x;
        double ry = p1y - p2y;
        double rz = p1z - p2z;
        double a = d1x * d1x + d1y * d1y + d1z * d1z;
        double e = d2x * d2x + d2y * d2y + d2z * d2z;
        double f = d2x * rx + d2y * ry + d2z * rz;
        double s;
        double t;
        if (a <= 1.0e-14 && e <= 1.0e-14) {
            s = 0.0;
            t = 0.0;
        } else if (a <= 1.0e-14) {
            s = 0.0;
            t = Math.max(0.0, Math.min(1.0, f / e));
        } else {
            double c = d1x * rx + d1y * ry + d1z * rz;
            if (e <= 1.0e-14) {
                t = 0.0;
                s = Math.max(0.0, Math.min(1.0, -c / a));
            } else {
                double b = d1x * d2x + d1y * d2y + d1z * d2z;
                double denom = a * e - b * b;
                s = denom > 1.0e-14 ? Math.max(0.0, Math.min(1.0, (b * f - c * e) / denom))
                        : 0.0;
                t = (b * s + f) / e;
                if (t < 0.0) {
                    t = 0.0;
                    s = Math.max(0.0, Math.min(1.0, -c / a));
                } else if (t > 1.0) {
                    t = 1.0;
                    s = Math.max(0.0, Math.min(1.0, (b - c) / a));
                }
            }
        }
        double c1x = p1x + d1x * s;
        double c1y = p1y + d1y * s;
        double c1z = p1z + d1z * s;
        double c2x = p2x + d2x * t;
        double c2y = p2y + d2y * t;
        double c2z = p2z + d2z * t;
        result[0] = s;
        result[1] = t;
        result[2] = distSq(c1x, c1y, c1z, c2x, c2y, c2z);
    }
    public static double[] closestSegTri(double ax, double ay, double az,
                                         double bx, double by, double bz,
                                         double cx, double cy, double cz,
                                         double ox, double oy, double oz,
                                         double dx, double dy, double dz,
                                         double tMin, double tMax) {
        double[] result = new double[5];
        closestSegTriSquared(ax, ay, az, bx, by, bz, cx, cy, cz,
                ox, oy, oz, dx, dy, dz, tMin, tMax, Double.POSITIVE_INFINITY, result, new double[4]);
        result[1] = Math.sqrt(result[1]);
        return result;
    }
    static boolean closestSegTriSquared(double ax, double ay, double az,
                                         double bx, double by, double bz,
                                         double cx, double cy, double cz,
                                         double ox, double oy, double oz,
                                         double dx, double dy, double dz,
                                         double tMin, double tMax, double cutoff,
                                         double[] best, double[] scratch) {
        double sx = ox + dx * tMin;
        double sy = oy + dy * tMin;
        double sz = oz + dz * tMin;
        double ex = ox + dx * tMax;
        double ey = oy + dy * tMax;
        double ez = oz + dz * tMax;
        best[1] = cutoff;
        edgeCandidate(sx, sy, sz, ex, ey, ez, ax, ay, az, bx, by, bz, tMin, tMax, best, scratch);
        edgeCandidate(sx, sy, sz, ex, ey, ez, bx, by, bz, cx, cy, cz, tMin, tMax, best, scratch);
        edgeCandidate(sx, sy, sz, ex, ey, ez, cx, cy, cz, ax, ay, az, tMin, tMax, best, scratch);
        closestPointTri(sx, sy, sz, ax, ay, az, bx, by, bz, cx, cy, cz, scratch);
        keepCandidate(tMin, scratch[3], scratch[0], scratch[1], scratch[2], best);
        closestPointTri(ex, ey, ez, ax, ay, az, bx, by, bz, cx, cy, cz, scratch);
        keepCandidate(tMax, scratch[3], scratch[0], scratch[1], scratch[2], best);
        return best[1] < cutoff;
    }
    private static void edgeCandidate(double sx, double sy, double sz, double ex, double ey, double ez,
                                       double ax, double ay, double az, double bx, double by, double bz,
                                       double tMin, double tMax, double[] best, double[] scratch) {
        closestSegSeg(sx, sy, sz, ex, ey, ez, ax, ay, az, bx, by, bz, scratch);
        if (scratch[2] < best[1]) {
            double u = scratch[1];
            keepCandidate(tMin + scratch[0] * (tMax - tMin), scratch[2],
                    ax + (bx - ax) * u, ay + (by - ay) * u, az + (bz - az) * u, best);
        }
    }
    private static void keepCandidate(double t, double distance, double x, double y, double z, double[] best) {
        if (distance < best[1]) {
            best[0] = t;
            best[1] = distance;
            best[2] = x;
            best[3] = y;
            best[4] = z;
        }
    }
}
