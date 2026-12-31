package com.myhd2.hd2enemies.combat.encounter;

import com.myhd2.hd2enemies.combat.composition.CompositionPlan;
import com.myhd2.hd2enemies.combat.composition.CompositionPlanner;
import com.myhd2.hd2enemies.combat.composition.CompositionSnapshot;
import com.myhd2.hd2enemies.combat.composition.CompositionSnapshotValidator;
import com.myhd2.hd2enemies.combat.composition.CompositionTsvReader;
import com.myhd2.hd2enemies.combat.composition.DifficultyProfile;
import com.myhd2.hd2enemies.combat.composition.EncounterProfile;
import com.myhd2.hd2enemies.combat.composition.SpawnRole;
import com.myhd2.hd2enemies.combat.composition.SpeciesSpawnProfile;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Large-sweep offline simulation of the  encounter pipeline, fed by
 * {@code tools/sim_encounter.py} from the authoritative JSON.
 *
 * <p>It runs the <b>production</b> planner, seed derivation, wave partition and reservation
 * ledger - not stand-ins - over every difficulty, every real encounter profile and a large
 * number of seeds, and fails the build on the first violated invariant.
 *
 * <p>What is simulated rather than measured: entity <i>placement</i>. The real placement is a
 * bounded heightmap search in a live world. Here each entity is placed with a fixed POC
 * failure rate, purely so the accounting arithmetic sees partial waves. Nothing about the
 * failure rate is a claim about the game; it exists to exercise refunds.
 */
public final class EncounterSimulation {

    /** POC synthetic placement failure rate. Not a measured game value. */
    private static final double PLACEMENT_FAILURE_POC = 0.05D;

    private static final EncounterType[] SWEPT = {
            EncounterType.PATROL, EncounterType.BREACH,
            EncounterType.OBJECTIVE_GUARD, EncounterType.AMBIENT,
    };

    private static final String BILE_TITAN = "hd2enemies:bile_titan";
    private static final String BEHEMOTH = "hd2enemies:behemoth_charger";

    private EncounterSimulation() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 3) {
            throw new IllegalArgumentException(
                    "usage: EncounterSimulation <input.tsv> <plans> <missionSeed>");
        }
        Path input = Path.of(args[0]);
        int plans = Integer.parseInt(args[1]);
        long missionSeed = Long.parseLong(args[2]);
        if (plans < 100) {
            throw new IllegalArgumentException("plans must be >= 100");
        }
        CompositionSnapshot snapshot = CompositionTsvReader.read(input);
        if (snapshot.speciesById().size() < 4) {
            throw new IllegalArgumentException("composition TSV looks truncated: found "
                    + snapshot.speciesById().size() + " species, expected at least 4");
        }
        EncounterConfig config = EncounterConfig.DEFAULT;

        System.out.println("== structural profile gates (production planner, probe weights) ==");
        structuralGates(snapshot, config);

        System.out.println("== sweep ==");
        long totalPlans = 0L;
        long totalEntities = 0L;
        long totalCost = 0L;
        long totalSuperHeavy = 0L;
        long totalHeavy = 0L;
        long totalPlacementFailures = 0L;
        long totalRefundedCost = 0L;
        int violations = 0;
        for (EncounterType type : SWEPT) {
            for (DifficultyProfile difficulty : snapshot.difficulties()) {
                Sweep sweep = sweep(snapshot, difficulty, type, plans, missionSeed, config);
                totalPlans += sweep.plans;
                totalEntities += sweep.entities;
                totalCost += sweep.cost;
                totalSuperHeavy += sweep.superHeavy;
                totalHeavy += sweep.heavy;
                totalPlacementFailures += sweep.placementFailures;
                totalRefundedCost += sweep.refundedCost;
                violations += sweep.violations;
                System.out.printf(Locale.ROOT,
                        "D%-2d %-16s plans=%d wavesAvg=%.3f avgEntities=%.3f avgCost=%.3f "
                                + "heavyRate=%.4f superHeavyRate=%.4f maxWaves=%d "
                                + "empty=%d capViolations=%d waveViolations=%d ledgerViolations=%d%n",
                        difficulty.id(), type.shortName(), sweep.plans, sweep.averageWaves,
                        (double) sweep.entities / sweep.plans,
                        (double) sweep.cost / sweep.plans,
                        (double) sweep.heavyPlans / sweep.plans,
                        (double) sweep.superHeavyPlans / sweep.plans,
                        sweep.maxWaves, sweep.emptyPlans, sweep.capViolations,
                        sweep.waveViolations, sweep.ledgerViolations);
            }
        }
        System.out.printf(Locale.ROOT,
                "TOTAL plans=%d entities=%d cost=%d heavy=%d superHeavy=%d "
                        + "placementFailures=%d refundedCost=%d violations=%d%n",
                totalPlans, totalEntities, totalCost, totalHeavy, totalSuperHeavy,
                totalPlacementFailures, totalRefundedCost, violations);
        if (violations != 0) {
            throw new AssertionError("encounter simulation violated " + violations
                    + " invariant(s) - see the per-row counts above");
        }
        System.out.println("ENCOUNTER SIMULATION PASS: "
                + totalPlans + " plans, wave partition exact, caps respected, ledger balanced");
    }

    // ------------------------------------------------------------------ structure

    /**
     * Proves which species a profile <b>can</b> field, using the production planner.
     *
     * <p>Watching a 10,000-seed sweep for a species that never appears cannot distinguish
     * "forbidden by the profile" from "allowed but rare". So the gate is tested directly: build
     * the same snapshot with every species' weight zeroed except the probe's, and ask the
     * planner for a generous group. If the probe still does not appear, something upstream of
     * the weight - the difficulty's allowed roles, the species' difficulty range, or the
     * encounter's role multiplier - is blocking it, which is exactly what the acceptance
     * criteria are about.
     */
    private static void structuralGates(CompositionSnapshot snapshot, EncounterConfig config) {
        check(config.missionDifficultyFallback() == 10, "new missions default to D10");
        for (int difficulty = 1; difficulty <= 10; difficulty++) {
            for (EncounterType type : SWEPT) {
                boolean titanAllowed = difficulty >= 8
                        && (type == EncounterType.BREACH || type == EncounterType.OBJECTIVE_GUARD);
                check(probe(snapshot, difficulty, type, BILE_TITAN) == titanAllowed,
                        "Bile Titan eligibility mismatch for " + type + " at D" + difficulty);
            }
            check(probe(snapshot, difficulty, EncounterType.DEBUG, BILE_TITAN) == (difficulty >= 8),
                    "explicit debug profile must retain D8+ Bile Titan eligibility");
            boolean patrolHeavy = probe(snapshot, difficulty, EncounterType.PATROL, BEHEMOTH);
            check(patrolHeavy == (difficulty >= 5),
                    "a patrol may field a HEAVY only at D5+ (D" + difficulty + " was "
                            + patrolHeavy + ")");
            boolean breachHeavy = probe(snapshot, difficulty, EncounterType.BREACH, BEHEMOTH);
            check(breachHeavy == (difficulty >= 5),
                    "a breach may field a HEAVY only at D5+ (D" + difficulty + " was "
                            + breachHeavy + ")");
        }
        System.out.println("  fallback=D10, BileTitan=breach/objective_guard/debug D8+, "
                + "patrol/HEAVY=D5+ (probe budgets "
                + config.patrolBaseBudget() + "/" + config.breachBaseBudget() + "/"
                + config.objectiveGuardBaseBudget() + "/" + config.ambientBaseBudget() + ")");
    }

    /** True when the production planner can buy the species for this profile. */
    private static boolean probe(CompositionSnapshot snapshot, int difficulty,
                                 EncounterType type, String speciesId) {
        List<SpeciesSpawnProfile> rows = new ArrayList<>();
        for (SpeciesSpawnProfile row : snapshot.species()) {
            double weight = row.speciesId().equals(speciesId) ? 1.0D : 0.0D;
            rows.add(new SpeciesSpawnProfile(row.speciesId(), row.spawnCost(), weight,
                    row.minDifficulty(), row.maxDifficulty(), row.minPerGroup(),
                    row.maxPerGroup(), row.role(), row.tags()));
        }
        CompositionSnapshot probeSnapshot = CompositionSnapshotValidator.validateAndCreate(
                rows, snapshot.difficulties(), snapshot.encounters());
        CompositionPlan plan = CompositionPlanner.plan(probeSnapshot, difficulty,
                type.encounterId(), CompositionSnapshotValidator.MAX_BUDGET, 4242L);
        return plan.entries().stream().anyMatch(entry -> entry.speciesId().equals(speciesId));
    }

    // ------------------------------------------------------------------ sweep

    private record Sweep(long plans, long entities, long cost, long heavy, long superHeavy,
                         long heavyPlans, long superHeavyPlans, long placementFailures,
                         long refundedCost, int maxWaves, long emptyPlans, double averageWaves,
                         int violations, int capViolations, int waveViolations,
                         int ledgerViolations) {
    }

    private static Sweep sweep(CompositionSnapshot snapshot, DifficultyProfile difficulty,
                               EncounterType type, int plans, long missionSeed,
                               EncounterConfig config) {
        int baseBudget = config.baseBudgetFor(type);
        int entityCap = Math.min(difficulty.maxEntitiesPerGroup(),
                snapshot.encounter(type.encounterId()).maxEntities());
        entityCap = Math.min(entityCap, CompositionSnapshotValidator.MAX_ENTITIES_PER_GROUP);
        int heavyCap = Math.min(difficulty.maxHeavyPerGroup(), entityCap);
        int superHeavyCap = Math.min(difficulty.maxSuperHeavyPerGroup(), heavyCap);

        long entities = 0L;
        long cost = 0L;
        long heavy = 0L;
        long superHeavy = 0L;
        long heavyPlans = 0L;
        long superHeavyPlans = 0L;
        long placementFailures = 0L;
        long refundedCost = 0L;
        long emptyPlans = 0L;
        long wavesTotal = 0L;
        int maxWaves = 0;
        int capViolations = 0;
        int waveViolations = 0;
        int ledgerViolations = 0;

        for (int index = 0; index < plans; index++) {
            // Anchors walk a bounded grid so consecutive seeds differ by position as well as by
            // serial - a seed that only varied one input would not exercise the mix.
            double anchorX = (index % 512) - 256.0D;
            double anchorZ = ((index / 512) % 512) - 256.0D;
            long seed = EncounterSeed.of(missionSeed, index, type, anchorX, anchorZ);
            CompositionPlan plan = CompositionPlanner.plan(snapshot, difficulty.id(),
                    type.encounterId(), baseBudget, seed);
            EncounterWavePlan wavePlan = EncounterWavePlan.of(type, plan,
                    config.breachEntitiesPerWave(), config.maxBreachWaves(), seed);

            entities += plan.entityCount();
            cost += plan.spentBudget();
            heavy += plan.heavyCount();
            if (plan.heavyCount() > 0) {
                heavyPlans++;
            }
            int planSuperHeavy = wavePlan.superHeavyCount();
            superHeavy += planSuperHeavy;
            if (planSuperHeavy > 0) {
                superHeavyPlans++;
            }
            if (plan.entityCount() == 0) {
                emptyPlans++;
            }
            if (plan.entityCount() > entityCap || plan.heavyCount() > heavyCap
                    || planSuperHeavy > superHeavyCap
                    || plan.spentBudget() > plan.effectiveBudget()
                    || plan.spentBudget() + plan.remainingBudget() != plan.effectiveBudget()) {
                capViolations++;
            }
            if (type == EncounterType.PATROL && planSuperHeavy != 0) {
                capViolations++;
            }

            // Deterministic partition: every entity in exactly one wave, totals preserved.
            if (WavePartition.countEntities(wavePlan.waves()) != plan.entityCount()
                    || WavePartition.countCost(wavePlan.waves()) != plan.spentBudget()
                    || wavePlan.waveCount() > config.maxBreachWaves()) {
                waveViolations++;
            }
            if (type == EncounterType.BREACH) {
                // The original profile had 6, 8, ..., 24 entities, four per wave, max four
                // waves. Compare every frozen plan with that reference at its own difficulty.
                int oldEntities = 4 + difficulty.id() * 2;
                int oldWaves = WavePartition.waveCountFor(oldEntities, 4, 4);
                int count = wavePlan.waveCount();
                if (plan.entityCount() <= oldEntities || count <= oldWaves
                        || WavePartition.breachDueTick(0, count, 40) != 40
                        || WavePartition.breachDueTick(count - 1, count, 40) != oldWaves * 40 + 1200) {
                    waveViolations++;
                }
            }
            maxWaves = Math.max(maxWaves, wavePlan.waveCount());
            wavesTotal += wavePlan.waveCount();

            // Synthetic placement, then the production ledger over the real wave plan.
            EncounterReservation reservation = EncounterReservation.open(
                    plan.entityCount(), plan.spentBudget(), 1);
            EncounterRandom placement = new EncounterRandom(seed ^ 0x504C4143454D454EL);
            int placedEntities = 0;
            int placedCost = 0;
            for (int wave = 0; wave < wavePlan.waveCount(); wave++) {
                List<CompositionPlan.Entry> rows = wavePlan.wave(wave);
                int waveEntities = 0;
                int waveCost = 0;
                for (CompositionPlan.Entry entry : rows) {
                    waveEntities += entry.count();
                    waveCost += entry.count() * entry.spawnCost();
                    for (int n = 0; n < entry.count(); n++) {
                        if (placement.nextDouble() >= PLACEMENT_FAILURE_POC) {
                            placedEntities++;
                            placedCost += entry.spawnCost();
                        }
                    }
                }
                reservation.noteWaveDispatched(waveEntities);
                if (wave == 0) {
                    // The director resolves the group slot on the first spawn attempt, whether
                    // it created the group or handed the slot back.
                    reservation.noteGroupSlotResolved();
                }
                reservation.noteWavePlaced(placedEntities - reservation.placedEntities(),
                        placedCost - reservation.placedCost());
            }
            reservation.close();
            PlacementAccounting accounting = reservation.accounting();
            if (reservation.remainingEntities() != 0 || reservation.remainingGroups() != 0
                    || accounting.plannedEntities() != plan.entityCount()
                    || accounting.plannedCost() != plan.spentBudget()
                    || accounting.refundedCost() != plan.spentBudget() - placedCost
                    || accounting.placementFailures() != plan.entityCount() - placedEntities
                    || accounting.placedCost() != placedCost
                    || accounting.placedEntities() != placedEntities) {
                ledgerViolations++;
            }
            placementFailures += accounting.placementFailures();
            refundedCost += accounting.refundedCost();
        }

        int violations = capViolations + waveViolations + ledgerViolations;
        return new Sweep(plans, entities, cost, heavy, superHeavy, heavyPlans, superHeavyPlans,
                placementFailures, refundedCost, maxWaves, emptyPlans,
                (double) wavesTotal / plans, violations, capViolations, waveViolations,
                ledgerViolations);
    }

    private static void check(boolean result, String message) {
        if (!result) {
            throw new AssertionError(message);
        }
    }
}
