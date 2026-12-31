package com.myhd2.hd2enemies.combat.encounter;

/**
 * When an automatic patrol may be recycled.
 *
 * <p>Without recycling, automatic patrols only ever accumulate: every scheduler pass would see
 * "fewer than desired" after a fight wiped one, and nothing would ever give a group slot back,
 * so the runtime cap would fill up and stay full.
 *
 * <p>The policy is deliberately narrow. A group is recycled only when <b>all</b> of these hold:
 * <ul>
 *   <li>it is not engaged,</li>
 *   <li>no reinforcement call is in progress,</li>
 *   <li>it is not tied to an active breach,</li>
 *   <li>every mission player is further away than {@code patrolDespawnDistance},</li>
 *   <li>and it has been that way for the whole grace period.</li>
 * </ul>
 *
 * <p>The grace period is what makes the rule safe around a player who is simply running: a
 * patrol can be out of range for a second or two while the player sprints past it, and
 * deleting it then would look like the bugs evaporate when you look away.
 *
 * <p><b>Engagement is read as {@code GroupState.isEngaged()} - i.e. SUSPICIOUS, COMBAT and
 * SEARCHING - which is stricter than the work order's "not COMBAT".</b> Both extra states are
 * transient and self-terminating ({@code suspiciousDuration} and {@code searchDuration} return
 * them to PATROL), so nothing can get stuck unrecyclable, while a group that is mid-confirm or
 * mid-search is never deleted out from under the player who just alerted it.
 *
 * <p>Recycling must not award anything: it removes members without a death event, releases the
 * runtime budget, and never teleports anything back to the player.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public final class PatrolRecyclePolicy {

    private PatrolRecyclePolicy() {
    }

    public static final String REASON_ENGAGED = "engaged";
    public static final String REASON_CALLING = "calling-reinforcement";
    public static final String REASON_BREACH = "active-breach";
    public static final String REASON_IN_RANGE = "player-in-range";
    public static final String REASON_GRACE = "within-grace";
    public static final String REASON_OUT_OF_RANGE = "out-of-range";
    public static final String REASON_MANUAL = "manually-spawned";

    /**
     * @param engaged                  the group is in SUSPICIOUS / COMBAT / SEARCHING
     * @param callingReinforcement     a call window is open on this group
     * @param activeBreachReinforcement this group is the source of, or the product of, a live breach
     * @param manuallySpawned          the group came from an explicit debug command, so it is kept
     *                                 until the operator removes it. Added 2026-10-03 together
     *                                 with the persistence change: once the director's own
     *                                 creatures stopped despawning, "who cleans up a stranded
     *                                 group" had to be answered for every group, and a debug
     *                                 spawn is the one case where the answer is "the human"
     * @param nearestPlayerDistance    distance to the closest mission player; negative when there
     *                                 are no players at all (which counts as out of range)
     * @param ticksOutOfRange          how long the group has been continuously out of range;
     *                                 0 on the pass where it first went out of range
     * @param despawnDistance          configured recycle radius
     * @param graceTicks               configured grace period
     */
    public record Input(boolean engaged, boolean callingReinforcement,
                        boolean activeBreachReinforcement, boolean manuallySpawned,
                        double nearestPlayerDistance,
                        long ticksOutOfRange, double despawnDistance, int graceTicks) {
    }

    /** @param recycle true when the caller should remove the group this pass */
    public record Decision(boolean recycle, String reason) {
    }

    public static Decision evaluate(Input input) {
        if (input == null) {
            return new Decision(false, REASON_IN_RANGE);
        }
        if (input.manuallySpawned()) {
            return new Decision(false, REASON_MANUAL);
        }
        if (input.engaged()) {
            return new Decision(false, REASON_ENGAGED);
        }
        if (input.callingReinforcement()) {
            return new Decision(false, REASON_CALLING);
        }
        if (input.activeBreachReinforcement()) {
            return new Decision(false, REASON_BREACH);
        }
        boolean outOfRange = input.nearestPlayerDistance() < 0.0D
                || input.nearestPlayerDistance() > input.despawnDistance();
        if (!outOfRange) {
            return new Decision(false, REASON_IN_RANGE);
        }
        if (input.ticksOutOfRange() < Math.max(0, input.graceTicks())) {
            return new Decision(false, REASON_GRACE);
        }
        return new Decision(true, REASON_OUT_OF_RANGE);
    }
}
