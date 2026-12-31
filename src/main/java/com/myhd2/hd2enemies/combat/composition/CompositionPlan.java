package com.myhd2.hd2enemies.combat.composition;

import java.util.List;

/** Side-effect-free result of one bounded composition request. */
public record CompositionPlan(
        int difficulty,
        String encounterProfile,
        long seed,
        int requestedBudget,
        int effectiveBudget,
        int spentBudget,
        int remainingBudget,
        int heavyCount,
        int attempts,
        List<Entry> entries,
        List<String> warnings) {

    public CompositionPlan {
        entries = List.copyOf(entries);
        warnings = List.copyOf(warnings);
    }

    public int entityCount() {
        return entries.stream().mapToInt(Entry::count).sum();
    }

    public record Entry(String speciesId, int count, int spawnCost, SpawnRole role) {
    }
}
