package com.myhd2.hd2enemies.combat.encounter;

/**
 * Planned-versus-placed accounting for one encounter.
 *
 * <p>0005G already produced legitimate {@code planned 24 / placed 21} results: a creature whose
 * spawn position fails every bounded candidate is simply not placed. Recording only "24 planned"
 * and "21 placed" and leaving the reader to work out where the other three went - and what they
 * cost - is exactly the kind of reporting that hides a real leak.
 *
 * <p>So both units are reported separately and both are derived, never stored:
 * <ul>
 *   <li>{@link #refundedCost()} = plannedCost - placedCost, the composition budget handed back,</li>
 *   <li>{@link #placementFailures()} = plannedEntities - placedEntities, the entities that
 *       could not be positioned.</li>
 * </ul>
 *
 * <p>A placement failure <b>must</b> release its runtime reservation. That is the caller's job
 * ({@code SpawnBudget.release}); this record is what makes the amount unambiguous.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 *
 * @param plannedEntities entities the planner bought
 * @param plannedCost     their composition cost, i.e. the plan's spent budget
 * @param placedEntities  entities that actually reached the world
 * @param placedCost      their composition cost
 */
public record PlacementAccounting(int plannedEntities, int plannedCost,
                                  int placedEntities, int placedCost) {

    public PlacementAccounting {
        if (plannedEntities < 0 || plannedCost < 0 || placedEntities < 0 || placedCost < 0) {
            throw new IllegalArgumentException("accounting values must not be negative");
        }
        if (placedEntities > plannedEntities) {
            throw new IllegalArgumentException(
                    "placed entities must not exceed planned entities");
        }
    }

    /** Budget returned because an entity could not be placed. */
    public int refundedCost() {
        return Math.max(0, plannedCost - placedCost);
    }

    /** Entities that were bought and never placed. */
    public int placementFailures() {
        return plannedEntities - placedEntities;
    }

    /** True when everything the planner bought reached the world. */
    public boolean complete() {
        return placementFailures() == 0 && refundedCost() == 0;
    }

    /**
     * The single log/metric line. Deliberately spells out every term, including the ones that
     * are zero: a missing {@code refundedCost} field is indistinguishable from a reader who
     * forgot it exists.
     */
    public String describe() {
        return String.format(
                "plannedEntities=%d placedEntities=%d placementFailures=%d "
                        + "plannedCost=%d placedCost=%d refundedCost=%d",
                plannedEntities, placedEntities, placementFailures(),
                plannedCost, placedCost, refundedCost());
    }
}
