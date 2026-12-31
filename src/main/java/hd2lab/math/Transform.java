package hd2lab.math;

/**
 * Rigid transform: rotation then translation ({@code p' = R * p + t}).
 *
 * <p>No scale. V1 explicitly forbids non-uniform scale in the collision path (design
 * §4): a box with three different scales is a different collider type, and letting one in
 * silently is how a hit volume ends up 30% too far out - a bug this project already has a scar
 * from in the production hit resolver.
 */
public record Transform(Quat rotation, Vec3 translation) {

    public static final Transform IDENTITY = new Transform(Quat.IDENTITY, Vec3.ZERO);

    public static Transform of(Vec3 translation) {
        return new Transform(Quat.IDENTITY, translation);
    }

    public static Transform of(Quat rotation) {
        return new Transform(rotation, Vec3.ZERO);
    }

    public Vec3 apply(Vec3 point) {
        return rotation.rotate(point).add(translation);
    }

    /** Direction transform: rotation only, translation must not affect a direction. */
    public Vec3 applyDirection(Vec3 dir) {
        return rotation.rotate(dir);
    }

    public Vec3 applyInverse(Vec3 point) {
        return rotation.rotateInverse(point.sub(translation));
    }

    public Vec3 applyInverseDirection(Vec3 dir) {
        return rotation.rotateInverse(dir);
    }

    /** {@code this ∘ other}: other is applied first. */
    public Transform mul(Transform other) {
        return new Transform(rotation.mul(other.rotation),
                apply(other.translation));
    }

    public Transform inverse() {
        Quat inv = rotation.conjugate();
        return new Transform(inv, inv.rotate(translation).scale(-1.0));
    }

    public boolean isFinite() {
        return translation.isFinite()
                && Double.isFinite(rotation.x()) && Double.isFinite(rotation.y())
                && Double.isFinite(rotation.z()) && Double.isFinite(rotation.w());
    }

    @Override
    public String toString() {
        return "T" + translation + " R" + rotation;
    }
}
