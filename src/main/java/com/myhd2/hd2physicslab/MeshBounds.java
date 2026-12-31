package com.myhd2.hd2physicslab;
import java.util.Arrays;
import java.util.Comparator;
final class MeshBounds {
    private static final double EPSILON = 1.0e-10;
    private MeshBounds() {}
    static final class Ray {
        final double x, y, z;
        final double dx, dy, dz;
        private final double ix, iy, iz;
        private final boolean regular;
        Ray(double x, double y, double z, double dx, double dy, double dz) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.dx = dx;
            this.dy = dy;
            this.dz = dz;
            ix = 1.0 / dx;
            iy = 1.0 / dy;
            iz = 1.0 / dz;
            regular = Double.isFinite(ix) && Double.isFinite(iy) && Double.isFinite(iz);
        }
        boolean intersects(double[] bounds, int i, double end, double margin) {
            if (!regular) return intersectsAxial(bounds, i, end, margin);
            double pad = margin + EPSILON;
            double xa = (bounds[i] - pad - x) * ix;
            double xb = (bounds[i + 3] + pad - x) * ix;
            double ya = (bounds[i + 1] - pad - y) * iy;
            double yb = (bounds[i + 4] + pad - y) * iy;
            double za = (bounds[i + 2] - pad - z) * iz;
            double zb = (bounds[i + 5] + pad - z) * iz;
            double enter = Math.max(Math.max(Math.min(xa, xb), Math.min(ya, yb)), Math.max(0.0, Math.min(za, zb)));
            double leave = Math.min(Math.min(Math.max(xa, xb), Math.max(ya, yb)), Math.min(end, Math.max(za, zb)));
            return enter <= leave;
        }
        private boolean intersectsAxial(double[] bounds, int i, double end, double margin) {
            double pad = margin + EPSILON;
            double start = 0.0;
            if (dx != 0.0) {
                double a = (bounds[i] - pad - x) * ix;
                double b = (bounds[i + 3] + pad - x) * ix;
                start = Math.max(start, Math.min(a, b));
                end = Math.min(end, Math.max(a, b));
                if (start > end) {
                    return false;
                }
            } else if (x < bounds[i] - pad || x > bounds[i + 3] + pad) {
                return false;
            }
            if (dy != 0.0) {
                double a = (bounds[i + 1] - pad - y) * iy;
                double b = (bounds[i + 4] + pad - y) * iy;
                start = Math.max(start, Math.min(a, b));
                end = Math.min(end, Math.max(a, b));
                if (start > end) {
                    return false;
                }
            } else if (y < bounds[i + 1] - pad || y > bounds[i + 4] + pad) {
                return false;
            }
            if (dz != 0.0) {
                double a = (bounds[i + 2] - pad - z) * iz;
                double b = (bounds[i + 5] + pad - z) * iz;
                return Math.max(start, Math.min(a, b)) <= Math.min(end, Math.max(a, b));
            }
            return z >= bounds[i + 2] - pad && z <= bounds[i + 5] + pad;
        }
        Ray inBone(double[] xf) {
            double ox = x - xf[9];
            double oy = y - xf[10];
            double oz = z - xf[11];
            return new Ray(xf[0] * ox + xf[3] * oy + xf[6] * oz,
                    xf[1] * ox + xf[4] * oy + xf[7] * oz,
                    xf[2] * ox + xf[5] * oy + xf[8] * oz,
                    xf[0] * dx + xf[3] * dy + xf[6] * dz,
                    xf[1] * dx + xf[4] * dy + xf[7] * dz,
                    xf[2] * dx + xf[5] * dy + xf[8] * dz);
        }
        boolean positive(int axis) {
            return switch (axis) {
                case 0 -> dx >= 0;
                case 1 -> dy >= 0;
                default -> dz >= 0;
            };
        }
    }
    static final class Tree {
        private final double[][] local;
        private final int[] bones;
        private final int[] right;
        private int next;
        Tree(double[][] local) {
            this.local = local;
            Integer[] order = new Integer[local.length];
            int size = 0;
            for (int bone = 0; bone < local.length; bone++) {
                if (local[bone] != null) {
                    order[size++] = bone;
                }
            }
            int nodes = Math.max(0, size * 2 - 1);
            bones = new int[nodes];
            right = new int[nodes];
            if (nodes != 0) {
                build(order, 0, size);
            }
        }
        private int build(Integer[] order, int first, int end) {
            int node = next++;
            if (end - first == 1) {
                bones[node] = order[first];
                return node;
            }
            bones[node] = -1;
            int axis = 0;
            double extent = -1.0;
            for (int candidate = 0; candidate < 3; candidate++) {
                double min = Double.POSITIVE_INFINITY;
                double max = Double.NEGATIVE_INFINITY;
                for (int i = first; i < end; i++) {
                    double center = center(order[i], candidate);
                    min = Math.min(min, center);
                    max = Math.max(max, center);
                }
                if (max - min > extent) {
                    extent = max - min;
                    axis = candidate;
                }
            }
            int splitAxis = axis;
            Arrays.sort(order, first, end, Comparator.comparingDouble(bone -> center(bone, splitAxis)));
            int middle = (first + end) >>> 1;
            build(order, first, middle);
            right[node] = build(order, middle, end);
            return node;
        }
        private double center(int bone, int axis) {
            return (local[bone][axis] + local[bone][axis + 3]) * 0.5;
        }
        double[] pose(double[][] transforms) {
            double[] bounds = new double[bones.length * 6];
            for (int node = bones.length - 1; node >= 0; node--) {
                int dst = node * 6;
                int bone = bones[node];
                if (bone >= 0) {
                    transform(local[bone], transforms[bone], bounds, dst);
                } else {
                    int left = dst + 6;
                    int other = right[node] * 6;
                    for (int axis = 0; axis < 3; axis++) {
                        bounds[dst + axis] = Math.min(bounds[left + axis], bounds[other + axis]);
                        bounds[dst + axis + 3] = Math.max(bounds[left + axis + 3], bounds[other + axis + 3]);
                    }
                }
            }
            return bounds;
        }
        void candidates(double[] bounds, Ray ray, double margin, long[] found, int[] stack) {
            Arrays.fill(found, 0L);
            if (bones.length == 0) {
                return;
            }
            int size = 0;
            stack[size++] = 0;
            while (size > 0) {
                int node = stack[--size];
                if (!ray.intersects(bounds, node * 6, 1.0, margin)) {
                    continue;
                }
                int bone = bones[node];
                if (bone >= 0) {
                    found[bone >>> 6] |= 1L << bone;
                } else {
                    stack[size++] = node + 1;
                    stack[size++] = right[node];
                }
            }
        }
    }
    private static void transform(double[] box, double[] xf, double[] bounds, int dst) {
        double x = (box[0] + box[3]) * 0.5;
        double y = (box[1] + box[4]) * 0.5;
        double z = (box[2] + box[5]) * 0.5;
        double ex = box[3] - x;
        double ey = box[4] - y;
        double ez = box[5] - z;
        for (int axis = 0; axis < 3; axis++) {
            int row = axis * 3;
            double center = xf[row] * x + xf[row + 1] * y + xf[row + 2] * z + xf[9 + axis];
            double extent = Math.abs(xf[row]) * ex + Math.abs(xf[row + 1]) * ey + Math.abs(xf[row + 2]) * ez;
            bounds[dst + axis] = center - extent;
            bounds[dst + axis + 3] = center + extent;
        }
    }
}
