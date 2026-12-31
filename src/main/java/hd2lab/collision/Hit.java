package hd2lab.collision;

/**
 * Mutable raycast result sink.
 *
 * <p>Every hot path in V1 writes here instead of allocating a hit object. The design note (§11)
 * allows a small hit result but requires it to be measured separately, so both exist: this sink
 * for the benchmark's steady state, and {@link ColliderHit} for readable test code. A raycast
 * loop that can hand in a reusable sink is what makes "0 allocation per ray" a number instead of
 * a hope.
 */
public final class Hit {

    public boolean hit;
    /** Distance along the (unit) ray direction. */
    public double t;
    public double x;
    public double y;
    public double z;
    public double nx;
    public double ny;
    public double nz;
    /** Damage zone of the collider that was hit, never null (defaults to {@code "unnamed"}). */
    public String zone = "unnamed";
    /** Index of the compound child that was hit, -1 for a top-level collider. */
    public int childId = -1;
    /** Name of the compound child that was hit, null for a top-level collider. */
    public String childName;
    /** True when the ray started inside the collider (entry distance is meaningless then). */
    public boolean inside;

    public Hit clear() {
        hit = false;
        t = 0.0;
        x = 0.0;
        y = 0.0;
        z = 0.0;
        nx = 0.0;
        ny = 0.0;
        nz = 0.0;
        zone = "unnamed";
        childId = -1;
        childName = null;
        inside = false;
        return this;
    }

    public ColliderHit toImmutable() {
        return new ColliderHit(t, new hd2lab.math.Vec3(x, y, z), new hd2lab.math.Vec3(nx, ny, nz),
                zone, childId, childName, inside);
    }

    @Override
    public String toString() {
        return hit ? String.format("hit %s t=%.4f at (%.3f, %.3f, %.3f) n=(%.2f, %.2f, %.2f)%s",
                zone, t, x, y, z, nx, ny, nz, inside ? " [inside]" : "")
                : "miss";
    }
}
