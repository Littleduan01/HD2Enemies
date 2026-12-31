package com.myhd2.hd2enemies.combat.encounter;

import java.util.UUID;

/**
 * The minimal per-mission combat context the director needs
 *.
 *
 * <p>Before  the only mission-scoped fact the director had was {@code missionId}. An
 * encounter director that cannot see difficulty cannot ask the composition planner for a
 * difficulty-appropriate roster, so this record adds exactly three things and nothing more:
 * identity, difficulty and a reproducible seed.
 *
 * <p><b>HD2Enemies still does not depend on HD2Game or HD2Proxy.</b> The context is produced by
 * a {@code ContextProvider} the mission layer may replace; the default provider derives
 * everything from the world name, which is the only mission fact a mod can read without
 * talking to another process.
 *
 * <p><b>POC marking is structural, not a comment.</b> {@link #pocFallback()} is {@code true}
 * whenever a value was derived rather than received. A mission context that came from a real
 * difficulty is {@code false}; every value the default provider produces is {@code true}, and
 * every log line that prints a context prints this flag with it. That is what stops a POC
 * difficulty of 5 from being read later as "the mission was difficulty 5".
 *
 * <p>Pure JDK: part of the offline self-test subset.
 *
 * @param missionId   mission identity; never null
 * @param difficulty  1..10, the value the composition planner consumes
 * @param missionSeed stable seed for this mission; identical across restarts of the same world
 * @param pocFallback true when any field above was derived by a fallback rule instead of being
 *                    supplied by the mission layer
 */
public record MissionCombatContext(UUID missionId, int difficulty, long missionSeed,
                                   boolean pocFallback) {

    public static final int MIN_DIFFICULTY = 1;
    public static final int MAX_DIFFICULTY = 10;

    /** Match the packaged D10 default when the mission and combat config omit difficulty. */
    public static final int POC_FALLBACK_DIFFICULTY = 10;

    public MissionCombatContext {
        if (missionId == null) {
            throw new IllegalArgumentException("mission id is required");
        }
        if (difficulty < MIN_DIFFICULTY || difficulty > MAX_DIFFICULTY) {
            throw new IllegalArgumentException("difficulty must be in "
                    + MIN_DIFFICULTY + ".." + MAX_DIFFICULTY + " but was " + difficulty);
        }
    }

    /**
     * Clamped factory. Used by the default provider, where the difficulty is whatever the
     * configuration says (POC) rather than something a caller promised was valid.
     */
    public static MissionCombatContext poc(UUID missionId, int difficulty) {
        int clamped = Math.max(MIN_DIFFICULTY, Math.min(MAX_DIFFICULTY, difficulty));
        return new MissionCombatContext(missionId, clamped,
                EncounterSeed.fromMissionId(missionId), true);
    }

    /** Same context with the POC mark cleared - for a provider that has real mission data. */
    public MissionCombatContext withoutPocFallback() {
        return pocFallback ? new MissionCombatContext(missionId, difficulty, missionSeed, false)
                : this;
    }

    public String describe() {
        return String.format("mission=%s difficulty=%d seed=%d%s",
                missionId.toString().substring(0, 8), difficulty, missionSeed,
                pocFallback ? " (POC fallback)" : "");
    }
}
