package com.myhd2.hd2enemies.surface;

import net.minecraft.world.entity.Mob;

/**
 * A creature whose back a player can stand on.
 *
 * <p><b>An interface, not a method on the base entity.</b> Work order section 130 requires
 * that ordinary Terminids carry <i>zero</i> ride-surface cost. A component field on
 * {@code TerminidEntity} would be allocated for every Scavenger on the map to serve a feature
 * three species will never use. Implementing this interface is the opt-in.
 *
 * <p>It is also what keeps the backend swappable (section 78). Today the only implementation
 * is the custom one; a future Sable-backed carrier implements the same two methods and
 * nothing in the movement code changes.
 */
public interface IRideableCarrier {

    /** The surface, or null when this carrier has none. */
    RideableSurfaceComponent rideableSurface();

    /**
     * The logical frame of the back, right now.
     * <p>
     * Must not read a render bone: the server does not have one (section 81), and a surface
     * that follows the walk cycle is a vibrating platform.
     */
    SurfaceTransform getSurfaceTransform();

    /** Convenience for the tick driver - avoids a cast at every call site. */
    default Mob asMob() {
        return (Mob) this;
    }
}
