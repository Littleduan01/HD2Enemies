package com.myhd2.hd2enemies.combat;

import com.myhd2.hd2enemies.combat.director.CombatConfig;
import com.myhd2.hd2enemies.combat.director.CombatConfigLoader;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.network.RicochetVfxPayload;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * The visible half of a ricochet: computes server-authoritative LOS-clipped endpoints (blocks
 * and secondary entities both cut it short so a ricochet never reveals targets behind cover)
 * and broadcasts {@link RicochetVfxPayload} for the custom GLSL tracer ribbon, carapace graze
 * flash, and 3D ballistic sparks.
 *
 * <p>Legacy vanilla particles are kept ONLY as a fallback when no client on the server
 * advertises the optional {@code hd2enemies:ricochet_vfx} channel.
 */
public final class RicochetTrace {

    private RicochetTrace() {
    }

    /** Server-clipped ricochet ray endpoint and whether a block/entity stopped it early. */
    public record ClipResult(Vec3 endPos, boolean hitObstacle) {
    }

    /** Distance between fallback streak particles, in blocks. */
    private static final double STEP = 0.7D;
    /** Hard cap on fallback points. */
    private static final int MAX_POINTS = 40;

    /**
     * Computes the LOS-safe endpoint of a ricochet ray against blocks and living entities
     * (excluding {@code terminid} which deflected the shot).
     */
    public static ClipResult clip(ServerLevel level, TerminidEntity terminid, Vec3 from, Vec3 dir) {
        CombatConfig cfg = CombatConfigLoader.current();
        double reach = cfg.ricochetTraceBlocks();
        if (reach <= 0.0D || dir == null || dir.lengthSqr() < 1.0E-8D) {
            return new ClipResult(from, false);
        }
        Vec3 unitDir = dir.normalize();
        Vec3 maxTo = from.add(unitDir.scale(reach));
        Vec3 to = maxTo;

        BlockHitResult blockHit = level.clip(new ClipContext(
                from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, terminid));
        if (blockHit.getType() != HitResult.Type.MISS) {
            to = blockHit.getLocation();
        }
        to = clipAgainstEntities(level, terminid, from, to);
        boolean hitObstacle = to.distanceToSqr(maxTo) > 1.0E-4D;
        return new ClipResult(to, hitObstacle);
    }

    /**
     * Broadcasts the custom GLSL ricochet VFX (or falls back to compact particles if no client
     * supports the optional channel).
     */
    public static void emit(ServerLevel level, TerminidEntity terminid,
                            Vec3 from, Vec3 inDir, Vec3 normal, Vec3 bounceDir,
                            boolean bounced, int penetration) {
        if (level == null || from == null) {
            return;
        }
        ClipResult clipped = bounced
                ? clip(level, terminid, from, bounceDir)
                : new ClipResult(from, false);
        int tier = penetration >= 5 ? 2 : (penetration >= 3 ? 1 : 0);
        int seed = (int) (level.getGameTime() * 37L ^ Double.doubleToLongBits(from.x) ^ (terminid.getId() * 19L));

        boolean delivered = RicochetVfxPayload.sendNear(
                level, from, inDir, normal, bounceDir, clipped.endPos(),
                bounced, clipped.hitObstacle(), tier, seed);
        if (!delivered && bounced) {
            spawnLegacyParticles(level, from, clipped);
        }
    }

    /** Legacy convenience entry point retained for existing callers. */
    public static void spawn(ServerLevel level, TerminidEntity terminid, Vec3 from, Vec3 dir) {
        emit(level, terminid, from, dir.scale(-1.0D), dir, dir, true, 2);
    }

    private static void spawnLegacyParticles(ServerLevel level, Vec3 from, ClipResult clipped) {
        FarParticles.send(level, ParticleTypes.ELECTRIC_SPARK,
                from.x, from.y, from.z, 10, 0.14D, 0.14D, 0.14D, 0.28D);
        Vec3 to = clipped.endPos();
        double length = from.distanceTo(to);
        if (length < 1.0E-3D) {
            return;
        }
        int points = (int) Math.min(MAX_POINTS, Math.max(1, Math.floor(length / STEP)));
        for (int i = 1; i <= points; i++) {
            Vec3 p = from.add(to.subtract(from).scale((double) i / points));
            FarParticles.send(level, ParticleTypes.ELECTRIC_SPARK,
                    p.x, p.y, p.z, 1, 0.04D, 0.04D, 0.04D, 0.0D);
        }
        if (clipped.hitObstacle()) {
            FarParticles.send(level, ParticleTypes.ELECTRIC_SPARK,
                    to.x, to.y, to.z, 5, 0.12D, 0.12D, 0.12D, 0.15D);
        }
    }

    /**
     * Pulls {@code to} back to the first entity the segment enters, ignoring the creature the
     * round just bounced off.
     */
    private static Vec3 clipAgainstEntities(ServerLevel level, TerminidEntity bouncedOff,
                                            Vec3 from, Vec3 to) {
        AABB sweep = new AABB(from, to).inflate(1.0D);
        Vec3 nearest = to;
        double best = from.distanceToSqr(to);
        for (Entity candidate : level.getEntities((Entity) null, sweep)) {
            if (candidate == bouncedOff || !candidate.isAlive()) {
                continue;
            }
            var hit = candidate.getBoundingBox().inflate(0.1D).clip(from, to);
            if (hit.isEmpty()) {
                continue;
            }
            double d = from.distanceToSqr(hit.get());
            if (d < best) {
                best = d;
                nearest = hit.get();
            }
        }
        return nearest;
    }
}
