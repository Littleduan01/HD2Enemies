package com.myhd2.hd2enemies.combat.encounter;

/**
 * The patrol respawn gate.
 *
 * <p><b>Why it exists.</b> Live feedback: "the patrols spawn too many - I had just teleported and
 * one appeared next to me; after I wiped a group another one spawned immediately". The second
 * half was literally true: the scheduler maintains {@code desiredPatrols}, checks every 60 ticks
 * (3 s), and a wiped group is simply "one missing", so it was replaced within three seconds,
 * forever. That is a treadmill, not an encounter.
 *
 * <p>So a group that is <b>lost</b> - destroyed, not recycled - starts a cooldown during which no
 * automatic patrol is spawned at all. Recycling deliberately does <b>not</b> start one: walking
 * away and coming back must not starve the mission of patrols.
 *
 * <p>Pure JDK on purpose. It is three lines of arithmetic, which is exactly why it is worth
 * pinning down: sentinel handling, saturated subtraction and "cooldown 0 means no cooldown" are
 * all easy to get subtly wrong, and a wrong answer here is invisible - the only symptom is
 * "patrols feel off".
 */
public final class PatrolRespawnGate {

    /** "Not blocked" - and chosen so that {@code now - NEVER} cannot overflow into a block. */
    public static final long NEVER = Long.MIN_VALUE;

    private PatrolRespawnGate() {
    }

    /**
     * The tick a loss blocks patrol spawning until.
     *
     * @param now            current game time
     * @param cooldownTicks  configured cooldown; {@code <= 0} disables the gate entirely
     * @return the tick spawning may resume, or {@link #NEVER} when the gate is disabled
     */
    public static long afterLoss(long now, int cooldownTicks) {
        if (cooldownTicks <= 0) {
            return NEVER;
        }
        long until = now + cooldownTicks;
        // Saturate rather than wrap: a wrapped Long would read as "not blocked" on a mission that
        // has been running long enough, silently re-enabling the treadmill.
        return until < now ? Long.MAX_VALUE : until;
    }

    /** True when a spawn is allowed at {@code now}. */
    public static boolean allows(long now, long blockedUntil) {
        return remaining(now, blockedUntil) == 0L;
    }

    /** Ticks left before spawning resumes; 0 when it is already allowed. */
    public static long remaining(long now, long blockedUntil) {
        if (blockedUntil == NEVER || blockedUntil <= now) {
            return 0L;
        }
        return blockedUntil - now;
    }
}
