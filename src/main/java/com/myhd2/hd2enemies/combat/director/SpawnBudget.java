package com.myhd2.hd2enemies.combat.director;

/**
 * Per-mission spawn caps with reserve-then-spawn semantics (task sections 37-40).
 * <p>
 * The point of reserving first is that a wave which cannot fully fit is rejected
 * <i>before</i> anything is added to the world - so a breach can never half-spawn and
 * leave the counters describing a state that does not exist.
 * <p>
 * Every reservation must end in exactly one of {@link #commit} or {@link #release};
 * every committed entity must be released on death / despawn, and {@link #clear()} is
 * the mission-close backstop. Drift here is the thing that quietly breaks long runs.
 *
 * <p><b>This is the RUNTIME SAFETY budget, not the composition budget</b>
 *. It knows nothing about threat points: it answers "may this many
 * entities and groups exist at once", while {@code CompositionPlanner} answers "what can this
 * difficulty afford". An encounter has to pass both, and the two must never be merged into one
 * number - doing so is how a difficulty change would silently become a server-cap change.
 *
 * <p><b>Pure JDK on purpose</b>. It used to take a {@code CombatConfig} and to
 * own an unused debug logger, which put the one class that decides the server's entity ceiling
 * outside the offline self-test subset. It now takes three integers and is exercised by
 * {@code tools/sim_encounter.py} across a whole simulated mission.
 */
public final class SpawnBudget {

    private final int maxActiveTerminids;
    private final int maxActiveGroups;
    private final int maxReinforcementTerminids;

    private int activeTerminids;
    private int activeGroups;
    private int reinforcementTerminids;

    private int reservedTerminids;
    private int reservedGroups;

    /** @throws IllegalArgumentException when a cap is negative - never silently clamped */
    public SpawnBudget(int maxActiveTerminids, int maxActiveGroups,
                       int maxReinforcementTerminids) {
        if (maxActiveTerminids < 0 || maxActiveGroups < 0 || maxReinforcementTerminids < 0) {
            throw new IllegalArgumentException("spawn caps must not be negative");
        }
        this.maxActiveTerminids = maxActiveTerminids;
        this.maxActiveGroups = maxActiveGroups;
        this.maxReinforcementTerminids = maxReinforcementTerminids;
    }

    /**
     * Attempts to reserve capacity for a spawn (task section 39).
     *
     * @param terminids     how many entities will be created
     * @param groups        how many groups will be created (0 when joining an existing one)
     * @param reinforcement true for breach-spawned entities, which have their own cap
     * @return false if the spawn would exceed any cap - caller must not spawn
     */
    public boolean tryReserve(int terminids, int groups, boolean reinforcement) {
        if (explain(terminids, groups, reinforcement) != null) {
            return false;
        }
        reservedTerminids += terminids;
        reservedGroups += groups;
        return true;
    }

    /**
     * Why a reservation would be refused, or {@code null} when it fits.
     *
     * <p>Exists because {@code tryReserve} answering only "no" is not actionable. The first
     * live-test round of  hit
     * {@code mixed spawn refused by budget (terminids 33/40, reinforcement 13/24)} for a
     * 24-entity breach and the player-facing message was "budget, placement or empty plan" -
     * three different causes behind one sentence. {@link #tryReserve} now delegates here, so
     * there is exactly one implementation of the caps and the reason can never disagree with
     * the decision.
     *
     * <p>Pure JDK: exercised by the offline self-test, including the negative cases.
     *
     * @return a one-line reason naming the cap and the numbers, or null when it fits
     */
    public String explain(int terminids, int groups, boolean reinforcement) {
        if (terminids < 0 || groups < 0) {
            return "negative reservation (" + terminids + " terminids, " + groups + " groups)";
        }
        int terminidsAfter = activeTerminids + reservedTerminids + terminids;
        if (terminidsAfter > maxActiveTerminids) {
            return String.format(
                    "maxActiveTerminids: %d live + %d reserved + %d requested = %d > %d",
                    activeTerminids, reservedTerminids, terminids, terminidsAfter,
                    maxActiveTerminids);
        }
        int groupsAfter = activeGroups + reservedGroups + groups;
        if (groupsAfter > maxActiveGroups) {
            return String.format("maxActiveGroups: %d live + %d reserved + %d requested = %d > %d",
                    activeGroups, reservedGroups, groups, groupsAfter, maxActiveGroups);
        }
        if (reinforcement && reinforcementTerminids + terminids > maxReinforcementTerminids) {
            return String.format(
                    "maxReinforcementTerminids: %d live + %d requested = %d > %d",
                    reinforcementTerminids, terminids,
                    reinforcementTerminids + terminids, maxReinforcementTerminids);
        }
        return null;
    }

    /** Turns a reservation into live entities. Call after the entities actually exist. */
    public void commit(int terminids, int groups, boolean reinforcement) {
        reservedTerminids = Math.max(0, reservedTerminids - terminids);
        reservedGroups = Math.max(0, reservedGroups - groups);
        activeTerminids += terminids;
        activeGroups += groups;
        if (reinforcement) {
            reinforcementTerminids += terminids;
        }
    }

    /** Abandons a reservation without spawning. Call when spawn fails partway. */
    public void release(int terminids, int groups) {
        reservedTerminids = Math.max(0, reservedTerminids - terminids);
        reservedGroups = Math.max(0, reservedGroups - groups);
    }

    /** One entity left the world (death or despawn). */
    public void releaseTerminid(boolean reinforcement) {
        activeTerminids = Math.max(0, activeTerminids - 1);
        if (reinforcement) {
            reinforcementTerminids = Math.max(0, reinforcementTerminids - 1);
        }
    }

    /** One group ended (all members dead, or cleaned up). */
    public void releaseGroup() {
        activeGroups = Math.max(0, activeGroups - 1);
    }

    /** Mission close: drop everything (task section 40). */
    public void clear() {
        activeTerminids = 0;
        activeGroups = 0;
        reinforcementTerminids = 0;
        reservedTerminids = 0;
        reservedGroups = 0;
    }

    public int activeTerminids() {
        return activeTerminids;
    }

    public int activeGroups() {
        return activeGroups;
    }

    public int reinforcementTerminids() {
        return reinforcementTerminids;
    }

    public int reservedTerminids() {
        return reservedTerminids;
    }

    public int reservedGroups() {
        return reservedGroups;
    }

    public int maxActiveTerminids() {
        return maxActiveTerminids;
    }

    public int maxActiveGroups() {
        return maxActiveGroups;
    }

    public int maxReinforcementTerminids() {
        return maxReinforcementTerminids;
    }

    /** Debug dump for /hd2enemy director status. */
    public String describe() {
        return String.format("terminids %d/%d (reserved %d), groups %d/%d, reinforcement %d/%d",
                activeTerminids, maxActiveTerminids, reservedTerminids,
                activeGroups, maxActiveGroups,
                reinforcementTerminids, maxReinforcementTerminids);
    }

    /**
     * The same numbers as {@link #describe()}, spelled with the names 
     * requires (<b>activeEntities</b> / <b>activeGroups</b>).
     *
     * <p>The first live-test round asked "where are activeEntities and activeGroups?" - they were
     * in the encounter log line but not in {@code /hd2enemy director status}, which said
     * "{@code terminids 33/40 ... groups 3/8}" instead. Same numbers, two vocabularies, and the
     * reader has to translate. This is the vocabulary the work order names, so it is the one the
     * status commands print.
     */
    public String describeActive() {
        return String.format(
                "activeEntities=%d/%d reservedEntities=%d activeGroups=%d/%d reservedGroups=%d "
                        + "reinforcementEntities=%d/%d",
                activeTerminids, maxActiveTerminids, reservedTerminids,
                activeGroups, maxActiveGroups, reservedGroups,
                reinforcementTerminids, maxReinforcementTerminids);
    }

    /** True when every counter is back to zero - the cleanup acceptance check. */
    public boolean isFullyReleased() {
        return activeTerminids == 0 && activeGroups == 0 && reinforcementTerminids == 0
                && reservedTerminids == 0 && reservedGroups == 0;
    }
}
