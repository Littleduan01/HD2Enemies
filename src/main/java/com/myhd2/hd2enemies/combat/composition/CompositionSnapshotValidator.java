package com.myhd2.hd2enemies.combat.composition;

import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** Validates profile data before a complete snapshot can be published. */
public final class CompositionSnapshotValidator {
    public static final int MAX_ENTITIES_PER_GROUP = 64;
    public static final int MAX_BUDGET = 100_000;
    public static final int MAX_SPECIES = 128;

    private static final Pattern RESOURCE_ID = Pattern.compile(
            "^[a-z0-9_.-]+:[a-z0-9/._-]+$");
    private static final Pattern TAG = Pattern.compile("^[a-z0-9_.:-]{1,64}$");
    private static final Set<String> REQUIRED_ENCOUNTERS = Set.of(
            "hd2enemies:patrol", "hd2enemies:breach", "hd2enemies:objective_guard",
            "hd2enemies:ambient", "hd2enemies:debug");

    private CompositionSnapshotValidator() {
    }

    public static CompositionSnapshot validateAndCreate(
            Collection<SpeciesSpawnProfile> speciesRows,
            Collection<DifficultyProfile> difficultyRows,
            Collection<EncounterProfile> encounterRows) {
        if (speciesRows == null || speciesRows.isEmpty() || speciesRows.size() > MAX_SPECIES) {
            throw new IllegalArgumentException("species profile count must be 1.." + MAX_SPECIES);
        }
        Map<String, SpeciesSpawnProfile> species = new TreeMap<>();
        for (SpeciesSpawnProfile row : speciesRows) {
            validateSpecies(row);
            if (species.putIfAbsent(row.speciesId(), row) != null) {
                throw new IllegalArgumentException("duplicate species profile " + row.speciesId());
            }
        }

        Map<Integer, DifficultyProfile> difficulties = new TreeMap<>();
        for (DifficultyProfile row : difficultyRows) {
            validateDifficulty(row);
            if (difficulties.putIfAbsent(row.id(), row) != null) {
                throw new IllegalArgumentException("duplicate difficulty " + row.id());
            }
        }
        for (int id = 1; id <= 10; id++) {
            if (!difficulties.containsKey(id)) {
                throw new IllegalArgumentException("missing difficulty profile " + id);
            }
        }
        if (difficulties.size() != 10) {
            throw new IllegalArgumentException("difficulty ids must be 1..10");
        }

        Map<String, EncounterProfile> encounters = new TreeMap<>();
        for (EncounterProfile row : encounterRows) {
            validateEncounter(row);
            if (encounters.putIfAbsent(row.id(), row) != null) {
                throw new IllegalArgumentException("duplicate encounter profile " + row.id());
            }
        }
        if (!encounters.keySet().containsAll(REQUIRED_ENCOUNTERS)) {
            Set<String> missing = new HashSet<>(REQUIRED_ENCOUNTERS);
            missing.removeAll(encounters.keySet());
            throw new IllegalArgumentException("missing required encounters " + missing);
        }

        for (DifficultyProfile row : difficulties.values()) {
            for (String id : row.encounterMultipliers().keySet()) {
                if (!encounters.containsKey(id)) {
                    throw new IllegalArgumentException("difficulty " + row.id()
                            + " references unknown encounter " + id);
                }
            }
        }
        for (EncounterProfile row : encounters.values()) {
            for (String id : row.speciesWeightMultipliers().keySet()) {
                if (!species.containsKey(id)) {
                    throw new IllegalArgumentException("encounter " + row.id()
                            + " references unknown species " + id);
                }
            }
        }
        return new CompositionSnapshot(species, difficulties, encounters);
    }

    private static void validateSpecies(SpeciesSpawnProfile row) {
        if (row == null || !resourceId(row.speciesId())) {
            throw new IllegalArgumentException("invalid species resource id");
        }
        if (row.spawnCost() <= 0 || row.spawnCost() > MAX_BUDGET) {
            throw new IllegalArgumentException(row.speciesId() + ": spawnCost must be 1.."
                    + MAX_BUDGET);
        }
        finiteRange(row.compositionWeight(), 0.0, 1_000_000.0,
                row.speciesId() + ": compositionWeight");
        if (row.minDifficulty() < 1 || row.minDifficulty() > 10
                || (row.maxDifficulty() != -1
                && (row.maxDifficulty() < row.minDifficulty() || row.maxDifficulty() > 10))) {
            throw new IllegalArgumentException(row.speciesId() + ": invalid difficulty range");
        }
        if (row.minPerGroup() < 0 || row.minPerGroup() > MAX_ENTITIES_PER_GROUP
                || row.maxPerGroup() < 0 || row.maxPerGroup() > MAX_ENTITIES_PER_GROUP
                || (row.maxPerGroup() > 0 && row.minPerGroup() > row.maxPerGroup())) {
            throw new IllegalArgumentException(row.speciesId() + ": invalid per-group limits");
        }
        if (row.role() == null) {
            throw new IllegalArgumentException(row.speciesId() + ": role is required");
        }
        validateTags(row.tags(), row.speciesId() + ": tags");
    }

    private static void validateDifficulty(DifficultyProfile row) {
        if (row == null || row.id() < 1 || row.id() > 10) {
            throw new IllegalArgumentException("difficulty id must be 1..10");
        }
        finiteRange(row.budgetMultiplier(), 0.0, 10.0,
                "difficulty " + row.id() + ": budgetMultiplier");
        if (row.minBudget() < 0 || row.maxBudget() <= 0 || row.maxBudget() > MAX_BUDGET
                || row.minBudget() > row.maxBudget()) {
            throw new IllegalArgumentException("difficulty " + row.id() + ": invalid budget range");
        }
        if (row.maxEntitiesPerGroup() < 1
                || row.maxEntitiesPerGroup() > MAX_ENTITIES_PER_GROUP
                || row.maxHeavyPerGroup() < 0
                || row.maxHeavyPerGroup() > row.maxEntitiesPerGroup()) {
            throw new IllegalArgumentException("difficulty " + row.id() + ": invalid group caps");
        }
        // The super-heavy cap is a SUBSET of the heavy cap, so it must not exceed it. A profile
        // that allowed more super-heavies than heavies would be silently unenforceable: the
        // planner ANDs the two, so the heavy cap would quietly be the real limit and the
        // super-heavy number would be a lie in the data.
        if (row.maxSuperHeavyPerGroup() < 0
                || row.maxSuperHeavyPerGroup() > row.maxHeavyPerGroup()) {
            throw new IllegalArgumentException("difficulty " + row.id()
                    + ": maxSuperHeavyPerGroup must be within maxHeavyPerGroup");
        }
        validateRoleWeights(row.roleWeightMultipliers(), "difficulty " + row.id());
        validateMultipliers(row.encounterMultipliers(), "difficulty encounter multipliers");
        if (row.allowedRoles() == null) {
            throw new IllegalArgumentException("difficulty " + row.id() + ": allowedRoles required");
        }
    }

    private static void validateEncounter(EncounterProfile row) {
        if (row == null || !resourceId(row.id())) {
            throw new IllegalArgumentException("invalid encounter resource id");
        }
        finiteRange(row.budgetMultiplier(), 0.0, 10.0,
                row.id() + ": budgetMultiplier");
        if (row.minEntities() < 0 || row.minEntities() > MAX_ENTITIES_PER_GROUP
                || row.maxEntities() < 1 || row.maxEntities() > MAX_ENTITIES_PER_GROUP
                || row.minEntities() > row.maxEntities()) {
            throw new IllegalArgumentException(row.id() + ": invalid entity bounds");
        }
        validateRoleWeights(row.roleWeightMultipliers(), row.id());
        validateMultipliers(row.speciesWeightMultipliers(), row.id() + " species multipliers");
        validateTags(row.requiredTags(), row.id() + ": requiredTags");
        validateTags(row.forbiddenTags(), row.id() + ": forbiddenTags");
    }

    private static void validateRoleWeights(Map<SpawnRole, Double> values, String label) {
        if (values == null) {
            throw new IllegalArgumentException(label + ": role multipliers required");
        }
        for (Map.Entry<SpawnRole, Double> entry : values.entrySet()) {
            if (entry.getKey() == null) {
                throw new IllegalArgumentException(label + ": invalid role multiplier key");
            }
            finiteRange(entry.getValue(), 0.0, 100.0, label + ": role weight multiplier");
        }
    }

    private static void validateMultipliers(Map<String, Double> values, String label) {
        if (values == null) {
            throw new IllegalArgumentException(label + ": multipliers required");
        }
        for (Map.Entry<String, Double> entry : values.entrySet()) {
            if (!resourceId(entry.getKey())) {
                throw new IllegalArgumentException(label + ": invalid id " + entry.getKey());
            }
            finiteRange(entry.getValue(), 0.0, 100.0, label + ": multiplier");
        }
    }

    private static void validateTags(Set<String> tags, String label) {
        if (tags == null || tags.size() > 64) {
            throw new IllegalArgumentException(label + ": invalid tag list");
        }
        for (String tag : tags) {
            if (tag == null || !TAG.matcher(tag).matches()) {
                throw new IllegalArgumentException(label + ": invalid tag");
            }
        }
    }

    private static boolean resourceId(String value) {
        return value != null && RESOURCE_ID.matcher(value).matches();
    }

    private static void finiteRange(Double value, double min, double max, String label) {
        if (value == null || !Double.isFinite(value) || value < min || value > max) {
            throw new IllegalArgumentException(label + " must be finite and in [" + min
                    + ", " + max + "]");
        }
    }
}
