package com.myhd2.hd2enemies.combat.director;

import java.util.List;

/**
 * Immutable runtime combat tuning (task sections 80-83).
 * <p>
 * Loaded once on startup / resource reload from
 * {@code data/hd2enemies/combat/terminid_combat.json} and then read from memory.
 * Nothing in the AI path ever touches the file, and no value is hardcoded at a
 * call site - everything tunable lives here so difficulty can override it later.
 *
 * @param strategicTickInterval        ticks between director strategy passes
 * @param groupDecisionInterval        ticks between decisions for one group
 * @param targetRefreshInterval        ticks between target validity refreshes
 * @param detectionInterval            base ticks between detection scans per group
 * @param detectionRange               normal sight range in blocks
 * @param closeDetectionRange          range inside which line of sight is ignored
 * @param suspiciousTicks              how long SUSPICIOUS is confirmed before committing
 * @param searchTicks                  how long SEARCHING lasts before giving up
 * @param combatLeash                  max distance from patrol centre while engaged
 * @param patrolRadius                 patrol wander radius around the centre
 * @param defaultGroupSize             members per group when spawning by command
 * @param maxActiveTerminids           cap on live terminids per mission
 * @param maxActiveGroups              cap on live groups per mission
 * @param maxReinforcementTerminids    extra cap for breach-spawned terminids
 * @param globalReinforcementCooldownTicks mission-wide gap between successful calls
 * @param maxCallAttempts              callers allowed per encounter before giving up
 * @param breachMinDistance            closest a breach may appear to the caller
 * @param breachMaxDistance            furthest a breach may appear from the caller
 * @param breachWarnTicks              warning (particles) duration before wave 1
 * @param waveDelayTicks               gap between reinforcement waves
 * @param waveSizes                    members per wave, in order
 * @param reinforcementComposition     species mix for breach waves. <b>Empty means
 *                                     "all Warrior"</b>, which is the pre-existing
 *                                     behaviour - a mixed wave is opt-in, declared in
 *                                     the combat JSON, never a surprise
 * @param spawnProtectionTicks         time a freshly breached Warrior cannot attack
 * @param nearbyAlertRadius            range for one-shot alert propagation; 0 disables
 * @param ricochetSpeedRetention       fraction of a round's speed left after it bounces off
 *                                     armour. A ricochet that keeps all its speed reads as a
 *                                     bug (the round never lost energy); too little and the
 *                                     bounce dies at the creature's feet. 0 disables ricochet
 *                                     entirely - the round is simply spent, as before
 * @param ricochetDamageRetention      multiplier on everything a bounced round deals, so a
 *                                     ricochet is a threat but not a free second full shot
 * @param maxRicochetsPerRound         how many times one round may bounce. 1 is the HD2
 *                                     behaviour (a round pings once and is done); higher
 *                                     values turn armour into a pinball table
 * @param ricochetTraceBlocks          how far the ricochet streak is drawn, in blocks.
 *                                     <b>0 disables the streak</b> but keeps the impact burst.
 *                                     The streak is cut short by anything in the way, so it
 *                                     can never show more than the player can already see
 * @param encounters                   automatic-encounter tuning: patrol
 *                                     scheduler cadence and geometry, recycle policy, and the
 *                                     planner threat budget per encounter type. Added as ONE
 *                                     component rather than sixteen more, so the combat numbers
 *                                     and the encounter numbers stay tellable apart at a
 *                                     glance. See {@code EncounterConfig}
 */
public record CombatConfig(
        int strategicTickInterval,
        int groupDecisionInterval,
        int targetRefreshInterval,
        int detectionInterval,
        double detectionRange,
        double closeDetectionRange,
        int suspiciousTicks,
        int searchTicks,
        double combatLeash,
        double patrolRadius,
        int defaultGroupSize,
        int maxActiveTerminids,
        int maxActiveGroups,
        int maxReinforcementTerminids,
        int globalReinforcementCooldownTicks,
        int maxCallAttempts,
        double breachMinDistance,
        double breachMaxDistance,
        int breachWarnTicks,
        int waveDelayTicks,
        List<Integer> waveSizes,
        List<CompositionEntry> reinforcementComposition,
        int spawnProtectionTicks,
        double nearbyAlertRadius,
        double ricochetSpeedRetention,
        double ricochetDamageRetention,
        int maxRicochetsPerRound,
        double ricochetTraceBlocks,
        com.myhd2.hd2enemies.combat.encounter.EncounterConfig encounters) {

    /** POC values (task section 38) - all overridable from JSON. */
    public static final CombatConfig DEFAULT = new CombatConfig(
            10,     // strategicTickInterval
            10,     // groupDecisionInterval
            5,      // targetRefreshInterval
            8,      // detectionInterval
            20.0D,  // detectionRange
            4.0D,   // closeDetectionRange
            30,     // suspiciousTicks (1.5s)
            160,    // searchTicks (8s)
            80.0D,  // combatLeash
            18.0D,  // patrolRadius
            4,      // defaultGroupSize
            // D10 upper bound for one generated map: 3 guards x 20 + 2 patrols x 12
            // and one reserved breach x 28. The safety cap is shared by the whole mission.
            112,    // maxActiveTerminids
            10,     // maxActiveGroups
            48,     // maxReinforcementTerminids
            3600,   // globalReinforcementCooldownTicks (3 minutes)
            2,      // maxCallAttempts
            6.0D,   // breachMinDistance
            12.0D,  // breachMaxDistance
            60,     // breachWarnTicks (3s)
            40,     // waveDelayTicks (2s)
            List.of(2, 2, 2, 2),
            List.of(),  // reinforcementComposition - empty = all Warrior
            12,     // spawnProtectionTicks (0.6s)
            0.0D,   // nearbyAlertRadius disabled in v1 (task section 96)
            0.45D,  // ricochetSpeedRetention - a bounce costs most of the round's energy
            0.55F,  // ricochetDamageRetention
            1,      // maxRicochetsPerRound - HD2 pings once, it is not a pinball
            10.0D,  // ricochetTraceBlocks
            com.myhd2.hd2enemies.combat.encounter.EncounterConfig.DEFAULT);

    /**
     * One species' share of a mixed reinforcement wave.
     *
     * @param speciesId a registered species id
     * @param weight    relative share; a wave is apportioned across the entries by weight
     */
    public record CompositionEntry(net.minecraft.resources.ResourceLocation speciesId,
                                   double weight) {
    }

    public CombatConfig {
        waveSizes = List.copyOf(waveSizes);
        reinforcementComposition = List.copyOf(reinforcementComposition);
    }

    /** True when breach waves should be composed of several species. */
    public boolean mixedReinforcement() {
        return !reinforcementComposition.isEmpty();
    }

    /**
     * Splits a wave of {@code count} members across the declared species.
     * <p>
     * Largest-remainder apportionment, so the parts always add up to {@code count}
     * exactly - a wave that silently spawns one fewer than the budget reserved for it
     * would leak reservation for the rest of the mission.
     * <p>
     * Returns null when no mix is declared, which tells the caller to take the original
     * single-species path.
     */
    public List<com.myhd2.hd2enemies.combat.director.TerminidCombatDirector.SpawnEntry>
            compositionForWave(int count) {
        if (!mixedReinforcement() || count <= 0) {
            return null;
        }
        double total = 0.0D;
        for (CompositionEntry e : reinforcementComposition) {
            total += Math.max(0.0D, e.weight());
        }
        if (total <= 0.0D) {
            return null;
        }
        java.util.List<com.myhd2.hd2enemies.combat.director.TerminidCombatDirector.SpawnEntry>
                out = new java.util.ArrayList<>();
        int assigned = 0;
        double[] exact = new double[reinforcementComposition.size()];
        for (int i = 0; i < reinforcementComposition.size(); i++) {
            CompositionEntry e = reinforcementComposition.get(i);
            exact[i] = count * Math.max(0.0D, e.weight()) / total;
            int base = (int) Math.floor(exact[i]);
            assigned += base;
        }
        // hand out the remaining slots to the largest fractional parts
        int remaining = count - assigned;
        boolean[] taken = new boolean[exact.length];
        while (remaining > 0) {
            int best = -1;
            for (int i = 0; i < exact.length; i++) {
                if (taken[i]) {
                    continue;
                }
                if (best < 0 || (exact[i] - Math.floor(exact[i]))
                        > (exact[best] - Math.floor(exact[best]))) {
                    best = i;
                }
            }
            if (best < 0) {
                break;
            }
            taken[best] = true;
            exact[best] += 1.0D;
            remaining--;
        }
        for (int i = 0; i < reinforcementComposition.size(); i++) {
            int n = (int) Math.floor(exact[i]);
            if (n > 0) {
                out.add(new com.myhd2.hd2enemies.combat.director.TerminidCombatDirector
                        .SpawnEntry(reinforcementComposition.get(i).speciesId(), n));
            }
        }
        return out.isEmpty() ? null : out;
    }

    /** Total terminids a single successful call may introduce. */
    public int reinforcementWaveTotal() {
        int total = 0;
        for (int n : waveSizes) {
            total += Math.max(0, n);
        }
        return total;
    }

    public boolean alertPropagationEnabled() {
        return nearbyAlertRadius > 0.0D;
    }
}
