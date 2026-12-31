package com.myhd2.hd2enemies.combat.encounter;

import com.myhd2.hd2enemies.combat.composition.CompositionPlan;

import java.util.List;

/**
 * One encounter's frozen composition plan plus its deterministic wave split
 *.
 *
 * <p><b>Frozen is the point.</b> A breach lives for several seconds across several waves. If it
 * re-planned per wave, a {@code /reload} landing mid-breach would change the species of the
 * next wave - the work order forbids exactly that (section 22), and it would also make the
 * entity count reserved at breach creation a lie. So the plan is produced once, partitioned
 * once, and the resulting object is immutable for the life of the encounter.
 *
 * <p>The plan carries everything a log line needs to be auditable after the fact:
 * {@code encounterSeed}, {@code requestedBudget}, {@code effectiveBudget}, {@code plannedCost},
 * per-species counts, and the heavy / super-heavy counts. It is deliberately not a
 * {@code CompositionPlan} subclass or wrapper-with-extras: the composition plan already has all
 * of that, and this adds only the partition.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public final class EncounterWavePlan {

    private final EncounterType type;
    private final long seed;
    private final CompositionPlan composition;
    private final List<List<CompositionPlan.Entry>> waves;

    private EncounterWavePlan(EncounterType type, long seed, CompositionPlan composition,
                              List<List<CompositionPlan.Entry>> waves) {
        this.type = type;
        this.seed = seed;
        this.composition = composition;
        this.waves = waves;
    }

    /**
     * Partitions a plan.
     *
     * @param entitiesPerWave target wave size; the wave count is derived from it
     * @param maxWaves        hard cap on waves
     * @param seed            partition seed; pass the encounter seed so the whole encounter is
     *                        reproducible from one number
     */
    public static EncounterWavePlan of(EncounterType type, CompositionPlan composition,
                                       int entitiesPerWave, int maxWaves, long seed) {
        if (type == null || composition == null) {
            throw new IllegalArgumentException("encounter type and composition plan are required");
        }
        int waveCount = WavePartition.waveCountFor(composition.entityCount(),
                maxWaves, entitiesPerWave);
        return new EncounterWavePlan(type, seed, composition,
                WavePartition.partition(composition, waveCount, seed));
    }

    public EncounterType type() {
        return type;
    }

    public long seed() {
        return seed;
    }

    /** The frozen composition plan. Never re-planned, whatever a reload does. */
    public CompositionPlan composition() {
        return composition;
    }

    public int plannedEntities() {
        return composition.entityCount();
    }

    public int plannedCost() {
        return composition.spentBudget();
    }

    public int waveCount() {
        return waves.size();
    }

    /** @throws IndexOutOfBoundsException when {@code index} is not a real wave */
    public List<CompositionPlan.Entry> wave(int index) {
        return waves.get(index);
    }

    public List<List<CompositionPlan.Entry>> waves() {
        return waves;
    }

    /** Super-heavy count across the whole plan. Used by the Bile Titan acceptance checks. */
    public int superHeavyCount() {
        int n = 0;
        for (CompositionPlan.Entry entry : composition.entries()) {
            if (entry.role() == com.myhd2.hd2enemies.combat.composition.SpawnRole.SUPER_HEAVY) {
                n += entry.count();
            }
        }
        return n;
    }

    /** Per-species counts as {@code species=count, ...} in stable order. */
    public String describeSpecies() {
        if (composition.entries().isEmpty()) {
            return "(empty)";
        }
        StringBuilder out = new StringBuilder();
        for (CompositionPlan.Entry entry : composition.entries()) {
            if (out.length() > 0) {
                out.append(", ");
            }
            out.append(entry.speciesId()).append('=').append(entry.count());
        }
        return out.toString();
    }

    /**
     * The audit line. Every term the work order names for a breach plan, in one place, so no
     * reader has to reconstruct the budget from the species list.
     */
    public String describe() {
        return String.format(
                "type=%s encounterSeed=%d requestedBudget=%d effectiveBudget=%d plannedCost=%d "
                        + "plannedEntities=%d waves=%d heavy=%d superHeavy=%d species=[%s]",
                type.encounterId(), composition.seed(), composition.requestedBudget(),
                composition.effectiveBudget(), composition.spentBudget(),
                composition.entityCount(), waves.size(), composition.heavyCount(),
                superHeavyCount(), describeSpecies());
    }
}
