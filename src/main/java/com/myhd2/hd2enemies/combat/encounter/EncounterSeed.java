package com.myhd2.hd2enemies.combat.encounter;

import java.util.UUID;

/**
 * Reproducible encounter seeds.
 *
 * <pre>
 * encounterSeed = mix64(missionSeed, encounterSerial, encounterType, anchor)
 * </pre>
 *
 * <p>Requirements this class exists to satisfy, one method each:
 * <ul>
 *   <li><b>Same input, same seed.</b> All arithmetic is explicit 64-bit integer math; nothing
 *       here reads a clock, a random source, or a hash map iteration order.</li>
 *   <li><b>No JDK RNG implementation details.</b> {@code java.util.Random} is not used, so the
 *       same encounter is reproduced on any JDK 21+.</li>
 *   <li><b>No wall clock.</b> {@code System.currentTimeMillis()} never appears in a gameplay
 *       seed: it would make a reported bug impossible to replay and a "same seed" test
 *       impossible to write.</li>
 *   <li><b>Bounded state.</b> The only per-mission state is a counter
 *       ({@code encounterSerial}); no history of past encounters is kept, so a long mission
 *       cannot grow the heap.</li>
 * </ul>
 *
 * <p>The anchor is floored to whole blocks before hashing. Two encounters anchored on the same
 * block therefore share a seed even if a caller passed 12.0001 and 12.4, which is what makes a
 * seed printed in a log line actually reproducible from a coordinate.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public final class EncounterSeed {

    /** Golden-ratio increment of SplitMix64. */
    private static final long GAMMA = 0x9E3779B97F4A7C15L;

    /** Used when a level has no mission id at all (a non-mission world with a director). */
    public static final long NO_MISSION_SEED = 0x484432454E454D59L;

    private EncounterSeed() {
    }

    /** The SplitMix64 finalizer: one input bit changes every output bit. */
    public static long mix64(long value) {
        long z = value + GAMMA;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    /**
     * Mission seed derived from the mission id.
     *
     * <p>Both UUID halves are mixed rather than XORed only: {@code nameUUIDFromBytes} produces a
     * version-3 UUID whose high half carries very few varying bits, so a plain XOR would leave
     * missions with visibly similar seeds.
     */
    public static long fromMissionId(UUID missionId) {
        if (missionId == null) {
            return NO_MISSION_SEED;
        }
        return mix64(missionId.getMostSignificantBits()
                ^ mix64(missionId.getLeastSignificantBits() ^ GAMMA));
    }

    /** Whole-block anchor hash. Non-finite coordinates collapse to a fixed value, never NaN. */
    public static long anchorHash(double x, double z) {
        long bx = Double.isFinite(x) ? (long) Math.floor(x) : 0L;
        long bz = Double.isFinite(z) ? (long) Math.floor(z) : 0L;
        return mix64(bx * GAMMA ^ mix64(bz * 0xC2B2AE3D27D4EB4FL));
    }

    /**
     * The encounter seed itself.
     *
     * @param missionSeed     {@link #fromMissionId(UUID)} or a provider-supplied value
     * @param encounterSerial monotonically increasing per director; 0 for the first encounter
     * @param type            which profile is being planned
     * @param anchorX         anchor X in blocks; only the whole block matters
     * @param anchorZ         anchor Z in blocks
     */
    public static long of(long missionSeed, long encounterSerial, EncounterType type,
                          double anchorX, double anchorZ) {
        long saltedType = type == null ? 0L : type.seedSalt();
        long h = mix64(missionSeed ^ saltedType);
        h = mix64(h ^ (encounterSerial * GAMMA));
        h = mix64(h ^ anchorHash(anchorX, anchorZ));
        return h;
    }
}
