package com.myhd2.hd2enemies.surface;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * One standable rectangle on the creature's back, in carrier-local space.
 *
 * <p><b>Several small patches, not one big box.</b> The research report is specific about
 * this: a single rectangle covering the whole creature lets the player stand on its head,
 * its legs and the air between them. Patches are also how "you cannot stand here" is
 * expressed - a gap between two patches is a hole in the back, and the player falls through
 * it. That is a feature, not a bug: it is what stops the surface from being a lie.
 *
 * <p>A patch is a flat rectangle at a fixed local height. That is enough for a back, and it
 * keeps the height query a constant rather than a mesh lookup. Sloped patches are the next
 * step if a creature ever needs them; nothing here assumes the height is constant beyond
 * {@link #getHeight}.
 *
 * @param id      stable id, reported by {@code /hd2enemy surface status} and stored in the
 *                player's ride state so a detach can say <i>which</i> patch they left
 * @param name    human-readable, for the debug readout
 * @param minX    local-space bounds. Forward is -Z, so a patch on the front of the back has
 *                a more negative Z than one on the rear
 * @param minZ    see {@code minX}
 * @param maxX    see {@code minX}
 * @param maxZ    see {@code minX}
 * @param surfaceY local height of the standing surface. This is the number to tune against
 *                the model - too low and the player's feet sink into the shell, too high and
 *                they hover
 */
public record RideSurfacePatch(int id, String name,
                               double minX, double minZ, double maxX, double maxZ,
                               double surfaceY) {

    /** Is this local point inside the patch's footprint? Y is not considered here. */
    public boolean containsHorizontal(Vec3 local) {
        return local.x >= minX && local.x <= maxX && local.z >= minZ && local.z <= maxZ;
    }

    /** Logical standing height at a local X/Z. Constant today; a method so it need not be. */
    public double getHeight(double localX, double localZ) {
        return surfaceY;
    }

    /** Local-space bounds, for the debug renderer and the broad-phase box. */
    public AABB localBroadBounds() {
        return new AABB(minX, surfaceY - 0.5D, minZ, maxX, surfaceY + 0.5D, maxZ);
    }

    /** How far outside this patch a point is horizontally, or 0 when inside. */
    public double horizontalDistanceTo(Vec3 local) {
        double dx = Math.max(Math.max(minX - local.x, 0.0D), local.x - maxX);
        double dz = Math.max(Math.max(minZ - local.z, 0.0D), local.z - maxZ);
        return Math.sqrt(dx * dx + dz * dz);
    }
}
