package com.myhd2.hd2enemies.combat.composition;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** JDK-only deterministic checks run by tools/sim_composition.py. */
public final class CompositionPlannerSelfTest {
    private CompositionPlannerSelfTest() {
    }

    public static void main(String[] args) {
        sameSeedIsIdentical();
        differentSeedsChangeDistribution();
        budgetBoundaries();
        allWeightsZeroStops();
        speciesCapIsHard();
        heavyCapsAreHard();
        difficultyAndEncounterFiltersApply();
        minimumFailureIsReported();
        invalidConfigurationIsRejected();
        reloadPublishesNewSnapshotAndRetainsOnFailure();
        System.out.println("COMPOSITION SELF-TEST PASS: deterministic, bounded, filters, validation, reload");
    }

    private static void sameSeedIsIdentical() {
        CompositionSnapshot snapshot = snapshot(List.of(
                species("hd2enemies:scavenger", 1, 1.0, 1, -1, 0, 0, SpawnRole.LIGHT)),
                12, 0, defaultEncounterRows());
        CompositionPlan a = plan(snapshot, 5, 48, 123456789L);
        CompositionPlan b = plan(snapshot, 5, 48, 123456789L);
        check(a.equals(b), "same config + seed must produce equal plans");
    }

    private static void differentSeedsChangeDistribution() {
        CompositionSnapshot snapshot = snapshot(List.of(
                species("hd2enemies:scavenger", 1, 1.0, 1, -1, 0, 0, SpawnRole.LIGHT),
                species("hd2enemies:warrior", 1, 1.0, 1, -1, 0, 0, SpawnRole.LIGHT)),
                20, 0, defaultEncounterRows());
        CompositionPlan a = plan(snapshot, 8, 20, 1L);
        CompositionPlan b = plan(snapshot, 8, 20, 2L);
        check(!a.entries().equals(b.entries()), "different seeds should change the distribution");
    }

    private static void budgetBoundaries() {
        CompositionSnapshot snapshot = snapshot(List.of(
                species("hd2enemies:warrior", 2, 1.0, 1, -1, 0, 0, SpawnRole.MEDIUM)),
                20, 0, defaultEncounterRows());
        CompositionPlan under = plan(snapshot, 1, 1, 11L);
        check(under.entityCount() == 0 && under.remainingBudget() == 1,
                "budget below cheapest cost should produce an empty plan");
        CompositionPlan exact = plan(snapshot, 1, 2, 11L);
        check(exact.entityCount() == 1 && exact.spentBudget() == 2
                        && exact.remainingBudget() == 0,
                "budget exactly equal to cost should buy one species");
        CompositionPlan large = plan(snapshot(List.of(
                species("hd2enemies:scavenger", 1, 1.0, 1, -1, 0, 0, SpawnRole.LIGHT)),
                8, 0, defaultEncounterRows()), 10, 100_000, 1L);
        check(large.entityCount() == 8, "large budget must stop at the entity cap");
    }

    private static void allWeightsZeroStops() {
        CompositionSnapshot snapshot = snapshot(List.of(
                species("hd2enemies:scavenger", 1, 0.0, 1, -1, 0, 0, SpawnRole.LIGHT)),
                12, 0, defaultEncounterRows());
        CompositionPlan plan = plan(snapshot, 4, 40, 1L);
        check(plan.entries().isEmpty() && !plan.warnings().isEmpty(),
                "zero total weight must stop with a warning");
    }

    private static void speciesCapIsHard() {
        CompositionSnapshot snapshot = snapshot(List.of(
                species("hd2enemies:scavenger", 1, 1.0, 1, -1, 0, 1, SpawnRole.LIGHT),
                species("hd2enemies:warrior", 1, 0.0, 1, -1, 0, 0, SpawnRole.MEDIUM)),
                12, 0, defaultEncounterRows());
        CompositionPlan plan = plan(snapshot, 7, 100, 123L);
        check(count(plan, "hd2enemies:scavenger") <= 1,
                "maxPerGroup=1 must not be exceeded");
    }

    private static void heavyCapsAreHard() {
        CompositionSnapshot noneAllowed = snapshot(List.of(
                species("hd2enemies:behemoth_charger", 1, 1.0, 1, -1, 0, 0,
                        SpawnRole.HEAVY)), 16, 0, defaultEncounterRows());
        check(plan(noneAllowed, 8, 100, 22L).heavyCount() == 0,
                "heavy cap zero must forbid heavy entries");

        CompositionSnapshot oneAllowed = snapshot(List.of(
                species("hd2enemies:behemoth_charger", 1, 1.0, 1, -1, 0, 0,
                        SpawnRole.HEAVY)), 16, 1, defaultEncounterRows());
        check(plan(oneAllowed, 8, 100, 22L).heavyCount() == 1,
                "heavy cap one must permit at most one heavy");
    }

    private static void difficultyAndEncounterFiltersApply() {
        CompositionSnapshot difficulty = snapshot(List.of(
                species("hd2enemies:behemoth_charger", 1, 1.0, 5, -1, 0, 0,
                        SpawnRole.HEAVY)), 16, 4, defaultEncounterRows());
        check(plan(difficulty, 4, 100, 1L).entityCount() == 0,
                "minDifficulty must filter the species");

        List<EncounterProfile> rows = defaultEncounterRows();
        rows.set(rows.size() - 1, encounter("hd2enemies:debug", Map.of(
                SpawnRole.LIGHT, 0.0D), 64, 0));
        CompositionSnapshot encounter = snapshot(List.of(
                species("hd2enemies:scavenger", 1, 1.0, 1, -1, 0, 0, SpawnRole.LIGHT)),
                12, 0, rows);
        check(plan(encounter, 4, 40, 1L).entityCount() == 0,
                "encounter role multiplier zero must exclude that role");
    }

    private static void invalidConfigurationIsRejected() {
        boolean rejected = false;
        try {
            snapshot(List.of(species("hd2enemies:bad", 0, 1.0, 1, -1, 0, 0,
                    SpawnRole.LIGHT)), 12, 0, defaultEncounterRows());
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "spawnCost <= 0 must be rejected");
    }

    private static void minimumFailureIsReported() {
        CompositionSnapshot snapshot = snapshot(List.of(
                species("hd2enemies:behemoth_charger", 1, 1.0, 5, -1, 1, 1,
                        SpawnRole.HEAVY)), 16, 0, defaultEncounterRows());
        CompositionPlan plan = plan(snapshot, 4, 100, 2L);
        check(plan.entityCount() == 0 && plan.warnings().stream()
                        .anyMatch(warning -> warning.contains("minimum not met")),
                "unachievable minPerGroup must produce a warning without bypassing filters");
    }

    private static void reloadPublishesNewSnapshotAndRetainsOnFailure() {
        CompositionSnapshot first = snapshot(List.of(
                species("hd2enemies:scavenger", 1, 1.0, 1, -1, 0, 0, SpawnRole.LIGHT),
                species("hd2enemies:warrior", 1, 0.0, 1, -1, 0, 0, SpawnRole.LIGHT)),
                12, 0, defaultEncounterRows());
        CompositionSnapshot second = snapshot(List.of(
                species("hd2enemies:scavenger", 1, 0.0, 1, -1, 0, 0, SpawnRole.LIGHT),
                species("hd2enemies:warrior", 1, 1.0, 1, -1, 0, 0, SpawnRole.LIGHT)),
                12, 0, defaultEncounterRows());
        CompositionSnapshotStore store = new CompositionSnapshotStore();
        check(store.reload(() -> first), "first valid snapshot should publish");
        CompositionPlan oldPlan = plan(store.current(), 5, 4, 77L);
        check(store.reload(() -> second), "valid reloaded snapshot should publish");
        CompositionPlan newPlan = plan(store.current(), 5, 4, 77L);
        check(!oldPlan.entries().equals(newPlan.entries()), "reload should change plan data");
        CompositionSnapshot current = store.current();
        check(!store.reload(() -> {
            throw new IllegalArgumentException("invalid profile");
        }), "invalid reload should fail");
        check(store.current() == current, "failed reload must keep the previous snapshot object");
    }

    private static CompositionPlan plan(CompositionSnapshot snapshot, int difficulty,
                                        int budget, long seed) {
        return CompositionPlanner.plan(snapshot, difficulty, "hd2enemies:debug", budget, seed);
    }

    private static int count(CompositionPlan plan, String speciesId) {
        return plan.entries().stream().filter(row -> row.speciesId().equals(speciesId))
                .mapToInt(CompositionPlan.Entry::count).sum();
    }

    private static SpeciesSpawnProfile species(String id, int cost, double weight,
                                               int minDifficulty, int maxDifficulty,
                                               int minPerGroup, int maxPerGroup, SpawnRole role) {
        return new SpeciesSpawnProfile(id, cost, weight, minDifficulty, maxDifficulty,
                minPerGroup, maxPerGroup, role, Set.of("organic"));
    }

    private static CompositionSnapshot snapshot(List<SpeciesSpawnProfile> species,
                                                int entityCap, int heavyCap,
                                                List<EncounterProfile> encounters) {
        List<DifficultyProfile> difficulties = new ArrayList<>();
        EnumMap<SpawnRole, Double> roleWeights = new EnumMap<>(SpawnRole.class);
        for (SpawnRole role : SpawnRole.values()) {
            roleWeights.put(role, 1.0D);
        }
        Map<String, Double> encounterMultipliers = Map.of(
                "hd2enemies:patrol", 1.0D,
                "hd2enemies:breach", 1.0D,
                "hd2enemies:objective_guard", 1.0D,
                "hd2enemies:ambient", 1.0D,
                "hd2enemies:debug", 1.0D);
        for (int id = 1; id <= 10; id++) {
            // maxSuperHeavyPerGroup = heavyCap, so this fixture does not further restrict
            // super-heavies: the point of these cases is the heavy cap and the budget, and a
            // tighter super-heavy cap here would silently change what they are testing.
            difficulties.add(new DifficultyProfile(id, 1.0D, 0, 100_000,
                    entityCap, heavyCap, heavyCap, EnumSet.allOf(SpawnRole.class), roleWeights,
                    encounterMultipliers));
        }
        return CompositionSnapshotValidator.validateAndCreate(species, difficulties, encounters);
    }

    private static List<EncounterProfile> defaultEncounterRows() {
        return new ArrayList<>(List.of(
                encounter("hd2enemies:patrol", Map.of(), 64, 0),
                encounter("hd2enemies:breach", Map.of(), 64, 0),
                encounter("hd2enemies:objective_guard", Map.of(), 64, 0),
                encounter("hd2enemies:ambient", Map.of(), 64, 0),
                encounter("hd2enemies:debug", Map.of(), 64, 0)));
    }

    private static EncounterProfile encounter(String id, Map<SpawnRole, Double> roleWeights,
                                              int max, int min) {
        return new EncounterProfile(id, 1.0D, min, max, roleWeights,
                Map.of(), Set.of(), Set.of());
    }

    private static void check(boolean result, String message) {
        if (!result) {
            throw new AssertionError(message);
        }
    }
}
