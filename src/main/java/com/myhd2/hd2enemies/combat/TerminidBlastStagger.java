package com.myhd2.hd2enemies.combat;

import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2weapons.combat.HD2BlastEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;

/**
 * Triggers Terminid impact stagger (and species stagger animations) from nearby HD2 explosions
 * and shockwaves (380mm, OPS, rockets, grenade launchers, grenades, etc.).
 *
 * <p>Event-driven only (no per-tick global scan), skips silent segments (direct-hit companions
 * and ground-fire DoT ticks) so fire ticks never repeatedly stagger bugs.
 */
@EventBusSubscriber(modid = HD2Enemies.MOD_ID)
public final class TerminidBlastStagger {

    private static final double MAX_SHOCK_RADIUS = 24.0D;

    private TerminidBlastStagger() {}

    @SubscribeEvent
    public static void onBlast(HD2BlastEvent event) {
        if (event.silent()) {
            return;
        }
        ServerLevel level = event.level();
        if (level == null || event.radius() <= 0.0F || event.damage() <= 0.0F) {
            return;
        }
        Vec3 centre = event.centre();
        double radius = Math.min(MAX_SHOCK_RADIUS, Math.max(2.0D, event.radius()));
        boolean heavy = event.damage() >= 200.0F || event.radius() >= 5.0F || event.demolitionForce() >= 30;
        double staggerReach = heavy ? radius : radius * 0.65D;

        AABB box = new AABB(centre, centre).inflate(radius);
        for (TerminidEntity entity : level.getEntitiesOfClass(TerminidEntity.class, box,
                e -> e.isAlive() && !e.isDying())) {
            double dist = Math.sqrt(entity.getBoundingBox().distanceToSqr(centre));
            if (dist > staggerReach) {
                continue;
            }
            // A01: avoid double-stagger / velocity reset on an active walking CombatGait Titan.
            if (com.myhd2.hd2physicslab.CombatGait.suppressesBlastStagger(entity)) {
                continue;
            }
            // Super-heavy AV4 Bile Titan ignores stagger/knockback from low-AP or non-heavy blasts.
            if (entity instanceof com.myhd2.hd2enemies.entity.terminid.BileTitanEntity
                    && !canStaggerSuperHeavy(event, heavy)) {
                continue;
            }
            // Play the species' stagger animation + interrupt attacks/navigation first
            // (tryStagger resets deltaMovement), then apply a brief recoil shove.
            boolean staggered = entity.tryStagger();
            if (staggered) {
                Vec3 diff = entity.position().subtract(centre);
                Vec3 flat = new Vec3(diff.x, 0.0D, diff.z);
                if (flat.lengthSqr() > 1.0E-4D) {
                    double falloff = Math.max(0.25D, 1.0D - dist / radius);
                    double strength = (heavy ? 0.55D : 0.30D) * falloff;
                    Vec3 push = flat.normalize().scale(strength);
                    entity.push(push.x, 0.14D * falloff, push.z);
                    entity.hurtMarked = true;
                }
            }
        }
    }

    private static boolean canStaggerSuperHeavy(HD2BlastEvent event, boolean heavy) {
        var credit = event.credit();
        if (credit != null && credit.gunId() != null) {
            var opt = com.myhd2.hd2weapons.data.HD2WeaponRegistry.get(credit.gunId());
            if (opt.isPresent()) {
                int ap = opt.get().explosionPenetration();
                if (ap > 0) {
                    return ap >= 4;
                }
            }
        }
        return heavy;
    }
}
