package com.myhd2.hd2enemies.combat.composition;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Deterministic, bounded, side-effect-free planner. It never reads a world or spawns entities. */
public final class CompositionPlanner {
    private CompositionPlanner() {
    }

    public static CompositionPlan plan(CompositionSnapshot snapshot, int difficultyId,
                                       String encounterId, int baseBudget, long seed) {
        if (snapshot == null) {
            throw new IllegalArgumentException("composition snapshot is not loaded");
        }
        if (difficultyId < 1 || difficultyId > 10) {
            throw new IllegalArgumentException("difficulty must be in 1..10");
        }
        if (baseBudget < 0 || baseBudget > CompositionSnapshotValidator.MAX_BUDGET) {
            throw new IllegalArgumentException("base budget must be in 0.."
                    + CompositionSnapshotValidator.MAX_BUDGET);
        }
        DifficultyProfile difficulty = snapshot.difficulty(difficultyId);
        EncounterProfile encounter = snapshot.encounter(encounterId);
        if (difficulty == null) {
            throw new IllegalArgumentException("unknown difficulty " + difficultyId);
        }
        if (encounter == null) {
            throw new IllegalArgumentException("unknown encounter profile '" + encounterId + "'");
        }

        double multiplier = difficulty.budgetMultiplier() * encounter.budgetMultiplier()
                * difficulty.encounterMultipliers().getOrDefault(encounterId, 1.0D);
        int effectiveBudget = (int) Math.max(difficulty.minBudget(),
                Math.min(difficulty.maxBudget(), Math.floor(baseBudget * multiplier)));
        int entityCap = Math.min(difficulty.maxEntitiesPerGroup(), encounter.maxEntities());
        entityCap = Math.min(entityCap, CompositionSnapshotValidator.MAX_ENTITIES_PER_GROUP);
        int heavyCap = Math.min(difficulty.maxHeavyPerGroup(), entityCap);
        // ANDed with heavyCap, never instead of it: a super-heavy is a heavy too, so this can
        // only tighten the budget it is spent from. See DifficultyProfile.maxSuperHeavyPerGroup.
        int superHeavyCap = Math.min(difficulty.maxSuperHeavyPerGroup(), heavyCap);

        List<SpeciesSpawnProfile> eligible = snapshot.species().stream()
                .filter(s -> allowedByProfiles(s, difficulty, encounter))
                .filter(s -> effectiveWeight(s, difficulty, encounter) > 0.0D)
                .sorted(java.util.Comparator.comparing(SpeciesSpawnProfile::speciesId))
                .toList();
        java.util.Set<String> eligibleIds = eligible.stream()
                .map(SpeciesSpawnProfile::speciesId)
                .collect(java.util.stream.Collectors.toSet());

        int[] counts = new int[eligible.size()];
        int spent = 0;
        int heavy = 0;
        int superHeavy = 0;
        int total = 0;
        int attempts = 0;
        LinkedHashSet<String> warnings = new LinkedHashSet<>();
        SplitMix64 random = new SplitMix64(seed);

        for (SpeciesSpawnProfile species : snapshot.species()) {
            if (species.minPerGroup() > 0 && !eligibleIds.contains(species.speciesId())) {
                warnings.add("minimum not met for " + species.speciesId()
                        + " (species is not eligible in this profile)");
            }
        }

        // Honour minima in stable species-id order. If constraints prevent a minimum, keep
        // the plan safe and expose that fact instead of overcommitting budget or caps.
        for (int i = 0; i < eligible.size(); i++) {
            SpeciesSpawnProfile species = eligible.get(i);
            while (counts[i] < species.minPerGroup()) {
                if (!fits(species, counts[i], total, heavy, superHeavy, spent,
                        effectiveBudget, entityCap, heavyCap, superHeavyCap)) {
                    warnings.add("minimum not met for " + species.speciesId());
                    break;
                }
                counts[i]++;
                total++;
                spent += species.spawnCost();
                if (species.role().countsAsHeavy()) {
                    heavy++;
                }
                if (species.role() == SpawnRole.SUPER_HEAVY) {
                    superHeavy++;
                }
                attempts++;
            }
        }

        // Every successful iteration adds one entity. The loop therefore has a hard upper
        // bound of 64 iterations, independent of data size or requested budget.
        for (int iteration = attempts; iteration < entityCap; iteration++) {
            List<Integer> candidates = new ArrayList<>(eligible.size());
            double totalWeight = 0.0D;
            for (int i = 0; i < eligible.size(); i++) {
                SpeciesSpawnProfile species = eligible.get(i);
                if (!fits(species, counts[i], total, heavy, superHeavy, spent,
                        effectiveBudget, entityCap, heavyCap, superHeavyCap)) {
                    continue;
                }
                double weight = effectiveWeight(species, difficulty, encounter);
                if (weight > 0.0D) {
                    candidates.add(i);
                    totalWeight += weight;
                }
            }
            if (candidates.isEmpty() || !(totalWeight > 0.0D)
                    || !Double.isFinite(totalWeight)) {
                break;
            }
            double pick = random.nextDouble() * totalWeight;
            int selected = candidates.get(candidates.size() - 1);
            for (int index : candidates) {
                pick -= effectiveWeight(eligible.get(index), difficulty, encounter);
                if (pick < 0.0D) {
                    selected = index;
                    break;
                }
            }
            SpeciesSpawnProfile species = eligible.get(selected);
            counts[selected]++;
            total++;
            spent += species.spawnCost();
            if (species.role().countsAsHeavy()) {
                heavy++;
            }
            if (species.role() == SpawnRole.SUPER_HEAVY) {
                superHeavy++;
            }
            attempts++;
        }

        int remaining = effectiveBudget - spent;
        if (total < encounter.minEntities()) {
            warnings.add("encounter minimum entity count not met");
        }
        if (eligible.isEmpty()) {
            warnings.add("no eligible species with positive weight");
        } else if (total == 0 && effectiveBudget == 0) {
            warnings.add("effective budget is zero");
        }

        List<CompositionPlan.Entry> entries = new ArrayList<>();
        for (int i = 0; i < eligible.size(); i++) {
            if (counts[i] > 0) {
                SpeciesSpawnProfile species = eligible.get(i);
                entries.add(new CompositionPlan.Entry(species.speciesId(), counts[i],
                        species.spawnCost(), species.role()));
            }
        }
        return new CompositionPlan(difficultyId, encounterId, seed, baseBudget,
                effectiveBudget, spent, remaining, heavy, attempts, entries,
                List.copyOf(warnings));
    }

    private static boolean allowedByProfiles(SpeciesSpawnProfile species,
                                             DifficultyProfile difficulty,
                                             EncounterProfile encounter) {
        if (species.minDifficulty() > difficulty.id()
                || (species.maxDifficulty() != -1 && species.maxDifficulty() < difficulty.id())
                || !difficulty.allowedRoles().contains(species.role())) {
            return false;
        }
        if (!species.tags().containsAll(encounter.requiredTags())) {
            return false;
        }
        for (String tag : encounter.forbiddenTags()) {
            if (species.tags().contains(tag)) {
                return false;
            }
        }
        return true;
    }

    private static double effectiveWeight(SpeciesSpawnProfile species,
                                          DifficultyProfile difficulty,
                                          EncounterProfile encounter) {
        return species.compositionWeight()
                * difficulty.roleWeightMultipliers().getOrDefault(species.role(), 1.0D)
                * encounter.roleWeightMultipliers().getOrDefault(species.role(), 1.0D)
                * encounter.speciesWeightMultipliers().getOrDefault(species.speciesId(), 1.0D);
    }

    private static boolean fits(SpeciesSpawnProfile species, int speciesCount, int total,
                                int heavy, int superHeavy, int spent, int budget,
                                int entityCap, int heavyCap, int superHeavyCap) {
        int speciesCap = species.maxPerGroup() == 0
                ? CompositionSnapshotValidator.MAX_ENTITIES_PER_GROUP : species.maxPerGroup();
        return speciesCount < speciesCap
                && total < entityCap
                && spent <= budget - species.spawnCost()
                && (!species.role().countsAsHeavy() || heavy < heavyCap)
                // A super-heavy is also a heavy, so BOTH caps must allow it. This one is
                // what stops a 2-heavy difficulty from fielding two Bile Titans.
                && (species.role() != SpawnRole.SUPER_HEAVY || superHeavy < superHeavyCap);
    }

    /** SplitMix64 has fixed, explicit arithmetic so a seed is stable across JDK RNG changes. */
    private static final class SplitMix64 {
        private long state;

        private SplitMix64(long seed) {
            state = seed;
        }

        private long nextLong() {
            long z = (state += 0x9E3779B97F4A7C15L);
            z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
            z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
            return z ^ (z >>> 31);
        }

        private double nextDouble() {
            return (nextLong() >>> 11) * 0x1.0p-53;
        }
    }
}
