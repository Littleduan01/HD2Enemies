package com.myhd2.hd2enemies.combat.group;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Group-level state machine (task sections 8-9).
 * <p>
 * Deliberately small. The reinforcement call is a FLAG on the group
 * ({@link CallState}), not a sixth state - otherwise COMBAT would need to be
 * duplicated as COMBAT and CALLING_REINFORCEMENT and every switch would grow.
 * <p>
 * Transitions are validated: the group is never allowed to go from DEFEATED back
 * into an active state, so a stale reference cannot resurrect a dead group.
 */
public enum GroupState {

    /** Walking a patrol route. The default resting state. */
    PATROL,

    /** Something was glimpsed at the edge of perception; confirming. */
    SUSPICIOUS,

    /** Actively fighting a shared target. */
    COMBAT,

    /** Lost the target but is still looking around the last known position. */
    SEARCHING,

    /** No members left. Terminal. */
    DEFEATED;

    private static final Map<GroupState, Set<GroupState>> ALLOWED = Map.of(
            PATROL, EnumSet.of(SUSPICIOUS, COMBAT, DEFEATED),
            SUSPICIOUS, EnumSet.of(PATROL, COMBAT, DEFEATED),
            COMBAT, EnumSet.of(SEARCHING, PATROL, DEFEATED),
            SEARCHING, EnumSet.of(COMBAT, PATROL, DEFEATED),
            DEFEATED, EnumSet.noneOf(GroupState.class));

    public boolean canTransitionTo(GroupState next) {
        return ALLOWED.getOrDefault(this, Set.of()).contains(next);
    }

    /** True while the group is hunting rather than idling. */
    public boolean isEngaged() {
        return this == SUSPICIOUS || this == COMBAT || this == SEARCHING;
    }

    /** True once the group can no longer act or be acted upon. */
    public boolean isTerminal() {
        return this == DEFEATED;
    }
}
