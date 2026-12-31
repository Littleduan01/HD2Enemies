package com.myhd2.hd2enemies.combat;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * Everything one hit needs to be resolved, in one object.
 * <p>
 * Before this existed the same six values were threaded through the gun handler and the
 * area-damage handler as separate arguments, and the two paths drifted: explosions carried
 * a {@code DamageSource} but no weapon, gunfire carried a weapon but no blast centre, and
 * neither could express "this is a fragment" without a separate branch. A single context
 * means a new damage source - acid, fire, a future melee bite - only has to build one of
 * these instead of adding another parameter to the pipeline.
 *
 * @param attacker      player to credit, or null for unattributed damage
 * @param weaponId      TaCZ gun id, or null for non-weapon damage
 * @param standardDamage HD2 standard damage of the source
 * @param durableDamage  HD2 durable damage of the source
 * @param penetration    AP value tested against the part's AV
 * @param kind           what produced this hit; drives logging and the species hook
 * @param worldHit       where it landed in world space (approximate - see {@code precision})
 * @param explosionCentre blast centre when the hit came from an explosion, else null
 * @param precision      how the hit position was obtained
 * @param sourceLabel    short tag for the log line
 */
public record TerminidDamageContext(
        ServerPlayer attacker,
        ResourceLocation weaponId,
        float standardDamage,
        float durableDamage,
        int penetration,
        Kind kind,
        Vec3 worldHit,
        Vec3 explosionCentre,
        Precision precision,
        String sourceLabel
) {

    /** What produced the hit. */
    public enum Kind {
        /** A TaCZ bullet. */
        GUN,
        /** An explosion - HD2 defines this as 100% durable damage. */
        EXPLOSION,
        /** A FLAK fragment: a small kinetic hit with a durable component. */
        SHRAPNEL,
        /** A synthetic hit from a debug command. */
        DEBUG,
        /** A heavy object striking one body part. */
        IMPACT,
        /** Player gun melee, including stock and muzzle attacks. */
        MELEE
    }

    /**
     * How the hit position was obtained.
     * <p>
     * {@code RAY} means the bullet's actual path was cast through the hit volumes;
     * {@code APPROXIMATE} means the position was derived from the bullet entity, which is
     * up to one tick of travel out. Keeping this on the context (rather than dropping it
     * once the part is known) is what lets a future exact-hit mixin be added without
     * touching any caller - see {@code GAP-WARRIOR-HITPOS-001}.
     */
    public enum Precision {
        RAY,
        APPROXIMATE,
        NONE
    }

    public static TerminidDamageContext gun(ServerPlayer attacker, ResourceLocation weaponId,
                                            float standard, float durable, int penetration,
                                            Vec3 worldHit, Precision precision) {
        return new TerminidDamageContext(attacker, weaponId, standard, durable, penetration,
                Kind.GUN, worldHit, null, precision, "gun " + weaponId);
    }

    public static TerminidDamageContext explosion(ServerPlayer attacker, float amount,
                                                  int penetration, Vec3 centre) {
        return explosion(attacker, amount, penetration, centre, null);
    }

    /**
     * The same, carrying the weapon that produced the blast.
     *
     * <p>{@code weaponId} used to be hardwired to null here, which meant an explosion could
     * never be attributed to anything: the log said only "explosion", and a kill by blast
     * had no weapon to credit. The blast knows - {@code BlastEntity} carries it - so it is
     * passed through and the source label names it.
     */
    public static TerminidDamageContext explosion(ServerPlayer attacker, float amount,
                                                  int penetration, Vec3 centre,
                                                  ResourceLocation weaponId) {
        // HD2: explosive damage is entirely durable damage, so standard == durable.
        return new TerminidDamageContext(attacker, weaponId, amount, amount, penetration,
                Kind.EXPLOSION, centre, centre, Precision.APPROXIMATE,
                weaponId == null ? "explosion" : "explosion " + weaponId);
    }

    public static TerminidDamageContext shrapnel(ServerPlayer attacker, float amount,
                                                 int penetration, Vec3 origin) {
        return new TerminidDamageContext(attacker, null, amount, amount * 0.5F, penetration,
                Kind.SHRAPNEL, origin, null, Precision.APPROXIMATE, "shrapnel");
    }

    public static TerminidDamageContext impact(ServerPlayer attacker, float amount,
                                               int penetration, Vec3 contact,
                                               ResourceLocation weaponId) {
        return impact(attacker, amount, amount, penetration, contact, weaponId);
    }

    public static TerminidDamageContext impact(ServerPlayer attacker, float standard, float durable,
                                               int penetration, Vec3 contact,
                                               ResourceLocation weaponId) {
        return new TerminidDamageContext(attacker, weaponId, standard, durable, penetration,
                Kind.IMPACT, contact, null, Precision.APPROXIMATE,
                weaponId == null ? "impact" : "impact " + weaponId);
    }

    public static TerminidDamageContext debug(float standard, float durable, int penetration,
                                              String label) {
        return new TerminidDamageContext(null, null, standard, durable, penetration,
                Kind.DEBUG, null, null, Precision.NONE, label);
    }

    public boolean isExplosion() {
        return kind == Kind.EXPLOSION;
    }

    public boolean isShrapnel() {
        return kind == Kind.SHRAPNEL;
    }

    /** Where the damage came from, preferring the blast centre when there is one. */
    public Vec3 origin() {
        if (explosionCentre != null) {
            return explosionCentre;
        }
        return worldHit;
    }

    /** The entity whose position best represents this hit, for fallbacks. */
    public static Vec3 positionOf(Entity entity) {
        return entity == null ? null : entity.position();
    }
}
