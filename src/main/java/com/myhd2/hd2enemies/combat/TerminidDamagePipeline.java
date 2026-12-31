package com.myhd2.hd2enemies.combat;

import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.data.TerminidPartDefinition;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.entity.terminid.BileTitanEntity;
import com.myhd2.hd2weapons.combat.GunMeleeDamageSource;

/**
 * The one and only Terminid damage resolution.
 * <p>
 * <b>Why it is a single class.</b> The Helldivers damage model has exactly one shape, and
 * every part of it is easy to get subtly wrong:
 * <pre>
 *   AP &gt; AV  -&gt; 100%
 *   AP = AV  -&gt;  65%      (not 50% - the wiki is explicit, and 50% is the number everyone
 *                          remembers from a forum post)
 *   AP &lt; AV  -&gt;   0%      ricochet
 *
 *   effective = floor( STD x (1 - durable%) + DUR x durable% )
 *   final     = effective x penetrationMultiplier x partMultiplier
 *   main      = final x toMain
 * </pre>
 * If a Scavenger, a Hive Guard and a Charger each carried their own copy of that, they would
 * drift within two balance passes and nobody would be able to say which creature was
 * "correct". Species differences belong in the definition (armour, durability, toMain, part
 * HP) and in {@link #onPartDestroyed} - never in the arithmetic.
 * <p>
 * Runs on the hit event only. Nothing here ticks.
 */
public final class TerminidDamagePipeline {

    /** Fraction of damage retained when penetration exactly matches armour. */
    public static final float MATCHED_ARMOR_MULTIPLIER = 0.65F;

    /**
     * Below this the floor is skipped.
     * <p>
     * HD2 floors the durable blend, but a weapon whose per-hit figure is already under 1 - a
     * damage-per-tick flamer, a fractionally converted laser - would be floored away to zero
     * and become incapable of dealing damage at all.
     */
    private static final float FLOOR_GUARD = 1.0F;

    private TerminidDamagePipeline() {
    }

    /**
     * Everything the caller might want to log or show a player.
     *
     * @param dealt         damage applied to the part after all modifiers
     * @param toMain        damage passed through to the main pool
     * @param armor         the part's effective AV, after any broken-plate penalty
     * @param penMultiplier 1.0 / 0.65 / 0.0
     * @param effective     the floored durable blend, before penetration
     * @param broke         true when this hit is what destroyed the part
     * @param gibbed        true when this hit burst the body
     */
    public record HitResult(TerminidPartDefinition part, float dealt, float toMain, int armor,
                            float penMultiplier, float effective, boolean broke, boolean gibbed) {
    }

    /**
     * Applies one hit to one part through the full HD2 pipeline.
     * <p>
     * Shared by gunfire, explosions and fragments so every damage source obeys the same
     * armour, durability and "% to Main" rules. Before this was extracted, area damage
     * bypassed the part system entirely and went straight to vanilla health - a Warrior's
     * AV2 body would ricochet rifle rounds but take full damage from a nearby grenade.
     *
     * @return what happened, for logging and for the debug commands
     */
    public static HitResult apply(TerminidEntity entity, TerminidPartDefinition part,
                                  TerminidDamageContext context) {
        return apply(entity, part, context, null);
    }

    static HitResult apply(TerminidEntity entity, TerminidPartDefinition part,
                           TerminidDamageContext context, String meshBone) {
        if (part == null) {
            return new HitResult(null, 0.0F, 0.0F, 0, 0.0F, 0.0F, false, false);
        }
        if (part.hasTag("behind_leg_plate") && !entity.isPartBroken(part.armorPenaltyFrom())) {
            var plate = entity.definition().part(part.armorPenaltyFrom());
            if (plate != null) part = plate;
        }
        boolean relay = part.hasTag("main_relay");
        int armor = effectiveArmor(entity, part);
        float penMultiplier = penetrationMultiplier(context.penetration(), armor);

        float effective = context.standardDamage() * (1.0F - part.durability())
                + context.durableDamage() * part.durability();
        if (effective >= FLOOR_GUARD) {
            effective = (float) Math.floor(effective);
        }
        float dealt = effective * penMultiplier * part.damageMultiplier();

        // ---- HD2 爆抗: what the armour does to a BLAST WAVE ----
        //
        // Applied here rather than folded into `effective` because it is not a durability or
        // armour property: the chart gives a part both an AV and a separate explosion
        // resistance, and they are independent (the core is AV1 with 100% resistance, the
        // plates are AV4 with 25%). Direct gun hits are untouched - a rifle round is not a
        // blast wave and the chart says nothing about resisting one.
        //
        // Without this a grenade launcher could grind a Behemoth down from the front on its
        // splash alone: its AP3 rounds ricochet off the AV4 plate, but the explosion defaulted
        // to legacy AP4, landed at 65%, and transferred straight to main health through the
        // plate's 100% toMain. The chart's 25% would have cut that by a quarter; the core's
        // 100% is what makes the chart say explosives are poor against an exposed core.
        if (context.kind() == TerminidDamageContext.Kind.EXPLOSION
                || context.kind() == TerminidDamageContext.Kind.SHRAPNEL) {
            dealt *= (1.0F - part.explosionResistance());
        }


        // ---- what the part could actually absorb, BEFORE anything is applied ----
        //
        // This is the number the main-health transfer is based on, and getting it wrong is
        // how a weapon ends up killing a Behemoth faster in MyHD2 than it does in HD2.
        //
        // The old code used the full `dealt`:
        //     partState().damage(part, dealt);   // internally clamps at zero
        //     toMain = dealt * part.toMain();    // ...but this did not
        // So a 3200 recoilless round into the 950 HP tail transferred 3200 x 50% = 1600 to
        // main health even though the tail could only absorb 950. Every point of overkill
        // was counted twice: once as part damage that did not exist, and again as main
        // damage that should never have transferred. Reported as "the recoilless says 3200
        // but the readout says 4800", and as "weapons kill far faster here than in HD2".
        //
        // Overkill on a part is WASTED in HD2 - that is what makes a big part a better
        // target than a small one, and it is why the work order asks for an Overflow Cap.
        // Capping at the part's remaining HP is the natural form of that cap; the explicit
        // `overflowCap` field stays available for a species that wants a different one.
        float absorbable = !relay && entity.settings().overkillCap()
                ? Math.max(0.0F, entity.partHp(part.id()))
                : dealt;

        // A shared HP pool can take several parts down with it, so this returns a LIST.
        // Firing the break effect for only the part that was shot would leave the rest of the
        // group's bones attached - a leg with two of its three boxes still hanging on it.
        java.util.List<com.myhd2.hd2enemies.data.TerminidPartDefinition> broke =
                relay ? java.util.List.of() : entity.partState().damage(part, dealt);
        entity.recordPlateImpact(part, context, meshBone, dealt, !broke.isEmpty());
        // A newly severed tail starts its countdown after this hit transfers to main HP.
        boolean startBleed = !broke.isEmpty() && part.hasTag("bleed_after_transfer") && !entity.isBleeding();
        for (com.myhd2.hd2enemies.data.TerminidPartDefinition brokenPart : broke) {
            if (startBleed && brokenPart.id().equals(part.id())) continue;
            // Mirror the new mask to the client immediately: the renderer hides the bone from
            // the synced mask, so a break that is not published is a limb that stays attached.
            entity.onPartBroken(brokenPart);
        }

        float toMain = Math.min(dealt, absorbable) * part.toMain();
        if (!relay && part.overflowCap() > 0.0F) {
            toMain = Math.min(toMain, part.overflowCap());
        }

        boolean gibbed = false;
        if (toMain > 0.0F) {
            if (relay && entity instanceof BileTitanEntity titan) {
                titan.recordTorsoDamage(part.id(), meshBone, toMain);
            }
            if (entity.shouldGib(toMain)) {
                gib(entity, part, toMain);
                gibbed = true;
            }
            entity.applyMainHealthDamage(toMain);
        }
        if (startBleed) entity.onPartBroken(part);

        if (broke.isEmpty()) {
            // Only stagger when nothing broke: losing a limb already owns the damage
            // controller's animation slot, and a stagger would overwrite that clip.
            // A bash can interrupt through armour. Its force never contributes to HP damage.
            entity.tryStaggerIfHit(context.kind() == TerminidDamageContext.Kind.MELEE
                    ? GunMeleeDamageSource.STAGGER : dealt);
        }

        if (com.myhd2.hd2core.debug.CombatTrace.combat()) {
            HD2Enemies.logger().info(
                    "[HD2Enemies] hit species={} part={} src={} pen={} armor={} penMul={} dur={} "
                            + "toMain={} std {} durDmg {} -> {} | mainToMain {} partHp={}",
                    entity.speciesId(), part.id(), context.sourceLabel(),
                    context.penetration(),
                    armor, penMultiplier, part.durability(), part.toMain(),
                    context.standardDamage(), context.durableDamage(), dealt, toMain,
                    entity.partHp(part.id()));
        } else if (HD2Enemies.logger().isDebugEnabled()) {
            HD2Enemies.logger().debug(
                    "[HD2Enemies] hit species={} part={} src={} pen={} armor={} penMul={} dur={} "
                            + "toMain={} std {} durDmg {} -> {} | mainToMain {} partHp={}",
                    entity.speciesId(), part.id(), context.sourceLabel(),
                    context.penetration(),
                    armor, penMultiplier, part.durability(), part.toMain(),
                    context.standardDamage(), context.durableDamage(), dealt, toMain,
                    entity.partHp(part.id()));
        }

        return new HitResult(part, dealt, toMain, armor, penMultiplier, effective,
                !broke.isEmpty(), gibbed);
    }

    /**
     * HD2 penetration rule, reproduced 1:1.
     * <p>
     * The 65% band is what makes "bring the right tool" matter: matching the armour value is
     * not good enough, you want to exceed it.
     */
    public static float penetrationMultiplier(int penetration, int armor) {
        return switch (Integer.compare(penetration, armor)) {
            case 1 -> 1.0F;
            case 0 -> MATCHED_ARMOR_MULTIPLIER;
            default -> 0.0F;
        };
    }

    /**
     * A part's armour, accounting for any protecting plate that has been destroyed.
     * <p>
     * The Warrior's head drops from AV2 to AV1 once its head plate is gone. This used to be
     * a {@code part == HEAD} check in the Warrior's own handler; it is now the part's
     * {@code armorPenaltyFrom} field, so the next creature with a face plate gets it for
     * free instead of needing a branch.
     */
    public static int effectiveArmor(TerminidEntity entity, TerminidPartDefinition part) {
        if (part.hasTag("fixed_av") || !part.hasArmorDependency()) {
            return part.armor();
        }
        return entity.isPartBroken(part.armorPenaltyFrom())
                ? Math.max(0, part.armor() - 1)
                : part.armor();
    }

    /**
     * Burst lifecycle: mark, then let the species decide what it looks like.
     * <p>
     * The base owns "this creature came apart and must not play a death animation"; the
     * species owns the gore. A future Terminid with acid blood or a metal chassis overrides
     * one method and inherits the rest.
     */
    private static void gib(TerminidEntity entity, TerminidPartDefinition part, float toMain) {
        entity.markGibbed();
        entity.spawnGibEffects(part, toMain);
        HD2Enemies.logger().info(
                "[HD2Enemies] {} [{}] gibbed (overkill): part={} toMain={} threshold={}",
                entity.debugName(), entity.speciesId(), part.id(), toMain,
                entity.gibThreshold());
    }
}
