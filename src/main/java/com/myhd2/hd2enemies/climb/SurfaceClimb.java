package com.myhd2.hd2enemies.climb;

import net.minecraft.world.entity.Entity;

/** Side-neutral access to the extra root transform, including on tracking start. */
public final class SurfaceClimb {
    private SurfaceClimb() {}

    public static boolean active(Entity entity) {
        return entity instanceof SurfaceCarrier c && (c.surfaceFrame() & SurfacePose.ATTACHED) != 0;
    }

    public static SurfacePose pose(Entity entity, float partialTick) {
        if (!(entity instanceof SurfaceCarrier c)) return SurfacePose.GROUND;
        int now = c.surfaceFrame();
        int old = c.priorSurfaceFrame();
        if ((old | now) == 0) return SurfacePose.GROUND;
        return SurfacePose.between(old, now, height(entity), partialTick);
    }

    static double height(Entity entity) {
        return .5 * Math.max(entity.getBbHeight(),entity.getBbWidth()) + .015;
    }
}
