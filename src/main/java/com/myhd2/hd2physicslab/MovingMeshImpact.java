package com.myhd2.hd2physicslab;

import com.myhd2.hd2enemies.combat.ImpactMarks;
import com.myhd2.hd2enemies.combat.TerminidDamageContext;
import com.myhd2.hd2enemies.combat.TerminidHitResolver;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.Vec3;

import java.util.UUID;

public record MovingMeshImpact(UUID target, long tick, Vec3 worldPoint, Vec3 modelPoint, String partId, String bone,
                               ImpactMarks.Contact mark) {
    static void record(Projectile projectile, TerminidEntity target, Vec3 point, ExactMesh.Hit hit,
                       ImpactMarks.Contact mark) {
        if (projectile instanceof StaticMeshShots.ProjectileFrame carrier && hit.part() != null
                && target.definition().part(hit.part()) != null) {
            carrier.hd2lab$recordMeshImpact(new MovingMeshImpact(target.getUUID(), target.level().getGameTime(),
                    point, new Vec3(hit.x(), hit.y(), hit.z()), hit.part(), hit.bone(), mark));
        }
    }

    public static TerminidHitResolver.PartHitResult consume(TerminidEntity target, Entity projectile, Vec3 point) {
        if (point == null || !(projectile instanceof StaticMeshShots.ProjectileFrame carrier)) {
            return null;
        }
        MovingMeshImpact impact = carrier.hd2lab$takeMeshImpact(target.getUUID(), target.level().getGameTime(), point);
        if (impact == null) {
            return null;
        }
        if (MeshTimings.recording()) {
            org.slf4j.LoggerFactory.getLogger("hd2physicslab/ordinary").info(
                    "[mesh-selected] bullet={} id={} uuid={} part={} point={}",
                    projectile.getId(), target.getId(), target.getUUID(), impact.partId(), point);
        }
        var part = target.definition().part(impact.partId());
        return part == null ? null : new TerminidHitResolver.PartHitResult(part, impact.modelPoint(),
                TerminidDamageContext.Precision.RAY, 0.0, true, impact.bone(), impact.mark());
    }
}
