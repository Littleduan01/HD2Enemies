package com.myhd2.hd2physicslab;
public final class WorldChain {
    private WorldChain() {
    }
    public record Xf(double renderScale, double yawDeg, double ex, double ey, double ez) {
        public static Xf model() {
            return new Xf(1.0, 0.0, 0.0, 0.0, 0.0);
        }
    }
    public record Bone(String name, int parent,
                       double rxDeg, double ryDeg, double rzDeg,
                       double px, double py, double pz,
                       double vpx, double vpy, double vpz,
                       double sx, double sy, double sz) {
    }
    private static double[][] identity() {
        return new double[][]{{1, 0, 0, 0}, {0, 1, 0, 0}, {0, 0, 1, 0}, {0, 0, 0, 1}};
    }
    private static double[][] mul(double[][] a, double[][] b) {
        double[][] r = new double[4][4];
        for (int i = 0; i < 4; i++) {
            for (int j = 0; j < 4; j++) {
                double s = 0.0;
                for (int k = 0; k < 4; k++) {
                    s += a[i][k] * b[k][j];
                }
                r[i][j] = s;
            }
        }
        return r;
    }
    private static double[][] translate(double x, double y, double z) {
        double[][] m = identity();
        m[0][3] = x;
        m[1][3] = y;
        m[2][3] = z;
        return m;
    }
    private static double[][] scale(double x, double y, double z) {
        double[][] m = identity();
        m[0][0] = x;
        m[1][1] = y;
        m[2][2] = z;
        return m;
    }
    private static double[][] rotX(double a) {
        double c = Math.cos(a), s = Math.sin(a);
        double[][] m = identity();
        m[1][1] = c;
        m[1][2] = -s;
        m[2][1] = s;
        m[2][2] = c;
        return m;
    }
    private static double[][] rotY(double a) {
        double c = Math.cos(a), s = Math.sin(a);
        double[][] m = identity();
        m[0][0] = c;
        m[0][2] = s;
        m[2][0] = -s;
        m[2][2] = c;
        return m;
    }
    private static double[][] rotZ(double a) {
        double c = Math.cos(a), s = Math.sin(a);
        double[][] m = identity();
        m[0][0] = c;
        m[0][1] = -s;
        m[1][0] = s;
        m[1][1] = c;
        return m;
    }
    private static double[] xform(double[][] m, double[] p) {
        return new double[]{
                m[0][0] * p[0] + m[0][1] * p[1] + m[0][2] * p[2] + m[0][3],
                m[1][0] * p[0] + m[1][1] * p[1] + m[1][2] * p[2] + m[1][3],
                m[2][0] * p[0] + m[2][1] * p[1] + m[2][2] * p[2] + m[2][3]
        };
    }
    public static double[][] rootTransform(Xf xf) {
        double s = xf.renderScale();
        double[][] g = scale(s, s, s);
        g = mul(g, rotY(Math.toRadians(xf.yawDeg())));
        return mul(g, translate(0.0, 0.01, 0.0));
    }
    private static double[][] boneLocal(Bone b) {
        double[] piv = {b.vpx() / 16.0, b.vpy() / 16.0, b.vpz() / 16.0};
        double[] pos = {-b.px() / 16.0, b.py() / 16.0, b.pz() / 16.0};
        double[][] r = mul(mul(rotZ(Math.toRadians(b.rzDeg())),
                rotY(Math.toRadians(b.ryDeg()))),
                rotX(Math.toRadians(b.rxDeg())));
        double[][] m = mul(translate(pos[0], pos[1], pos[2]),
                translate(piv[0], piv[1], piv[2]));
        m = mul(m, r);
        return mul(m, scale(b.sx(), b.sy(), b.sz()));
    }
    public static double[][] modelOrigins(Bone[] bones) {
        double[][] out = new double[bones.length][3];
        double[][][] childPose = new double[bones.length][][];
        for (int i = 0; i < bones.length; i++) {
            Bone b = bones[i];
            double[][] p = b.parent() >= 0 ? childPose[b.parent()] : identity();
            double[][] m = mul(p, boneLocal(b));
            out[i] = xform(m, new double[]{0.0, 0.0, 0.0});
            double[] piv = {b.vpx() / 16.0, b.vpy() / 16.0, b.vpz() / 16.0};
            childPose[i] = mul(m, translate(-piv[0], -piv[1], -piv[2]));
        }
        return out;
    }
    public static double[][] apply(double[][] modelOrigins, Xf xf) {
        double[][] g = rootTransform(xf);
        double[][] out = new double[modelOrigins.length][3];
        for (int i = 0; i < modelOrigins.length; i++) {
            double[] w = xform(g, modelOrigins[i]);
            out[i][0] = w[0] + xf.ex();
            out[i][1] = w[1] + xf.ey();
            out[i][2] = w[2] + xf.ez();
        }
        return out;
    }
    public static double[][] compose(Bone[] bones, Xf xf) {
        double[][] out = new double[bones.length][3];
        double[][][] childPose = new double[bones.length][][];
        double[][] g = rootTransform(xf);
        for (int i = 0; i < bones.length; i++) {
            Bone b = bones[i];
            double[][] p = b.parent() >= 0 ? childPose[b.parent()] : g;
            double[][] m = mul(p, boneLocal(b));
            double[] w = xform(m, new double[]{0.0, 0.0, 0.0});
            out[i][0] = w[0] + xf.ex();
            out[i][1] = w[1] + xf.ey();
            out[i][2] = w[2] + xf.ez();
            double[] piv = {b.vpx() / 16.0, b.vpy() / 16.0, b.vpz() / 16.0};
            childPose[i] = mul(m, translate(-piv[0], -piv[1], -piv[2]));
        }
        return out;
    }
}
