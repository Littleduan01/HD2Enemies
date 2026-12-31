package hd2lab.collision;

import hd2lab.math.Vec3;

/** Immutable raycast result. Allocates; use {@link Hit} in hot loops. */
public record ColliderHit(double t, Vec3 point, Vec3 normal, String zone, int childId,
                          String childName, boolean inside) {

    public boolean isHit() {
        return true;
    }

    @Override
    public String toString() {
        return String.format("ColliderHit[%s t=%.4f %s n=%s%s]", zone, t, point, normal,
                inside ? " inside" : "");
    }
}
