package com.myhd2.hd2enemies.combat.composition;

import java.util.Map;
import java.util.Set;

/** Immutable per-difficulty threat and role constraints. */
public record DifficultyProfile(
        int id,
        double budgetMultiplier,
        int minBudget,
        int maxBudget,
        int maxEntitiesPerGroup,
        int maxHeavyPerGroup,
        /**
         * Cap on SUPER_HEAVY units per group.
         *
         * <p><b>Why this exists next to {@code maxHeavyPerGroup}.</b> {@link SpawnRole#countsAsHeavy()}
         * returns true for both HEAVY and SUPER_HEAVY, so before this field a super-heavy was
         * already capped - by the heavy budget. That is the wrong budget to spend it from: a
         * group with a 2-heavy cap could field two Behemoths, or one Behemoth and one Bile Titan,
         * or two Bile Titans, and nothing in the data could say "heavy, yes; super-heavy, at most
         * one". The work order (section 34) asks for exactly that distinction, and this is the
         * smallest extension that expresses it.
         *
         * <p>A super-heavy still counts against {@code maxHeavyPerGroup} as well - the two are
         * ANDed, not alternatives - so this can only ever tighten the cap, never loosen it.
         */
        int maxSuperHeavyPerGroup,
        Set<SpawnRole> allowedRoles,
        Map<SpawnRole, Double> roleWeightMultipliers,
        Map<String, Double> encounterMultipliers) {

    public DifficultyProfile {
        allowedRoles = allowedRoles == null ? Set.of() : Set.copyOf(allowedRoles);
        roleWeightMultipliers = roleWeightMultipliers == null
                ? Map.of() : Map.copyOf(roleWeightMultipliers);
        encounterMultipliers = encounterMultipliers == null
                ? Map.of() : Map.copyOf(encounterMultipliers);
    }
}
