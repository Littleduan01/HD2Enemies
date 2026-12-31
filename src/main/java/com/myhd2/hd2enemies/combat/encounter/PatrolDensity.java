package com.myhd2.hd2enemies.combat.encounter;

/**
 * How many automatic patrols a mission should be running.
 *
 * <p>An explainable rule, not a heat map: the first version must be arguable on a whiteboard.
 * Two inputs decide it, and two hard limits trim it.
 *
 * <pre>
 *   base      = 1 + (difficulty - 1) / 3      D1-3: 1   D4-6: 2   D7-9: 3   D10: 4
 *   party     = (activePlayers + 1) / 2       1-2 players: 1   3-4: 2   5-6: 3
 *   desired   = max(base, party)
 *   desired   = min(desired, maxPatrolGroups)          hard mission-level cap
 *   desired   = min(desired, headroom / terminidsPerPatrol)   runtime safety cap
 * </pre>
 *
 * <p>The party term is the answer to "players spread out across the map" (section 23). It is
 * <b>not</b> per-player: it grows at roughly half speed and is then clamped by
 * {@code maxPatrolGroups}, so four players never get four independent patrol budgets each.
 *
 * <p>No players means no patrols. A mission with an empty player list has nothing to patrol
 * around and nothing to anchor to; the scheduler would otherwise keep spawning into a world
 * nobody is in.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public final class PatrolDensity {

    private PatrolDensity() {
    }

    /**
     * One evaluation's inputs.
     *
     * @param difficulty          1..10 from the mission combat context
     * @param activePlayers       players currently in the mission world
     * @param activeTerminids     live terminids already on the runtime budget
     * @param maxActiveTerminids  the runtime cap ({@code SpawnBudget})
     * @param terminidsPerPatrol  expected size of one patrol, used for headroom arithmetic
     * @param maxPatrolGroups     hard mission-level group cap
     */
    public record Demand(int difficulty, int activePlayers, int activeTerminids,
                         int maxActiveTerminids, int terminidsPerPatrol,
                         int maxPatrolGroups) {
    }

    /** The desired number of simultaneous automatic patrol groups, in {@code 0..maxPatrolGroups}. */
    public static int desired(Demand demand) {
        if (demand == null || demand.maxPatrolGroups() <= 0 || demand.activePlayers() <= 0) {
            return 0;
        }
        int difficulty = Math.max(MissionCombatContext.MIN_DIFFICULTY,
                Math.min(MissionCombatContext.MAX_DIFFICULTY, demand.difficulty()));
        int base = 1 + (difficulty - 1) / 3;
        int party = (demand.activePlayers() + 1) / 2;
        int wanted = Math.max(base, party);
        wanted = Math.min(wanted, demand.maxPatrolGroups());

        int perPatrol = Math.max(1, demand.terminidsPerPatrol());
        int headroom = Math.max(0, demand.maxActiveTerminids() - demand.activeTerminids());
        int affordable = headroom / perPatrol;
        return Math.max(0, Math.min(wanted, affordable));
    }

    /**
     * How many patrols still have to be created, given how many already exist.
     *
     * <p>Never negative: a mission that fell below the desired count because a patrol was
     * recycled simply wants a replacement, it does not want to delete anything.
     */
    public static int missing(Demand demand, int currentPatrols) {
        return Math.max(0, desired(demand) - Math.max(0, currentPatrols));
    }
}
