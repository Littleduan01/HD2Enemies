package hd2lab.math;

/**
 * Three mutable doubles, for hot paths that cannot afford to allocate.
 *
 * <p>{@link Vec3} is an immutable record and every arithmetic operation on it allocates. That is the
 * right trade everywhere except inside the constraint solver, where a single tick of four creatures
 * was measured at 4.6 MB. Each constraint owns one or two of these scratch vectors and reuses them;
 * nothing in the solver allocates per row any more.
 */
public final class Vec {

    public double x;
    public double y;
    public double z;

    public Vec() {
    }

    public Vec(double x, double y, double z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public void set(double x, double y, double z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public void setCross(Vec a, Vec b) {
        double cx = a.y * b.z - a.z * b.y;
        double cy = a.z * b.x - a.x * b.z;
        double cz = a.x * b.y - a.y * b.x;
        this.x = cx;
        this.y = cy;
        this.z = cz;
    }

    public void setCross(double ax, double ay, double az, double bx, double by, double bz) {
        double cx = ay * bz - az * by;
        double cy = az * bx - ax * bz;
        double cz = ax * by - ay * bx;
        this.x = cx;
        this.y = cy;
        this.z = cz;
    }

    public double dot(double ox, double oy, double oz) {
        return x * ox + y * oy + z * oz;
    }

    public double length() {
        return Math.sqrt(x * x + y * y + z * z);
    }
}
