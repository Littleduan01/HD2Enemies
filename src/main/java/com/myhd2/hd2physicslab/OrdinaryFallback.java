package com.myhd2.hd2physicslab;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2physicslab.mixin.DamageToleranceAccess;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
public final class OrdinaryFallback {
    private static final Logger LOGGER = LoggerFactory.getLogger("hd2physicslab/ordinary");
    private OrdinaryFallback() {}
    static boolean emptyCorner(boolean matched, double distance, double tolerance) {
        return !matched && Double.isFinite(distance) && Double.isFinite(tolerance)
                && tolerance >= 0 && distance > tolerance;
    }
    public static boolean reject(Projectile projectile, Entity candidate, Vec3 point) {
        if (!OrdinaryMesh.enabled() || !(projectile instanceof StaticMeshShots.ProjectileFrame)
                || !(projectile.getOwner() instanceof ServerPlayer player)
                || !OrdinaryMesh.compatible(player)
                || !(candidate instanceof TerminidEntity target) || target.isMultipartEntity()
                || !MeshClips.smallSpecies(target.speciesId().getPath())
                || !OrdinaryMesh.actor(target) || !target.isAlive() || target.isNoAi()
                || StaticEligibility.hasPoseOverride(target)) return false;
        Vec3 direction = projectile.getDeltaMovement();
        if (!(direction.lengthSqr() > 1.0e-8) || !Double.isFinite(direction.lengthSqr())) return false;
        var result = target.resolveHit(point, point, direction);
        if (result == null || result.part() == null) return false;
        double tolerance = DamageToleranceAccess.hd2lab$missTolerance();
        boolean reject = emptyCorner(result.matchedVolume(), result.distance(), tolerance);
        if (MeshTimings.recording()) {
            LOGGER.info("[hd2fallback] target={} bullet={} matched={} dist={} tolerance={} decision={}",
                    target.getId(), projectile.getId(), result.matchedVolume(), result.distance(), tolerance,
                    reject ? "pass-through" : "keep");
        }
        return reject;
    }
}
