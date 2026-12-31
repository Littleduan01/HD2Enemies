package com.myhd2.hd2enemies.surface;

import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * The carrier's logical surface frame: where its back is, and which way it faces.
 *
 * <p><b>Logical, not rendered.</b> This is deliberately NOT read from a GeckoLib bone
 * matrix. Two reasons, and the second is the one that matters:
 * <ol>
 *   <li>The server does not have the client's interpolated bone state, so a server-side
 *       surface derived from bones would disagree with what the player sees;</li>
 *   <li>a back that follows every frame of the walk cycle is a vibrating platform - the
 *       player would be shaken around by the idle animation. The task is explicit that
 *       ordinary locomotion must not move the surface; only charge, crash and shake do.</li>
 * </ol>
 *
 * <p><b>Phase 1: position + yaw only.</b> The research report and the work order both say to
 * prove the frame model before adding degrees of freedom, so pitch and roll are deliberately
 * absent. A quaternion version is the obvious next step and this class is where it goes -
 * nothing outside it assumes the frame is yaw-only.
 *
 * @param position world-space origin of the surface frame (the creature's feet centre)
 * @param yaw      body yaw in degrees, matching {@code Entity#getYRot}
 */
public record SurfaceTransform(Vec3 position, float yaw) {

    /** A frame at the origin facing +Z. Used before the carrier has ticked once. */
    public static final SurfaceTransform IDENTITY = new SurfaceTransform(Vec3.ZERO, 0.0F);

    /**
     * Carrier-local point to world.
     * <p>
     * Local space is the standard Minecraft entity frame: +X right, +Y up, -Z forward at
     * yaw 0. The rotation below is the same one {@code Entity#calculateViewVector} uses, so
     * a local point taken from the model lines up with the world without a second convention
     * to remember.
     */
    public Vec3 localToWorld(Vec3 local) {
        // A positive MC yaw turns local +Z toward -X, just like Charger charge velocity.
        float rad = (com.myhd2.hd2physicslab.collision.ChargerDeck.ENABLED ? yaw : -yaw) * Mth.DEG_TO_RAD;
        double cos = Mth.cos(rad);
        double sin = Mth.sin(rad);
        // Rotate (x, z) about Y by `yaw`, then translate.
        double wx = local.x * cos - local.z * sin;
        double wz = local.x * sin + local.z * cos;
        return new Vec3(position.x + wx, position.y + local.y, position.z + wz);
    }

    /** World point to carrier-local. The exact inverse of {@link #localToWorld}. */
    public Vec3 worldToLocal(Vec3 world) {
        Vec3 rel = world.subtract(position);
        float rad = (com.myhd2.hd2physicslab.collision.ChargerDeck.ENABLED ? -yaw : yaw) * Mth.DEG_TO_RAD;
        double cos = Mth.cos(rad);
        double sin = Mth.sin(rad);
        double lx = rel.x * cos - rel.z * sin;
        double lz = rel.x * sin + rel.z * cos;
        return new Vec3(lx, rel.y, lz);
    }

    /**
     * Where a fixed local anchor ends up once the frame has moved from {@code old} to
     * {@code now}.
     * <p>
     * This difference is the whole mechanism. Applying it through the player's normal
     * movement path is what makes them travel with the creature <i>including its rotation</i> -
     * a player on a turning back who is only translated stays at their old world coordinates
     * and slides off the side.
     */
    public static Vec3 delta(SurfaceTransform old, SurfaceTransform now, Vec3 localAnchor) {
        return now.localToWorld(localAnchor).subtract(old.localToWorld(localAnchor));
    }
}
