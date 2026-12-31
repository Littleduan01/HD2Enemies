package com.myhd2.hd2enemies.combat.encounter;

import java.util.ArrayList;
import java.util.List;

/**
 * Where a patrol is allowed to appear, as a ladder of distance bands
 *.
 *
 * <p><b>Why a ladder.</b> The configured annulus (24..56 blocks) assumes open terrain. The
 * project's own test arena is a 9x9 stone platform in a void world, so every candidate in that
 * annulus was over the void, every candidate was rejected, and automatic patrols could never
 * spawn there at all - the director logged "no patrol anchor found" every three seconds forever.
 *
 * <p>The requirement that actually matters from the work order is <i>"do not spawn in the
 * player's face"</i>. The 24-block minimum is a POC number, not the requirement. So the search
 * now tries the configured band first and only then relaxes towards the player, down to a hard
 * floor. In real terrain the first band almost always succeeds and behaviour is unchanged.
 *
 * <pre>
 *   ring 0   [ min,          max ]      the configured annulus
 *   ring 1   [ min/2,        min ]      half the distance
 *   ring 2   [ min/3,        min/2 ]    a third - the floor
 * </pre>
 *
 * <p>Each band is clamped so it can never start closer than {@link #ABSOLUTE_MIN_DISTANCE}, and
 * every band is guaranteed non-empty ({@code max > min}). Three rings, bounded, no scan.
 *
 * <p>Pure JDK: part of the offline self-test subset, because "which band gets used" is exactly
 * the sort of rule that is invisible until it breaks in a specific arena.
 */
public final class PatrolSpawnGeometry {

    /** Hard floor: no band may place a patrol closer to the player than this. */
    public static final double ABSOLUTE_MIN_DISTANCE = 6.0D;

    /** Number of bands tried before giving up. Bounded on purpose. */
    public static final int RING_COUNT = 3;

    private PatrolSpawnGeometry() {
    }

    /**
     * One distance band.
     *
     * @param ring 0 for the configured annulus, 1 and 2 for the fallbacks
     */
    public record Band(int ring, double min, double max) {

        public boolean isConfigured() {
            return ring == 0;
        }

        /** True when the point is inside this band, inclusive of both edges. */
        public boolean contains(double distance) {
            return distance >= min && distance <= max;
        }

        public String describe() {
            return String.format("%.0f..%.0f", min, max);
        }
    }

    /**
     * The ladder, outermost first.
     *
     * @param configuredMin configured {@code patrolSpawnMinDistance}
     * @param configuredMax configured {@code patrolSpawnMaxDistance}
     * @throws IllegalArgumentException when the configured band is not a valid annulus
     */
    public static List<Band> rings(double configuredMin, double configuredMax) {
        if (!Double.isFinite(configuredMin) || !Double.isFinite(configuredMax)
                || configuredMin <= 0.0D || configuredMax <= configuredMin) {
            throw new IllegalArgumentException("invalid patrol spawn annulus "
                    + configuredMin + ".." + configuredMax);
        }
        List<Band> bands = new ArrayList<>(RING_COUNT);
        bands.add(new Band(0, configuredMin, configuredMax));
        for (int ring = 1; ring < RING_COUNT; ring++) {
            double inner = Math.max(ABSOLUTE_MIN_DISTANCE, configuredMin / (ring + 1));
            double outer = configuredMin / (double) ring;
            if (outer <= inner) {
                // The floor has caught up with the band: this ring would be empty, so there is
                // nothing further to relax towards. Stop rather than emit a degenerate band.
                break;
            }
            bands.add(new Band(ring, inner, outer));
        }
        return List.copyOf(bands);
    }

    /** Convenience for logging: the configured band's description. */
    public static String describeConfigured(double configuredMin, double configuredMax) {
        return new Band(0, configuredMin, configuredMax).describe();
    }
}
