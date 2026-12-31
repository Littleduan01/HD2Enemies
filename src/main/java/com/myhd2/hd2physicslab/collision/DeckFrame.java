package com.myhd2.hd2physicslab.collision;

/** Titan torso grid. The forward section retains P4's top and grip. */
public record DeckFrame(double x, double top, double z, double yaw, double scale) {
    public static final double HEIGHT = 5.23;
    private static final int NX = 4, NZ = 6;
    private static final double DX = 1.9 / NX, DZ = 2.75 / NZ;
    private static final double GRIP = .85;

    // Samples of the intact  shell, in blocks at 1x. Interpolate between plates so
    // the same local foot position gives the same height at every heading.
    private static final double[] REAR = { .40, .73, .96, 1.25, 1.57, 1.87, 2.04, 2.26 };
    private static final double[] RIDGE = { HEIGHT, 4.95, 4.94, 4.49, 4.48, 4.12, 4.10, 3.72 };
    private static final double[] FLANK = { 5.03, 4.78, 4.60, 4.27, 4.24, 3.87, 3.75, 3.53 };

    public static double localHeight(double across, double rear) {
        double side = Math.clamp((Math.abs(across) - .20) / .54, 0, 1);
        int j = 1;
        while (j < REAR.length - 1 && rear > REAR[j]) j++;
        double t = Math.clamp((rear - REAR[j-1]) / (REAR[j] - REAR[j-1]), 0, 1);
        double ridge = RIDGE[j-1] + (RIDGE[j] - RIDGE[j-1]) * t;
        double flank = FLANK[j-1] + (FLANK[j] - FLANK[j-1]) * t;
        // Preserve the whole central saddle and blend the lateral taper into the tail.
        return ridge + (flank - ridge) * side * Math.clamp((rear - .15) / .50, 0, 1);
    }

    public double heightAt(double px, double pz) {
        double c = Math.cos(yaw), s = Math.sin(yaw);
        double u = ((px-x)*c + (pz-z)*s) / scale;
        double v = ((pz-z)*c - (px-x)*s) / scale;
        return top + scale * (localHeight(u, v) - HEIGHT);
    }

    public boolean insideRim(double px, double pz) {
        double c = Math.cos(yaw), s = Math.sin(yaw);
        double u = ((px-x)*c + (pz-z)*s) / scale;
        double v = ((pz-z)*c - (px-x)*s) / scale;
        return v <= 2.26 && (v <= 1.20 || Math.abs(u) <= Math.max(.76, 1.21 - (v - 1.20) * .52));
    }

    @FunctionalInterface
    public interface Cell {
        void add(double minX, double minZ, double maxX, double maxZ);
    }

    // The rotated cell's bounding rectangle has these same half extents at every grid point.
    // Using the same test for movement, sneak and carry keeps seams consistent.
    public boolean overlap(double minX, double minZ, double maxX, double maxZ, Cell sink) {
        double c = Math.cos(yaw) * scale, s = Math.sin(yaw) * scale;
        double hx = (Math.abs(c) * DX + Math.abs(s) * DZ) * .5;
        double hz = (Math.abs(s) * DX + Math.abs(c) * DZ) * .5;
        boolean hit = false;
        for (int i = 0; i < NX; ++i) {
            double u = -.95 + (i + .5) * DX;
            for (int j = 0; j < NZ; ++j) {
                double v = -.6 + (j + .5) * DZ;
                double a = x + c * u - s * v, b = z + s * u + c * v;
                if (a + hx <= minX || a - hx >= maxX || b + hz <= minZ || b - hz >= maxZ) continue;
                if (sink == null) return true;
                sink.add(a - hx, b - hz, a + hx, b + hz);
                hit = true;
            }
        }
        return hit;
    }

    public record Shift(double x, double y, double z) {}

    /** Reject discontinuities. Always use the previous origin for the rotation radius. */
    public Shift carryTo(DeckFrame next, double px, double pz) {
        double dx = next.x - x, dy = next.top - top, dz = next.z - z;
        if (scale != next.scale || dx * dx + dz * dz > 4 || Math.abs(dy) > 2.1) return null;
        double turn = next.yaw - yaw;
        if (Math.cos(turn) < .5) return null;
        double c = Math.cos(turn) - 1, s = Math.sin(turn);
        double rx = px - x, rz = pz - z;
        return new Shift(dx + GRIP * (c * rx - s * rz), dy, dz + GRIP * (s * rx + c * rz));
    }
}
