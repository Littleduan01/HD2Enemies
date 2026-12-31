package com.myhd2.hd2enemies.combat.encounter;

import com.myhd2.hd2enemies.combat.composition.CompositionPlan;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Splits one frozen composition plan into deterministic waves
 *.
 *
 * <p><b>One plan, then partition - never one plan per wave.</b> Planning each wave separately
 * would re-roll the budget, the difficulty multipliers and the seed every wave, so the total a
 * breach introduces would drift away from what was reserved for it. That is not a cosmetic
 * problem: the runtime reservation is taken from the plan's entity count, and a wave that
 * plans differently from what was reserved either leaks reservation or exceeds a cap.
 *
 * <p>The partition is a deterministic deal:
 * <ol>
 *   <li>expand the plan into one unit per entity,</li>
 *   <li>shuffle with {@link EncounterRandom} seeded from the encounter seed,</li>
 *   <li>deal each unit to the currently cheapest wave (ties to the lowest index),</li>
 *   <li>drop empty waves and aggregate the rest by species in stable species-id order.</li>
 * </ol>
 *
 * <p>Guarantees, each of which the offline self-test asserts across a large sweep:
 * <ul>
 *   <li>every entity appears in exactly one wave; no entity is invented or lost,</li>
 *   <li>summed waves == the plan, entity for entity and cost for cost,</li>
 *   <li>wave count never exceeds the hard cap,</li>
 *   <li>same plan + same seed == same partition, on any JDK.</li>
 * </ul>
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public final class WavePartition {

    /** Absolute ceiling on waves, independent of configuration. Matches the config's own hard cap. */
    public static final int MAX_WAVES = EncounterConfig.HARD_MAX_WAVES;
    public static final int BREACH_EXTENSION_TICKS = 60 * 20;

    private WavePartition() {
    }

    /**
     * Absolute offset from the end of the warning, in server ticks. Keep the original first
     * spawn and give the extra minute to the waves after it. Each pair of new waves occupies
     * one old wave slot (D1-2: 4 from 2, D3-4: 5-6 from 3, D5+: 7-8 from 4). Integer division
     * of the total span, instead of a rounded interval, keeps the final tick exact.
     */
    public static long breachDueTick(int index, int waves, int waveDelay) {
        if (index < 0 || index >= waves) {
            throw new IllegalArgumentException("invalid breach wave index");
        }
        long delay = Math.max(1, waveDelay);
        if (waves == 1) {
            return delay;
        }
        int oldWaves = (waves + 1) / 2;
        long span = (oldWaves - 1) * delay + BREACH_EXTENSION_TICKS;
        return delay + span * index / (waves - 1);
    }

    /**
     * How many waves a plan of {@code entities} should become.
     *
     * <p>At least one, at most {@code maxWaves}, and never more than the entity count - a wave
     * with nothing in it would be a delay with no payoff.
     */
    public static int waveCountFor(int entities, int maxWaves, int entitiesPerWave) {
        if (entities <= 0) {
            return 0;
        }
        int cap = Math.max(1, Math.min(MAX_WAVES, maxWaves));
        int per = Math.max(1, entitiesPerWave);
        int wanted = (entities + per - 1) / per;
        return Math.max(1, Math.min(cap, Math.min(wanted, entities)));
    }

    /**
     * Partitions a plan into at most {@code waveCount} waves.
     *
     * @return one entry list per wave, in spawn order; empty when the plan has no entries
     */
    public static List<List<CompositionPlan.Entry>> partition(CompositionPlan plan,
                                                              int waveCount, long seed) {
        if (plan == null) {
            throw new IllegalArgumentException("plan is required");
        }
        Map<String, CompositionPlan.Entry> bySpecies = new LinkedHashMap<>();
        List<Unit> units = new ArrayList<>();
        for (CompositionPlan.Entry entry : plan.entries()) {
            if (entry.count() <= 0) {
                continue;
            }
            bySpecies.putIfAbsent(entry.speciesId(), entry);
            for (int i = 0; i < entry.count(); i++) {
                units.add(new Unit(entry.speciesId(), entry.spawnCost()));
            }
        }
        if (units.isEmpty()) {
            return List.of();
        }
        int waves = Math.max(1, Math.min(MAX_WAVES, waveCount));
        shuffle(units, seed);

        List<List<Unit>> buckets = new ArrayList<>(waves);
        int[] bucketCost = new int[waves];
        for (int i = 0; i < waves; i++) {
            buckets.add(new ArrayList<>());
        }
        for (Unit unit : units) {
            int cheapest = 0;
            for (int i = 1; i < waves; i++) {
                if (bucketCost[i] < bucketCost[cheapest]) {
                    cheapest = i;
                }
            }
            buckets.get(cheapest).add(unit);
            bucketCost[cheapest] += unit.spawnCost();
        }

        List<List<CompositionPlan.Entry>> out = new ArrayList<>(waves);
        for (List<Unit> bucket : buckets) {
            if (bucket.isEmpty()) {
                continue;
            }
            out.add(aggregate(bucket, bySpecies));
        }
        return List.copyOf(out);
    }

    /** One wave's entries, aggregated by species in stable id order. */
    private static List<CompositionPlan.Entry> aggregate(
            List<Unit> bucket, Map<String, CompositionPlan.Entry> bySpecies) {
        Map<String, Integer> counts = new java.util.TreeMap<>();
        for (Unit unit : bucket) {
            counts.merge(unit.speciesId(), 1, Integer::sum);
        }
        List<CompositionPlan.Entry> entries = new ArrayList<>(counts.size());
        for (Map.Entry<String, Integer> row : counts.entrySet()) {
            CompositionPlan.Entry template = bySpecies.get(row.getKey());
            entries.add(new CompositionPlan.Entry(row.getKey(), row.getValue(),
                    template.spawnCost(), template.role()));
        }
        entries.sort(Comparator.comparing(CompositionPlan.Entry::speciesId));
        return List.copyOf(entries);
    }

    /** Fisher-Yates over an explicit SplitMix64 stream: deterministic on every JDK. */
    private static void shuffle(List<Unit> units, long seed) {
        EncounterRandom random = new EncounterRandom(seed);
        for (int i = units.size() - 1; i > 0; i--) {
            int j = random.nextInt(i + 1);
            if (i != j) {
                Unit swap = units.get(i);
                units.set(i, units.get(j));
                units.set(j, swap);
            }
        }
    }

    /** Total entities across a partition. */
    public static int countEntities(List<List<CompositionPlan.Entry>> waves) {
        int total = 0;
        for (List<CompositionPlan.Entry> wave : waves) {
            for (CompositionPlan.Entry entry : wave) {
                total += entry.count();
            }
        }
        return total;
    }

    /** Total spawn cost across a partition. */
    public static int countCost(List<List<CompositionPlan.Entry>> waves) {
        int total = 0;
        for (List<CompositionPlan.Entry> wave : waves) {
            for (CompositionPlan.Entry entry : wave) {
                total += entry.count() * entry.spawnCost();
            }
        }
        return total;
    }

    private record Unit(String speciesId, int spawnCost) {
    }
}
