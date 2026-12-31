package com.myhd2.hd2enemies.data;

import java.util.List;

/**
 * Whole-entity scalars from the {@code global} block of a species JSON.
 * <p>
 * Split into two halves on purpose:
 * <ul>
 *   <li><b>universal</b> - every Terminid has a main health pool, a stagger threshold and
 *       an overkill rule;</li>
 *   <li><b>species extension</b> - enrage is a Warrior trait. A species JSON that omits
 *       it gets {@code enrageChance = 0}, i.e. no enrage, which is the correct default:
 *       the base class must not hand every creature a last-stand frenzy it was never
 *       designed around.</li>
 * </ul>
 *
 * @param maxHealth          main health pool (HD2 "Main Health"). {@code 0} means "leave the
 *                           registered attribute alone" - but the JSON is the authoritative
 *                           source; the attribute registration is only a safety net
 * @param staggerThreshold   single-hit damage needed to interrupt the entity
 * @param gibOverkillFactor  how many times MAX main health one hit must carry into the main
 *                           pool to burst the body instead of killing it normally.
 *                           {@code 0} disables bursting. Measured against MAX health, not
 *                           remaining: against remaining health EVERY killing blow would
 *                           burst, and a rifle kill should still leave a body
 * @param enrageChance       species extension: probability of a last-stand frenzy when the
 *                           head is destroyed; 0 disables it
 * @param enrageHealth       species extension: health held during the frenzy
 * @param enrageTicks        species extension: frenzy duration
 * @param reinforcementCallerWeight species extension: how willing this species is to be the
 *                           one that breaks off and calls for reinforcements. {@code 0}
 *                           means "never" - a heavy line unit stands and fights. Higher
 *                           wins over lower; ties are broken by distance to the target.
 *                           Data rather than a species check, so the roster can be
 *                           re-balanced without touching the director
 * @param movementPenalty    species extension: movement multiplier by number of broken
 *                           {@code movement_limb}-tagged parts
 */
public record TerminidSettings(
        float maxHealth,
        int staggerThreshold,
        float gibOverkillFactor,
        double enrageChance,
        float enrageHealth,
        int enrageTicks,
        double reinforcementCallerWeight,
        List<MovementPenalty> movementPenalty,
        ChargeTuning charge,
        boolean multipart,
        float bleedPool,
        float bleedPerSecond,
        boolean overkillCap
) {

    /**
     * One row of the movement penalty table.
     *
     * @param brokenAtLeast number of broken movement limbs this row starts applying at
     * @param multiplier    movement speed multiplier once that many are gone
     */
    public record MovementPenalty(int brokenAtLeast, double multiplier) {
    }

    /**
     * Everything the charge state machine reads, in one place.
     * <p>
     * <b>All of it is data (0005H section 49).</b> The alternative - constants scattered
     * across the goal classes - is how a charge ends up with a 40-tick prepare in one file
     * and a 15-tick one in another, and nobody can say which is authoritative.
     *
     * @param minDistance          closer than this the creature melees instead of charging.
     *                             Charging from 2 blocks away is a shove, not a charge
     * @param maxDistance          further than this it just walks. {@code <= 0} disables
     *                             charging for the species entirely
     * @param prepareTicks         the telegraph. It plants its feet and turns to face you;
     *                             the player's window to break line of sight or move
     * @param maxChargeTicks       how long a charge may run before it brakes. Without this a
     *                             missed charge runs to the edge of the world
     * @param recoveryTicks        the winded pause after a charge, whether it hit or missed
     * @param cooldownTicks        before it may charge again
     * @param speedMultiplier      charge speed as a multiple of the entity's MOVEMENT_SPEED
     * @param maxYawChangePerTick  the steering limit. This is the number that makes a charge
     *                             dodgeable: 0 is a straight line, a large value is a
     *                             homing missile and there is no point trying to sidestep
     */
    public record ChargeTuning(
            double minDistance,
            double maxDistance,
            int prepareTicks,
            int maxChargeTicks,
            int recoveryTicks,
            int cooldownTicks,
            double speedMultiplier,
            double maxYawChangePerTick
    ) {
        /** Not a charger: this species never charges. */
        public static final ChargeTuning NONE =
                new ChargeTuning(0.0D, 0.0D, 0, 0, 0, 0, 1.0D, 0.0D);

        public ChargeTuning {
            // A charge with no prepare or no speed cap is not a telegraph, it is a teleport.
            // Falling back to NONE is better than shipping an undodgeable attack.
            if (maxChargeTicks <= 0 || maxDistance <= 0.0D || prepareTicks < 0
                    || speedMultiplier <= 1.0D) {
                minDistance = 0.0D;
                maxDistance = 0.0D;
                prepareTicks = 0;
                maxChargeTicks = 0;
                recoveryTicks = 0;
                cooldownTicks = 0;
                speedMultiplier = 1.0D;
                maxYawChangePerTick = 0.0D;
            }
        }

        public boolean enabled() {
            return maxChargeTicks > 0 && maxDistance > 0.0D;
        }

        public boolean inRange(double distance) {
            return enabled() && distance >= minDistance && distance <= maxDistance;
        }
    }

    /** Never staggers, never enrages, never bursts, keeps the registered max health. */
    public static final TerminidSettings DEFAULT =
            new TerminidSettings(0.0F, Integer.MAX_VALUE, 1.0F, 0.0D, 0.0F, 0, 0.0D,
                    List.of(), ChargeTuning.NONE, false, 0.0F, 0.0F, false);

    public TerminidSettings {
        movementPenalty = movementPenalty == null ? List.of() : List.copyOf(movementPenalty);
        charge = charge == null ? ChargeTuning.NONE : charge;
    }

    /** Whether this species can charge at all. */
    public boolean canCharge() {
        return charge.enabled();
    }

    /**
     * Whether this species registers a {@code PartEntity} per body part (0005H section 29).
     * <p>
     * <b>Opt-in, and off by default.</b> Parts cost one entity per part per creature and they
     * change how the engine raycasts against the creature, so switching them on for a species
     * that has not been tested with them is a gameplay change, not a free improvement. It is
     * data so a species can be flipped without a rebuild.
     */
    public boolean multipart() {
        return multipart;
    }

    /**
     * The bleed pool, in HP. {@code 0} means this species never bleeds.
     * <p>
     * HD2's chart for the Behemoth calls it a second health bar: 1000 points that
     * drain at {@link #bleedPerSecond()} once the creature is wounded in a way that
     * bleeds, during which main health reaching zero does not kill it.
     */
    public boolean canBleed() {
        return bleedPool > 0.0F && bleedPerSecond > 0.0F;
    }

    /**
     * Whether damage beyond a part's remaining HP is discarded instead of transferring.
     * <p>
     * <b>Per species, and OFF by default, because switching it on is a balance change to
     * creatures that were already tuned without it.</b> With it off, a 105-damage rifle
     * transfers 105 x toMain even into a 20 HP Scavenger head - which is what makes a
     * Scavenger die to one headshot, and is the behaviour all three older species were
     * balanced against. Turning it on globally would have quietly made a Scavenger take four
     * headshots, which is not a fix to anything the user reported.
     * <p>
     * It exists because the work order's data section lists an "Overflow Cap" as a real HD2
     * field, and the Behemoth's numbers make the difference enormous: a 3200 recoilless round
     * into a 950 HP tail was transferring 1600 to main health as though the tail had absorbed
     * all of it. Overkill on a part is wasted in HD2 - that is what makes a big part a better
     * target than a small one.
     */
    public boolean overkillCap() {
        return overkillCap;
    }

    /** Ticks the bleed pool would last, for the debug readout. */
    public float bleedSeconds() {
        return canBleed() ? bleedPool / bleedPerSecond : 0.0F;
    }

    /** Whether this species may ever be picked to call for reinforcements. */
    public boolean canCallReinforcements() {
        return reinforcementCallerWeight > 0.0D;
    }

    public boolean enrageEnabled() {
        return enrageChance > 0.0D && enrageTicks > 0;
    }

    public boolean overridesMaxHealth() {
        return maxHealth > 0.0F;
    }

    public boolean gibEnabled() {
        return gibOverkillFactor > 0.0F;
    }

    /**
     * Movement multiplier for a number of broken movement limbs.
     * <p>
     * Walks the table and takes the highest row whose {@code brokenAtLeast} is satisfied,
     * so a 6-legged creature can express "3 legs gone is still fine, 4 is a crawl" without
     * anyone hardcoding {@code brokenLegs == 1 / == 2}.
     */
    public double movementMultiplier(int brokenMovementLimbs) {
        double best = 1.0D;
        int bestAt = 0;
        for (MovementPenalty row : movementPenalty) {
            if (brokenMovementLimbs >= row.brokenAtLeast() && row.brokenAtLeast() >= bestAt) {
                bestAt = row.brokenAtLeast();
                best = row.multiplier();
            }
        }
        return best;
    }

    /** The overkill bar for a given max health, or a negative number when bursting is off. */
    public float gibThreshold(float maxHealth) {
        return gibEnabled() ? maxHealth * gibOverkillFactor : -1.0F;
    }
}
