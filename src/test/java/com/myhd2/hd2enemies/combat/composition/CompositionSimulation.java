package com.myhd2.hd2enemies.combat.composition;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** JDK-only simulation runner fed by tools/sim_composition.py from the authoritative JSON. */
public final class CompositionSimulation {
    private CompositionSimulation() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 4) {
            throw new IllegalArgumentException(
                    "usage: CompositionSimulation <input.tsv> <plans> <baseBudget> <startSeed>");
        }
        Path input = Path.of(args[0]);
        int plans = Integer.parseInt(args[1]);
        int baseBudget = Integer.parseInt(args[2]);
        long startSeed = Long.parseLong(args[3]);
        if (plans < 10_000 || baseBudget < 0
                || baseBudget > CompositionSnapshotValidator.MAX_BUDGET) {
            throw new IllegalArgumentException("plans must be >=10000 and budget must be bounded");
        }
        CompositionSnapshot snapshot = read(input);
        // A truncation guard, not a species inventory. It used to assert exactly four, which
        // meant adding the fifth species (Bile Titan, ) failed the simulation with
        // "expected four current species; found 5" - a message that reads like a data error and
        // is actually the harness refusing to grow. The set of species is data; the guard only
        // needs to catch a TSV that came out empty or half-written.
        if (snapshot.speciesById().size() < 4) {
            throw new IllegalArgumentException("composition TSV looks truncated: found "
                    + snapshot.speciesById().size() + " species, expected at least 4");
        }

        long runStarted = System.nanoTime();
        for (DifficultyProfile difficulty : snapshot.difficulties()) {
            for (EncounterProfile encounter : snapshot.encounters()) {
                simulate(snapshot, difficulty, encounter, plans, baseBudget, startSeed);
            }
        }
        System.out.printf(Locale.ROOT, "TOTAL plans=%d elapsedMs=%.3f%n",
                (long) plans * snapshot.difficulties().size() * snapshot.encounters().size(),
                (System.nanoTime() - runStarted) / 1_000_000.0D);
    }

    private static void simulate(CompositionSnapshot snapshot, DifficultyProfile difficulty,
                                 EncounterProfile encounter, int plans, int baseBudget,
                                 long startSeed) {
        int[] sizes = new int[plans];
        Map<String, Long> counts = new HashMap<>();
        Map<String, Long> appearances = new HashMap<>();
        snapshot.speciesById().keySet().forEach(id -> {
            counts.put(id, 0L);
            appearances.put(id, 0L);
        });
        long totalSpent = 0L;
        long totalRemaining = 0L;
        long totalHeavy = 0L;
        long totalWarnings = 0L;
        int warningPlans = 0;
        int heavyPlans = 0;
        int emptyPlans = 0;
        int budgetViolations = 0;
        int entityViolations = 0;
        int heavyViolations = 0;
        int superHeavyViolations = 0;
        long totalSuperHeavy = 0L;
        long nanos = 0L;
        int entityCap = Math.min(difficulty.maxEntitiesPerGroup(), encounter.maxEntities());
        int heavyCap = Math.min(difficulty.maxHeavyPerGroup(), entityCap);
        int superHeavyCap = Math.min(difficulty.maxSuperHeavyPerGroup(), heavyCap);

        for (int index = 0; index < plans; index++) {
            long seed = startSeed + index;
            long started = System.nanoTime();
            CompositionPlan plan = CompositionPlanner.plan(snapshot, difficulty.id(),
                    encounter.id(), baseBudget, seed);
            nanos += System.nanoTime() - started;
            sizes[index] = plan.entityCount();
            totalSpent += plan.spentBudget();
            totalRemaining += plan.remainingBudget();
            totalHeavy += plan.heavyCount();
            if (plan.heavyCount() > 0) {
                heavyPlans++;
            }
            if (plan.entityCount() == 0) {
                emptyPlans++;
            }
            if (!plan.warnings().isEmpty()) {
                warningPlans++;
                totalWarnings += plan.warnings().size();
            }
            if (plan.spentBudget() > plan.effectiveBudget() || plan.remainingBudget() < 0
                    || plan.spentBudget() + plan.remainingBudget() != plan.effectiveBudget()) {
                budgetViolations++;
            }
            if (plan.entityCount() > entityCap) {
                entityViolations++;
            }
            if (plan.heavyCount() > heavyCap) {
                heavyViolations++;
            }
            // Super-heavies are counted from the ENTRIES, not from a plan field: the plan
            // carries a heavy total but not a super-heavy one, and adding a field to the plan
            // record would change a wire-visible type for a statistic only this test reads.
            int superHeavy = 0;
            for (CompositionPlan.Entry entry : plan.entries()) {
                if (entry.role() == SpawnRole.SUPER_HEAVY) {
                    superHeavy += entry.count();
                }
            }
            totalSuperHeavy += superHeavy;
            if (superHeavy > superHeavyCap) {
                superHeavyViolations++;
            }
            for (CompositionPlan.Entry entry : plan.entries()) {
                counts.compute(entry.speciesId(), (key, value) -> value + entry.count());
                appearances.compute(entry.speciesId(), (key, value) -> value + 1L);
                SpeciesSpawnProfile species = snapshot.species(entry.speciesId());
                int cap = species.maxPerGroup() == 0
                        ? CompositionSnapshotValidator.MAX_ENTITIES_PER_GROUP
                        : species.maxPerGroup();
                if (entry.count() > cap) {
                    entityViolations++;
                }
            }
        }

        java.util.Arrays.sort(sizes);
        double averageSize = (double) java.util.Arrays.stream(sizes).sum() / plans;
        double averageSpent = (double) totalSpent / plans;
        double averageRemaining = (double) totalRemaining / plans;
        System.out.printf(Locale.ROOT,
                "DIFFICULTY %d encounter=%s plans=%d avgGroup=%.3f p50=%d p95=%d "
                        + "avgSpent=%.3f avgRemaining=%.3f heavyRate=%.4f heavyAvg=%.4f "
                        + "budgetViolations=%d entityCapViolations=%d heavyCapViolations=%d "
                        + "superHeavyCapViolations=%d superHeavyAvg=%.4f "
                        + "empty=%d warningPlans=%d warnings=%d avgPlannerUs=%.3f%n",
                difficulty.id(), encounter.id(), plans, averageSize, percentile(sizes, 0.50D),
                percentile(sizes, 0.95D), averageSpent, averageRemaining,
                (double) heavyPlans / plans, (double) totalHeavy / plans,
                budgetViolations, entityViolations, heavyViolations, superHeavyViolations,
                (double) totalSuperHeavy / plans, emptyPlans,
                warningPlans, totalWarnings, (double) nanos / plans / 1_000.0D);
        for (String speciesId : snapshot.speciesById().keySet()) {
            System.out.printf(Locale.ROOT, "  SPECIES %s avg=%.4f appearance=%.4f%n",
                    speciesId, (double) counts.get(speciesId) / plans,
                    (double) appearances.get(speciesId) / plans);
        }
        if (budgetViolations != 0 || entityViolations != 0 || heavyViolations != 0
                || superHeavyViolations != 0) {
            throw new AssertionError("planner violated a hard cap for difficulty "
                    + difficulty.id() + " / " + encounter.id());
        }
    }

    private static int percentile(int[] sorted, double percentile) {
        return sorted[Math.max(0, (int) Math.ceil(sorted.length * percentile) - 1)];
    }

    private static CompositionSnapshot read(Path path) throws Exception {
        // Delegates to the shared reader so the composition sweep and the 
        // encounter sweep can never disagree about what the profile TSV says.
        return CompositionTsvReader.read(path);
    }
}
