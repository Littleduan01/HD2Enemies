package com.myhd2.hd2enemies.combat.composition;

import java.util.Map;
import java.util.Set;

/** Immutable encounter-specific limits and weighting. */
public record EncounterProfile(
        String id,
        double budgetMultiplier,
        int minEntities,
        int maxEntities,
        Map<SpawnRole, Double> roleWeightMultipliers,
        Map<String, Double> speciesWeightMultipliers,
        Set<String> requiredTags,
        Set<String> forbiddenTags) {

    public EncounterProfile {
        roleWeightMultipliers = roleWeightMultipliers == null
                ? Map.of() : Map.copyOf(roleWeightMultipliers);
        speciesWeightMultipliers = speciesWeightMultipliers == null
                ? Map.of() : Map.copyOf(speciesWeightMultipliers);
        requiredTags = requiredTags == null ? Set.of() : Set.copyOf(requiredTags);
        forbiddenTags = forbiddenTags == null ? Set.of() : Set.copyOf(forbiddenTags);
    }
}
