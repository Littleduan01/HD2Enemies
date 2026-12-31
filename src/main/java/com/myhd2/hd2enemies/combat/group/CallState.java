package com.myhd2.hd2enemies.combat.group;

/**
 * Reinforcement call sub-state of a group (task sections 25-31, 56-57, 131).
 * <p>
 * Kept as a flag beside {@link GroupState} rather than folded into it, so the
 * main state machine stays five states wide.
 * <p>
 * The only way to reach {@link #SUCCESS} is for a caller to survive the full
 * window - the breach is requested on completion, never on start.
 */
public enum CallState {

    /** Nothing attempted yet, or the encounter was reset. */
    IDLE,

    /** A caller is mid-animation. Can still be interrupted. */
    CALLING,

    /** A caller finished the window; the breach has been requested. Terminal per encounter. */
    SUCCESS,

    /** The caller died / staggered / lost a key part during the window. */
    INTERRUPTED;

    /** True while a call could still be started this encounter. */
    public boolean canAttempt() {
        return this == IDLE || this == INTERRUPTED;
    }
}
