package com.myhd2.hd2enemies.combat;

import com.myhd2.hd2enemies.combat.director.CombatConfig;
import com.myhd2.hd2enemies.combat.director.CombatConfigLoader;
import com.myhd2.hd2enemies.data.TerminidHitTransform;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.tacz.guns.entity.EntityKineticBullet;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Turns an armour ricochet into a physical one: the round bounces off the carapace and
 * carries on, instead of quietly doing nothing.
 * <p>
 * <b>What "ricochet" used to mean here.</b> {@code AP < AV} scored a hit as 0 damage and put
 * "跳弹" in the shooter's action bar. The round itself was spent exactly like a normal hit -
 * so from the player's side an unpenetrable plate and a wall were the same thing: the shot
 * went in and nothing came out. HD2 does not work that way. There, a round that fails to
 * penetrate <b>deflects</b>, and the deflection is a real projectile that can still kill
 * whatever is standing next to the target.
 * <p>
 * <b>Why the reflection happens in world space.</b> The surface normal comes from the hit
 * volume, which lives in model space (see {@link TerminidHitTransform}), but the bullet
 * travels in world space. The normal is therefore converted out through
 * {@link TerminidHitResolver#localToWorldDirection} and the mirror is applied there - a
 * reflection computed in model space would come out pointing the wrong way for any species
 * with a non-default transform.
 * <p>
 * <b>Where the normal comes from.</b> Hit volumes are axis-aligned boxes, so the entry face
 * is an axis and its outward sign is exact - no need to approximate the normal from the
 * impact point. The ray is extended backwards by more than the box's own diagonal first,
 * because the impact point handed to us sits on the creature's <i>bounding box</i> and is
 * frequently already inside the part's volume, where "which face did we enter" has no answer.
 * <p>
 * All four numbers are read from {@code terminid_combat.json} - see {@link CombatConfig}.
 */
public final class TerminidRicochet {

    private TerminidRicochet() {
    }

    /**
     * Bounces the round off the part it just failed to penetrate.
     *
     * @param terminid the creature that deflected the shot
     * @param hit      the resolved part hit, whose volume gives the surface
     * @param worldHit where the shot landed, in world space
     * @param worldDir the bullet's velocity at impact (magnitude is the speed)
     * @param bullet   the projectile; anything that is not a TaCZ kinetic round is left alone
     * @return true when a bounce was requested
     */
    public static boolean bounce(TerminidEntity terminid, TerminidHitResolver.PartHitResult hit,
                                 Vec3 worldHit, Vec3 worldDir, Entity bullet) {
        return bounce(terminid, hit, worldHit, worldDir, bullet, 2);
    }

    /**
     * Bounces the round off the part it just failed to penetrate and emits custom GLSL ricochet VFX.
     */
    public static boolean bounce(TerminidEntity terminid, TerminidHitResolver.PartHitResult hit,
                                 Vec3 worldHit, Vec3 worldDir, Entity bullet, int penetration) {
        if (worldDir == null || worldHit == null
                || !(bullet instanceof EntityKineticBullet kinetic)) {
            return false;
        }
        CombatConfig cfg = CombatConfigLoader.current();
        // 0 speed retention is the off switch: the shot is spent exactly as it was before.
        if (cfg.ricochetSpeedRetention() <= 0.0D
                || kinetic.getRicochetCount() >= cfg.maxRicochetsPerRound()) {
            return false;
        }
        double speed = worldDir.length();
        if (speed < 1.0E-6D) {
            return false;
        }
        Vec3 dir = worldDir.scale(1.0D / speed);

        Vec3 normal = surfaceNormal(terminid, hit, worldHit, dir);
        if (normal == null) {
            return false;
        }
        // d - 2(d·n)n: the standard mirror about the plane the normal defines.
        Vec3 reflected = dir.subtract(normal.scale(2.0D * dir.dot(normal)));
        if (reflected.lengthSqr() < 1.0E-8D) {
            return false;
        }
        Vec3 bounceDir = reflected.normalize();
        Vec3 velocity = bounceDir.scale(speed * cfg.ricochetSpeedRetention());
        kinetic.requestRicochet(velocity, worldHit, (float) cfg.ricochetDamageRetention());
        if (terminid.level() instanceof ServerLevel level) {
            RicochetTrace.emit(level, terminid, worldHit, dir, normal, bounceDir, true, penetration);
        }
        return true;
    }

    /**
     * Emits compact carapace armor-block sparks when a round failed to penetrate ({@code AP < AV})
     * without physically bouncing (e.g. max ricochet count reached or speed retention = 0).
     */
    public static void emitArmorBlock(TerminidEntity terminid, TerminidHitResolver.PartHitResult hit,
                                      Vec3 worldHit, Vec3 worldDir, int penetration) {
        if (worldHit == null || !(terminid.level() instanceof ServerLevel level)) {
            return;
        }
        Vec3 dir = (worldDir != null && worldDir.lengthSqr() > 1.0E-8D)
                ? worldDir.normalize() : new Vec3(0.0D, -1.0D, 0.0D);
        Vec3 normal = surfaceNormal(terminid, hit, worldHit, dir);
        if (normal == null) {
            normal = dir.scale(-1.0D);
        }
        RicochetTrace.emit(level, terminid, worldHit, dir, normal, normal, false, penetration);
    }

    /**
     * Outward surface normal at the impact point, in world space, or null when it cannot be
     * established.
     */
    static Vec3 surfaceNormal(TerminidEntity terminid,
                                      TerminidHitResolver.PartHitResult hit,
                                      Vec3 worldHit, Vec3 dir) {
        boolean collapsed = terminid.collapsed();
        if (!hit.part().hasVolume(collapsed)) {
            return null;
        }
        AABB box = hit.part().volume(collapsed);

        Vec3 localHit = terminid.worldToLocal(worldHit);
        Vec3 localDir = terminid.worldToLocalDirection(dir);
        if (localDir.lengthSqr() < 1.0E-8D) {
            return null;
        }
        localDir = localDir.normalize();

        // Back the ray up by more than the box is wide, so the origin is guaranteed to be
        // outside it. Without this the answer is usually null: the impact point arrives from
        // the creature's bounding box and lands inside the part volume, and a ray that starts
        // inside a box never enters a face.
        double back = 2.0D * box.getSize();
        Vec3 localNormal = TerminidHitResolver.rayBoxEntryNormal(
                localHit.subtract(localDir.scale(back)), localDir, box);
        if (localNormal == null) {
            // Box edge-on to the shot, or the geometry is degenerate. A radial normal is a
            // worse approximation but it always exists, and a slightly wrong bounce beats no
            // bounce at all.
            Vec3 radial = localHit.subtract(box.getCenter());
            if (radial.lengthSqr() < 1.0E-8D) {
                return null;
            }
            localNormal = radial.normalize();
        }
        Vec3 world = TerminidHitResolver.localToWorldDirection(
                terminid.hitTransform(), terminid.yBodyRot, localNormal);
        return world.lengthSqr() < 1.0E-8D ? null : world.normalize();
    }
}
