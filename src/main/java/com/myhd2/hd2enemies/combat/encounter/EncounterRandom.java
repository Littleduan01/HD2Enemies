package com.myhd2.hd2enemies.combat.encounter;

/**
 * SplitMix64 with fixed, explicit arithmetic.
 *
 * <p>Deliberately <b>not</b> {@code java.util.Random} / {@code SplittableRandom}: a seed must
 * reproduce the same encounter on every JDK, and the JDK does not promise that its generators
 * keep the same stream across versions. The constants below are the published SplitMix64 ones,
 * identical to the private generator inside {@code CompositionPlanner} so a plan and its wave
 * partition draw from the same well-understood stream.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public final class EncounterRandom {

    private long state;

    public EncounterRandom(long seed) {
        this.state = seed;
    }

    public long nextLong() {
        long z = (state += 0x9E3779B97F4A7C15L);
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    /** Uniform in {@code [0, 1)} from the top 53 bits. */
    public double nextDouble() {
        return (nextLong() >>> 11) * 0x1.0p-53;
    }

    /**
     * Uniform in {@code [0, bound)}. {@code bound <= 0} returns 0 rather than throwing: every
     * caller here derives {@code bound} from an entity count, and a zero-entity wave is a
     * legitimate (if boring) state that must not take the server down.
     */
    public int nextInt(int bound) {
        if (bound <= 0) {
            return 0;
        }
        return (int) Math.floorMod(nextLong(), (long) bound);
    }
}
