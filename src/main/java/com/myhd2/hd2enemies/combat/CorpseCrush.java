package com.myhd2.hd2enemies.combat;

import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.entity.terminid.BehemothChargerEntity;
import com.myhd2.hd2enemies.entity.terminid.BileTitanEntity;
import com.myhd2.hd2physicslab.MeshHit;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** Short-lived, server-only impact. Never retained for the rest of the 60-second corpse hold. */
public final class CorpseCrush {
    private static final boolean ENABLED = !Boolean.getBoolean("hd2enemies.disableCorpseCrush");
    // Gameplay tuning for the two body masses, in HD2 health units.
    private static final float TITAN_DAMAGE = 1000, CHARGER_DAMAGE = 300;
    private final Set<UUID> struck = new HashSet<>();

    public static CorpseCrush start(TerminidEntity actor) {
        return ENABLED && (actor instanceof BileTitanEntity || actor instanceof BehemothChargerEntity)
                ? new CorpseCrush() : null;
    }

    public boolean tick(TerminidEntity body, int tick) {
        if (!(body.level() instanceof ServerLevel level) || !body.isDying() || body.isRemoved()) return false;
        boolean titan = body instanceof BileTitanEntity;
        int first = titan ? CorpseFrames.BILE_TITAN_START : CorpseFrames.BEHEMOTH_CHARGER_START;
        int step = titan ? CorpseFrames.BILE_TITAN_STEP : CorpseFrames.BEHEMOTH_CHARGER_STEP;
        CrushBand[][] frames = titan ? CorpseFrames.BILE_TITAN : CorpseFrames.BEHEMOTH_CHARGER;
        if (tick < first || (tick - first) % step != 0) return true;
        int index = (tick - first) / step;
        if (index >= frames.length) return false;
        double scale = MeshHit.renderScaleOf(body);
        if (!(scale > 0 && scale <= 3)) return false;
        double angle = Math.toRadians(180.0 - body.yBodyRot);
        double c = Math.cos(angle), s = Math.sin(angle);
        Vec3 root = body.position();
        AABB query = new AABB(root, root).inflate(3.6 * scale, 3.6 * scale, 3.6 * scale);
        for (LivingEntity victim : level.getEntitiesOfClass(LivingEntity.class, query,
                e -> e != body && e.isAlive() && !e.isRemoved() && !e.isInvulnerable()
                        && (e instanceof ServerPlayer p && !p.isCreative() && !p.isSpectator()
                        || e instanceof TerminidEntity t && !t.isDying()))) {
            if (struck.contains(victim.getUUID())) continue;
            AABB box = victim.getBoundingBox();
            Vec3 center = box.getCenter();
            for (CrushBand band : frames[index]) {
                if (band.zone() == 0 && body.isPartBroken("head")) continue;
                if (!band.touches(c, s, (center.x-root.x)/scale, (center.z-root.z)/scale,
                        box.getXsize()/(2*scale), box.getZsize()/(2*scale),
                        (box.minY-root.y)/scale, (box.maxY-root.y)/scale)) continue;
                // Keep collateral damage on the same side of cover and above solid floors.
                Vec3 from = root.add(0, (band.previousBottom() + .35)*scale, 0);
                if (level.clip(new ClipContext(from, center, ClipContext.Block.COLLIDER,
                        ClipContext.Fluid.NONE, body)).getType() == HitResult.Type.BLOCK) continue;
                struck.add(victim.getUUID());
                float damage = titan ? TITAN_DAMAGE : CHARGER_DAMAGE;
                boolean applied = victim.hurt(body.damageSources().fallingBlock(body), damage);
                HD2Enemies.logger().debug("[crush] body={} victim={} part={} tick={} amount={} applied={}",
                        body.getId(), victim.getId(), band.zone(), tick, damage, applied);
                break;
            }
        }
        return index + 1 < frames.length;
    }
}
