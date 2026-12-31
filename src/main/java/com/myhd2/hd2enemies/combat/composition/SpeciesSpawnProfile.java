package com.myhd2.hd2enemies.combat.composition;

import java.util.Set;

/** Immutable spawn-cost and eligibility data for one registered species. */
public record SpeciesSpawnProfile(
        String speciesId,
        int spawnCost,
        double compositionWeight,
        int minDifficulty,
        int maxDifficulty,
        int minPerGroup,
        int maxPerGroup,
        SpawnRole role,
        Set<String> tags) {

    public SpeciesSpawnProfile {
        tags = tags == null ? Set.of() : Set.copyOf(tags);
    }
}
