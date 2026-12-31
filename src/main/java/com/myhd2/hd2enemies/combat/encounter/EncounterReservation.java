package com.myhd2.hd2enemies.combat.encounter;

/**
 * Tracks who still owes the runtime budget what, across a multi-wave encounter
 *.
 *
 * <p>This class exists because the runtime reservation for a breach is taken <b>once</b>, up
 * front, and then resolved piecewise over several seconds by code in three different places:
 * the director's spawn methods convert a wave's reservation into live entities, the wave
 * scheduler hands each wave its slice, and the breach's own finish / cancel path has to hand
 * back whatever never got used.
 *
 * <p>Doing that arithmetic inline in a Minecraft-coupled class is how the mixed-composition
 * breach path ended up double-reserving (it reserved the whole plan at request time and then
 * reserved the wave again inside the spawn call, leaking the difference for the rest of the
 * mission). The rules are therefore stated here, in a class that compiles and runs without a
 * game, and asserted by the offline self-test:
 *
 * <ul>
 *   <li><b>Nothing is released twice.</b> {@link #close()} is idempotent; the second call
 *       releases zero.</li>
 *   <li><b>Nothing is released that was never reserved.</b> Every counter is clamped at zero
 *       and {@link #noteWaveDispatched(int)} refuses to give away more than is left.</li>
 *   <li><b>What the director already resolved is not re-released.</b> When a wave is spawned,
 *       the director converts the wave's reservation itself - including returning the group
 *       slot if it placed nothing. {@link #noteGroupSlotResolved()} records that, so the breach
 *       never hands the same group slot back twice.</li>
 * </ul>
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public final class EncounterReservation {

    private final int plannedEntities;
    private final int plannedCost;

    /** Entities reserved but not yet handed to a wave. */
    private int unresolvedEntities;
    /** Group slots reserved but not yet resolved by a spawn attempt. */
    private int unresolvedGroups;

    private int placedEntities;
    private int placedCost;

    private boolean closed;

    private EncounterReservation(int plannedEntities, int plannedCost, int groups) {
        if (plannedEntities < 0 || plannedCost < 0 || groups < 0) {
            throw new IllegalArgumentException("reservation values must not be negative");
        }
        this.plannedEntities = plannedEntities;
        this.plannedCost = plannedCost;
        this.unresolvedEntities = plannedEntities;
        this.unresolvedGroups = groups;
    }

    /**
     * Opens a ledger for a reservation that has <b>already succeeded</b>.
     *
     * <p>Deliberately not a reserve-then-call helper: {@code SpawnBudget.tryReserve} returns
     * false without changing anything, and a ledger created before that answer would describe a
     * reservation that does not exist.
     */
    public static EncounterReservation open(int plannedEntities, int plannedCost, int groups) {
        return new EncounterReservation(plannedEntities, plannedCost, groups);
    }

    /** One wave's worth of reservation is being handed to the spawn path. */
    public void noteWaveDispatched(int waveEntities) {
        unresolvedEntities = Math.max(0, unresolvedEntities - Math.max(0, waveEntities));
    }

    /**
     * The director has resolved the group slot for this encounter - it either created the group
     * or handed the slot back when nothing could be placed. Either way the breach must not
     * release it again.
     */
    public void noteGroupSlotResolved() {
        unresolvedGroups = 0;
    }

    /** What a wave actually put in the world. */
    public void noteWavePlaced(int placed, int cost) {
        placedEntities += Math.max(0, placed);
        placedCost += Math.max(0, cost);
    }

    /** Entities the breach must still hand back (waves that never ran). */
    public int remainingEntities() {
        return closed ? 0 : unresolvedEntities;
    }

    /** Group slots the breach must still hand back. */
    public int remainingGroups() {
        return closed ? 0 : unresolvedGroups;
    }

    /**
     * Marks the ledger settled.
     *
     * @return true the first time, false afterwards - so a finish path that also runs on cancel
     *         cannot release twice
     */
    public boolean close() {
        if (closed) {
            return false;
        }
        closed = true;
        unresolvedEntities = 0;
        unresolvedGroups = 0;
        return true;
    }

    public boolean isClosed() {
        return closed;
    }

    public int plannedEntities() {
        return plannedEntities;
    }

    public int plannedCost() {
        return plannedCost;
    }

    public int placedEntities() {
        return placedEntities;
    }

    public int placedCost() {
        return placedCost;
    }

    /**
     * The encounter's final accounting.
     *
     * <p>Refunds are derived from planned minus placed, so an entity that was bought and never
     * placed always shows up - whether it failed to find a spot or its wave never ran.
     */
    public PlacementAccounting accounting() {
        return new PlacementAccounting(plannedEntities, plannedCost,
                Math.min(placedEntities, plannedEntities), Math.min(placedCost, plannedCost));
    }

    @Override
    public String toString() {
        return String.format("reservation[%s remainingEntities=%d remainingGroups=%d closed=%s]",
                accounting().describe(), remainingEntities(), remainingGroups(), closed);
    }
}
