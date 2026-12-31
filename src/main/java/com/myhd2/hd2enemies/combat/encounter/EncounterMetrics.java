package com.myhd2.hd2enemies.combat.encounter;

/**
 * Bounded per-mission encounter counters.
 *
 * <p>Sums and counters only - <b>no history</b>. A mission must not accumulate one record per
 * encounter for the length of a raid; everything here is O(1) regardless of how long the
 * mission runs, which is the same rule the work order states for the encounter serial.
 *
 * <p>The two accounting layers stay separate and are reported separately:
 * <ul>
 *   <li>composition terms ({@code plannedCost} / {@code placedCost} / {@code refundedCost}),</li>
 *   <li>runtime terms ({@code activeEntities} / {@code activeGroups}), which are read from
 *       {@code SpawnBudget} at the moment of the report rather than mirrored here.</li>
 * </ul>
 * Mirroring the runtime numbers into this class would create a second copy that can disagree
 * with the budget, so they are passed in only when a line is printed.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public final class EncounterMetrics {

    private long encountersPlanned;
    private long encountersPlaced;
    private long plannedEntities;
    private long placedEntities;
    private long plannedCost;
    private long placedCost;
    private long placementFailures;
    private long planRefusals;
    private long breachesStarted;
    private long breachesCompleted;
    private long breachesCancelled;
    private long patrolsSpawned;
    private long groupsRecycled;

    /** A plan was produced and an encounter is being attempted. */
    public void recordPlanned(PlacementAccounting accounting) {
        encountersPlanned++;
        plannedEntities += accounting.plannedEntities();
        plannedCost += accounting.plannedCost();
    }

    /** The attempt finished; {@code accounting} is what actually reached the world. */
    public void recordPlaced(PlacementAccounting accounting) {
        encountersPlaced++;
        placedEntities += accounting.placedEntities();
        placedCost += accounting.placedCost();
        placementFailures += accounting.placementFailures();
    }

    /**
     * A synchronous encounter: planned and placed in the same call.
     *
     * <p>Must not be used for a breach, whose waves land over several seconds - there the plan
     * is recorded when it is frozen and the placement when the last wave resolves, so that a
     * breach still in flight is not counted as a finished encounter.
     */
    public void recordCompleted(PlacementAccounting accounting) {
        recordPlanned(accounting);
        recordPlaced(accounting);
    }

    /** The planner or the runtime budget refused the encounter outright. */
    public void recordPlanRefusal() {
        planRefusals++;
    }

    public void recordBreachStarted() {
        breachesStarted++;
    }

    public void recordBreachFinished(boolean cancelled) {
        if (cancelled) {
            breachesCancelled++;
        } else {
            breachesCompleted++;
        }
    }

    public void recordPatrolSpawned() {
        patrolsSpawned++;
    }

    /**
     * One group removed by the recycle sweep.
     *
     * <p><b>Renamed from {@code patrolsRecycled} on 2026-10-03.</b> The sweep now covers every
     * group the director owns - not only automatic patrols - because once the director's own
     * creatures stopped despawning (see {@code TerminidEntity} persistence), a stranded breach
     * group would otherwise never be cleaned up. A counter called "patrols" that also counts
     * breaches is a counter that lies.
     */
    public void recordGroupRecycled() {
        groupsRecycled++;
    }

    public long encountersPlanned() {
        return encountersPlanned;
    }

    public long encountersPlaced() {
        return encountersPlaced;
    }

    public long plannedEntities() {
        return plannedEntities;
    }

    public long placedEntities() {
        return placedEntities;
    }

    public long plannedCost() {
        return plannedCost;
    }

    public long placedCost() {
        return placedCost;
    }

    public long placementFailures() {
        return placementFailures;
    }

    public long planRefusals() {
        return planRefusals;
    }

    public long breachesStarted() {
        return breachesStarted;
    }

    public long breachesCompleted() {
        return breachesCompleted;
    }

    public long breachesCancelled() {
        return breachesCancelled;
    }

    public long patrolsSpawned() {
        return patrolsSpawned;
    }

    public long groupsRecycled() {
        return groupsRecycled;
    }

    /**
     * Cost terms only. The runtime terms are appended by the director from the live budget.
     *
     * <p>Ordered <b>entities first, then cost</b>, the same way
     * {@link PlacementAccounting#describe()} orders them. The first live-test round pasted this
     * line back as "plannedEntities=0 ... plannedCost=100" - the numbers were right, but cost
     * came before entities while the per-encounter line puts entities first, so two lines saying
     * the same thing read as two different formats. One order, everywhere.
     */
    public String describeCosts() {
        return String.format(
                "encounters=%d/%d planRefusals=%d | plannedEntities=%d placedEntities=%d "
                        + "placementFailures=%d plannedCost=%d placedCost=%d refundedCost=%d",
                encountersPlaced, encountersPlanned, planRefusals,
                plannedEntities, placedEntities, placementFailures,
                plannedCost, placedCost, refundedCost());
    }

    /** Refunded composition cost across the whole mission. */
    public long refundedCost() {
        return Math.max(0L, plannedCost - placedCost);
    }

    /** Mission close: zero everything. Mirrors {@code SpawnBudget.clear()} (section 104). */
    public void clear() {
        encountersPlanned = 0;
        encountersPlaced = 0;
        plannedEntities = 0;
        placedEntities = 0;
        plannedCost = 0;
        placedCost = 0;
        placementFailures = 0;
        planRefusals = 0;
        breachesStarted = 0;
        breachesCompleted = 0;
        breachesCancelled = 0;
        patrolsSpawned = 0;
        groupsRecycled = 0;
    }
}
