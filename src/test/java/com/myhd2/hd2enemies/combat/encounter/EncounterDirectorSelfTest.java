package com.myhd2.hd2enemies.combat.encounter;

import com.myhd2.hd2enemies.combat.composition.CompositionPlan;
import com.myhd2.hd2enemies.combat.composition.CompositionPlanner;
import com.myhd2.hd2enemies.combat.composition.CompositionSnapshot;
import com.myhd2.hd2enemies.combat.composition.CompositionSnapshotValidator;
import com.myhd2.hd2enemies.combat.composition.DifficultyProfile;
import com.myhd2.hd2enemies.combat.composition.EncounterProfile;
import com.myhd2.hd2enemies.combat.composition.SpawnRole;
import com.myhd2.hd2enemies.combat.composition.SpeciesSpawnProfile;
import com.myhd2.hd2enemies.combat.director.SpawnBudget;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * JDK-only deterministic checks for the encounter director core, run by
 * {@code tools/sim_encounter.py}.
 *
 * <p>The point of this file is that it compiles and runs the <b>production</b> classes - not a
 * re-implementation of them. Every rule that decides "how many patrols", "which group gets
 * recycled", "how a plan becomes waves" and "how an encounter seed is built" lives in the pure
 * JDK subset precisely so that it can be exercised here without a game.
 */
public final class EncounterDirectorSelfTest {

    private EncounterDirectorSelfTest() {
    }

    public static void main(String[] args) {
        if (args.length > 0 && "golden".equals(args[0])) {
            printGoldenSeeds();
            return;
        }
        seedIsStableAndSensitive();
        seedGoldenValuesAreLocked();
        seedIgnoresSubBlockJitter();
        missionSeedFromIdIsStable();
        contextPocMarkingIsExplicit();
        densityRulesAreExplainable();
        patrolRespawnGateHasNoTreadmill();
        patrolSpawnLadderFitsSmallArenas();
        recyclePolicyIsNarrow();
        wavePartitionSumsExactly();
        wavePartitionIsDeterministic();
        wavePartitionRespectsHardCap();
        extendedBreachKeepsFirstWaveAndBudget();
        wavePlanIsFrozenAndAuditable();
        placementAccountingDerivesRefund();
        reservationNeverDoubleReleases();
        runtimeBudgetSurvivesAWholeMission();
        runtimeBudgetExplainsItsRefusals();
        encounterConfigRejectsBadValues();
        metricsAccumulateWithoutHistory();
        splitMixIsNotJavaUtilRandom();
        System.out.println("ENCOUNTER SELF-TEST PASS: seed, density, recycle, wave partition, "
                + "extended breach timing and capacity, accounting, config validation, metrics");
    }

    // ------------------------------------------------------------------ seed

    private static void seedIsStableAndSensitive() {
        long mission = EncounterSeed.fromMissionId(
                UUID.nameUUIDFromBytes("mission_alpha".getBytes(StandardCharsets.UTF_8)));
        long a = EncounterSeed.of(mission, 3L, EncounterType.PATROL, 100.0D, -40.0D);
        long b = EncounterSeed.of(mission, 3L, EncounterType.PATROL, 100.0D, -40.0D);
        check(a == b, "identical inputs must produce an identical encounter seed");

        check(a != EncounterSeed.of(mission, 4L, EncounterType.PATROL, 100.0D, -40.0D),
                "a different encounter serial must change the seed");
        check(a != EncounterSeed.of(mission, 3L, EncounterType.BREACH, 100.0D, -40.0D),
                "a different encounter type must change the seed");
        check(a != EncounterSeed.of(mission, 3L, EncounterType.PATROL, 101.0D, -40.0D),
                "a different anchor must change the seed");
        check(a != EncounterSeed.of(mission + 1L, 3L, EncounterType.PATROL, 100.0D, -40.0D),
                "a different mission seed must change the seed");
    }

    /**
     * The seed stream must never drift. These constants were produced by the implementation and
     * are asserted from then on: if a refactor changes the arithmetic, every recorded encounter
     * in a bug report stops reproducing, and this is the only place that would notice.
     */
    private static void seedGoldenValuesAreLocked() {
        long mission = 0x0123456789ABCDEFL;
        check(EncounterSeed.mix64(0L) == 0xE220A8397B1DCDAFL,
                "mix64(0) golden value drifted");
        check(EncounterSeed.mix64(1L) == 0x910A2DEC89025CC1L,
                "mix64(1) golden value drifted");
        check(EncounterSeed.of(mission, 0L, EncounterType.PATROL, 0.0D, 0.0D)
                        == 0xEEE78BAE4CB7A1A3L,
                "encounter seed golden value drifted (patrol, serial 0)");
        check(EncounterSeed.of(mission, 7L, EncounterType.BREACH, 128.0D, -256.0D)
                        == 0x250EA3DDC56F3DD9L,
                "encounter seed golden value drifted (breach, serial 7)");
        check(EncounterSeed.fromMissionId(
                        UUID.nameUUIDFromBytes("hd2enemies:golden".getBytes(StandardCharsets.UTF_8)))
                        == 0x46566C76508F1076L,
                "mission seed golden value drifted");
    }

    private static void seedIgnoresSubBlockJitter() {
        long mission = 4242L;
        long at100 = EncounterSeed.of(mission, 1L, EncounterType.PATROL, 100.0D, 64.0D);
        long at100_9 = EncounterSeed.of(mission, 1L, EncounterType.PATROL, 100.9D, 64.99D);
        long at101 = EncounterSeed.of(mission, 1L, EncounterType.PATROL, 101.0D, 64.0D);
        check(at100 == at100_9,
                "sub-block anchor jitter must not change the seed, or a logged seed is "
                        + "not reproducible from a coordinate");
        check(at100 != at101, "crossing a block boundary must change the seed");
        check(EncounterSeed.of(mission, 1L, EncounterType.PATROL, Double.NaN, Double.NaN)
                        == EncounterSeed.of(mission, 1L, EncounterType.PATROL, 0.0D, 0.0D),
                "non-finite anchors must collapse deterministically, never produce NaN");
    }

    private static void missionSeedFromIdIsStable() {
        UUID first = UUID.nameUUIDFromBytes("mission_one".getBytes(StandardCharsets.UTF_8));
        UUID same = UUID.nameUUIDFromBytes("mission_one".getBytes(StandardCharsets.UTF_8));
        UUID other = UUID.nameUUIDFromBytes("mission_two".getBytes(StandardCharsets.UTF_8));
        check(EncounterSeed.fromMissionId(first) == EncounterSeed.fromMissionId(same),
                "the same mission must always derive the same mission seed");
        check(EncounterSeed.fromMissionId(first) != EncounterSeed.fromMissionId(other),
                "two missions must not share a mission seed");
        check(EncounterSeed.fromMissionId(null) == EncounterSeed.NO_MISSION_SEED,
                "a missing mission id must use the documented constant");
    }

    private static void contextPocMarkingIsExplicit() {
        UUID id = UUID.nameUUIDFromBytes("mission_ctx".getBytes(StandardCharsets.UTF_8));
        MissionCombatContext fallback = MissionCombatContext.poc(id, 99);
        check(fallback.pocFallback(), "a derived context must be marked POC");
        check(fallback.difficulty() == MissionCombatContext.MAX_DIFFICULTY,
                "an out-of-range fallback difficulty must clamp, not throw");
        check(!MissionCombatContext.poc(id, 5).withoutPocFallback().pocFallback(),
                "a mission-supplied context must be able to clear the POC mark");

        boolean rejected = false;
        try {
            new MissionCombatContext(id, 0, 1L, false);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "difficulty 0 must be rejected when supplied explicitly");

        rejected = false;
        try {
            new MissionCombatContext(null, 5, 1L, false);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "a null mission id must be rejected");
    }

    // ------------------------------------------------------------------ density

    private static void densityRulesAreExplainable() {
        check(PatrolDensity.desired(new PatrolDensity.Demand(1, 1, 0, 30, 4, 2)) == 1,
                "D1 with one player wants one patrol");
        check(PatrolDensity.desired(new PatrolDensity.Demand(8, 1, 0, 30, 4, 2)) == 2,
                "D8 with one player is capped by maxPatrolGroups");
        check(PatrolDensity.desired(new PatrolDensity.Demand(10, 8, 0, 64, 4, 8)) == 4,
                "party size must raise the desired count when the cap allows it");
        check(PatrolDensity.desired(new PatrolDensity.Demand(10, 0, 0, 64, 4, 8)) == 0,
                "a mission with no players must want no patrols");
        check(PatrolDensity.desired(new PatrolDensity.Demand(10, 4, 61, 64, 4, 8)) == 0,
                "runtime headroom must clamp the desired count to what the budget can hold");
        check(PatrolDensity.desired(new PatrolDensity.Demand(10, 4, 0, 64, 4, 0)) == 0,
                "maxPatrolGroups 0 must disable automatic patrols entirely");
        check(PatrolDensity.desired(new PatrolDensity.Demand(5, 2, 100, 30, 4, 4)) == 0,
                "a full runtime budget must stop new patrols rather than oversubscribe");
        check(PatrolDensity.missing(new PatrolDensity.Demand(5, 1, 0, 30, 4, 4), 3) == 0,
                "missing() must never report a negative demand");
        check(PatrolDensity.missing(new PatrolDensity.Demand(5, 1, 0, 30, 4, 4), 1) == 1,
                "one existing patrol with a demand of two needs one more");
    }

    // ------------------------------------------------------------------ recycle

    // ------------------------------------------------------------------ respawn gate

    /**
     * The patrol respawn gate (2026-10-03 live feedback: wiped groups were replaced in 3 s).
     *
     * <p>Three lines of arithmetic, which is exactly why it is asserted: "cooldown 0 disables the
     * gate", the {@code NEVER} sentinel and saturated addition are all easy to get wrong, and a
     * wrong answer here has no symptom other than "patrols feel off".
     */
    private static void patrolRespawnGateHasNoTreadmill() {
        check(PatrolRespawnGate.afterLoss(1000L, 0) == PatrolRespawnGate.NEVER,
                "a zero cooldown must disable the gate, not block until tick 1000");
        check(PatrolRespawnGate.afterLoss(1000L, -5) == PatrolRespawnGate.NEVER,
                "a negative cooldown must disable the gate");
        check(PatrolRespawnGate.allows(1000L, PatrolRespawnGate.NEVER),
                "NEVER must mean 'never blocked', including at tick 1000");
        check(PatrolRespawnGate.allows(0L, PatrolRespawnGate.NEVER),
                "NEVER must not overflow into a block at tick 0");

        long until = PatrolRespawnGate.afterLoss(1000L, 900);
        check(until == 1900L, "the gate must open exactly cooldown ticks after the loss");
        check(!PatrolRespawnGate.allows(1000L, until), "spawning must be blocked at the loss tick");
        check(!PatrolRespawnGate.allows(1899L, until), "one tick early is still blocked");
        check(PatrolRespawnGate.allows(1900L, until), "the gate must open on the boundary tick");
        check(PatrolRespawnGate.allows(5000L, until), "the gate must stay open afterwards");
        check(PatrolRespawnGate.remaining(1000L, until) == 900L, "remaining must count down");
        check(PatrolRespawnGate.remaining(1900L, until) == 0L,
                "remaining must clamp at zero, never go negative");

        long saturated = PatrolRespawnGate.afterLoss(Long.MAX_VALUE - 10L, 900);
        check(saturated == Long.MAX_VALUE,
                "saturated addition must not wrap into a past tick (which would read as 'open')");
        check(!PatrolRespawnGate.allows(Long.MAX_VALUE - 10L, saturated),
                "a saturated gate must still be blocking");
    }

    // ------------------------------------------------------------------ spawn ladder

    /**
     * The distance ladder added after the 2026-10-02 live test.
     *
     * <p>The test arena is a platform a few blocks across in a void world, and the configured
     * 24..56 annulus simply has no ground on it - so automatic patrols never spawned and the log
     * filled with failures. These assertions pin the two properties that fix it: <b>the
     * configured band is tried first and unchanged</b>, and <b>the fallbacks always reach
     * somewhere a small arena can actually provide, without ever going below the floor.</b>
     */
    private static void patrolSpawnLadderFitsSmallArenas() {
        List<PatrolSpawnGeometry.Band> rings = PatrolSpawnGeometry.rings(24.0D, 56.0D);
        check(rings.size() == PatrolSpawnGeometry.RING_COUNT,
                "24..56 must produce the full ladder");
        check(rings.get(0).isConfigured()
                        && rings.get(0).min() == 24.0D && rings.get(0).max() == 56.0D,
                "ring 0 must be the configured annulus, verbatim - in real terrain nothing "
                        + "about the chosen distance may change");
        for (PatrolSpawnGeometry.Band band : rings) {
            check(band.max() > band.min(),
                    "every band must be non-empty (ring " + band.ring() + ")");
        }
        for (int i = 1; i < rings.size(); i++) {
            check(rings.get(i).max() <= rings.get(i - 1).min() + 1.0E-9D,
                    "each fallback ring must be strictly closer than the previous one");
            check(rings.get(i).min() >= PatrolSpawnGeometry.ABSOLUTE_MIN_DISTANCE - 1.0E-9D,
                    "no band may place a patrol closer than the hard floor");
        }
        // The concrete case that failed: the 33x33 test platform has ground out to 16 blocks
        // along an axis. The first fallback band must be reachable there.
        check(rings.get(1).max() <= 24.0D && rings.get(1).min() <= 16.0D,
                "the first fallback band must be placeable on a 33x33 platform");
        check(rings.get(0).contains(24.0D) && rings.get(0).contains(56.0D)
                        && !rings.get(0).contains(23.9D),
                "band containment must be inclusive at both edges");

        // A small configured minimum must not produce a degenerate or below-floor band.
        List<PatrolSpawnGeometry.Band> tiny = PatrolSpawnGeometry.rings(7.0D, 12.0D);
        check(!tiny.isEmpty(), "a small annulus must still yield at least the configured band");
        for (PatrolSpawnGeometry.Band band : tiny) {
            check(band.max() > band.min(), "tiny arena: band must be non-empty");
            check(band.min() >= PatrolSpawnGeometry.ABSOLUTE_MIN_DISTANCE - 1.0E-9D,
                    "tiny arena: floor must still hold");
        }

        boolean rejected = false;
        try {
            PatrolSpawnGeometry.rings(56.0D, 24.0D);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "a reversed annulus must be rejected, not silently reordered");
    }

    /**
     * The recycle policy, narrowed to exactly the cases it may fire on.
     *
     * <p>The {@code manuallySpawned} flag is the newest input (2026-10-03): once the director's
     * own creatures became persistent, the sweep had to cover every group it owns, which made
     * "the operator asked for this one" a case that needed its own exemption.
     */
    private static void recyclePolicyIsNarrow() {
        PatrolRecyclePolicy.Input idle = new PatrolRecyclePolicy.Input(
                false, false, false, false, 400.0D, 5000L, 112.0D, 1200);
        check(PatrolRecyclePolicy.evaluate(idle).recycle(),
                "an idle patrol far away past the grace period must be recyclable");
        check(PatrolRecyclePolicy.REASON_OUT_OF_RANGE
                        .equals(PatrolRecyclePolicy.evaluate(idle).reason()),
                "the recycle reason must name the rule that fired");

        check(!PatrolRecyclePolicy.evaluate(new PatrolRecyclePolicy.Input(
                        true, false, false, false, 400.0D, 5000L, 112.0D, 1200)).recycle(),
                "an engaged group must never be recycled");
        check(!PatrolRecyclePolicy.evaluate(new PatrolRecyclePolicy.Input(
                        false, true, false, false, 400.0D, 5000L, 112.0D, 1200)).recycle(),
                "a group mid-call must never be recycled");
        check(!PatrolRecyclePolicy.evaluate(new PatrolRecyclePolicy.Input(
                        false, false, true, false, 400.0D, 5000L, 112.0D, 1200)).recycle(),
                "a breach's own group must never be recycled while the breach is live");
        check(!PatrolRecyclePolicy.evaluate(new PatrolRecyclePolicy.Input(
                        false, false, false, true, 400.0D, 5000L, 112.0D, 1200)).recycle(),
                "a group an operator spawned by hand must never be swept away");
        check(PatrolRecyclePolicy.REASON_MANUAL.equals(PatrolRecyclePolicy.evaluate(
                        new PatrolRecyclePolicy.Input(false, false, false, true,
                                400.0D, 5000L, 112.0D, 1200)).reason()),
                "the manual exemption must name itself as the reason");
        check(!PatrolRecyclePolicy.evaluate(new PatrolRecyclePolicy.Input(
                        false, false, false, false, 40.0D, 5000L, 112.0D, 1200)).recycle(),
                "a group with a player nearby must never be recycled");
        check(!PatrolRecyclePolicy.evaluate(new PatrolRecyclePolicy.Input(
                        false, false, false, false, 400.0D, 10L, 112.0D, 1200)).recycle(),
                "the grace period must protect a group that only just went out of range");
        check(PatrolRecyclePolicy.evaluate(new PatrolRecyclePolicy.Input(
                        false, false, false, false, -1.0D, 5000L, 112.0D, 1200)).recycle(),
                "an empty mission counts as out of range, so an abandoned mission drains itself");
        check(!PatrolRecyclePolicy.evaluate(new PatrolRecyclePolicy.Input(
                        false, false, false, false, 112.0D, 5000L, 112.0D, 1200)).recycle(),
                "exactly at the despawn distance is still in range");
        // The manual exemption outranks everything: even a group that would otherwise qualify on
        // every other input stays put.
        check(!PatrolRecyclePolicy.evaluate(new PatrolRecyclePolicy.Input(
                        false, false, false, true, -1.0D, 99999L, 112.0D, 0)).recycle(),
                "the manual exemption must hold even when every other rule says recycle");
    }

    // ------------------------------------------------------------------ waves

    private static void wavePartitionSumsExactly() {
        CompositionPlan plan = plan(7, "hd2enemies:breach", 40, 20261002L, mixedSnapshot());
        check(plan.entityCount() > 0, "fixture plan must not be empty");
        for (int waves = 1; waves <= WavePartition.MAX_WAVES; waves++) {
            List<List<CompositionPlan.Entry>> parts = WavePartition.partition(plan, waves,
                    1234L + waves);
            check(parts.size() <= waves, "partition must never exceed the requested wave count");
            check(WavePartition.countEntities(parts) == plan.entityCount(),
                    "partitioned entities must equal the plan's entity count (waves=" + waves + ")");
            check(WavePartition.countCost(parts) == plan.spentBudget(),
                    "partitioned cost must equal the plan's spent budget (waves=" + waves + ")");
            for (CompositionPlan.Entry entry : plan.entries()) {
                int inWaves = 0;
                for (List<CompositionPlan.Entry> wave : parts) {
                    for (CompositionPlan.Entry row : wave) {
                        if (row.speciesId().equals(entry.speciesId())) {
                            inWaves += row.count();
                        }
                    }
                }
                check(inWaves == entry.count(),
                        "species " + entry.speciesId() + " must appear exactly as often as "
                                + "the plan says, in every wave split");
            }
        }
        check(WavePartition.partition(plan, 0, 5L).size() == 1,
                "a wave count of zero must still produce one wave, never lose the plan");
    }

    private static void wavePartitionIsDeterministic() {
        CompositionPlan plan = plan(9, "hd2enemies:breach", 64, 77L, mixedSnapshot());
        List<List<CompositionPlan.Entry>> first = WavePartition.partition(plan, 4, 99L);
        List<List<CompositionPlan.Entry>> second = WavePartition.partition(plan, 4, 99L);
        check(first.equals(second), "the same plan and seed must partition identically");
        List<List<CompositionPlan.Entry>> other = WavePartition.partition(plan, 4, 100L);
        check(!first.equals(other), "a different seed must be able to change the partition");
        check(WavePartition.countEntities(other) == plan.entityCount(),
                "a different seed must still partition every entity exactly once");
    }

    private static void wavePartitionRespectsHardCap() {
        CompositionPlan plan = plan(10, "hd2enemies:breach", 512, 5L, mixedSnapshot());
        List<List<CompositionPlan.Entry>> parts = WavePartition.partition(plan, 999, 5L);
        check(parts.size() <= WavePartition.MAX_WAVES,
                "an absurd wave count must clamp to the hard cap");
        check(WavePartition.waveCountFor(0, 4, 4) == 0, "an empty plan needs no waves");
        check(WavePartition.waveCountFor(3, 4, 4) == 1, "3 entities at 4 per wave is one wave");
        check(WavePartition.waveCountFor(9, 4, 4) == 3, "9 entities at 4 per wave is three waves");
        check(WavePartition.waveCountFor(400, 4, 4) == 4, "wave count must clamp to maxWaves");
        check(WavePartition.waveCountFor(2, 4, 99) == 1,
                "wave count must never exceed the entity count");
    }

    private static void extendedBreachKeepsFirstWaveAndBudget() {
        int[] oldCounts = {2, 2, 3, 3, 4, 4, 4, 4, 4, 4};
        int[] newCounts = {4, 4, 5, 6, 7, 8, 8, 8, 8, 8};
        for (int d = 0; d < oldCounts.length; d++) {
            int count = newCounts[d];
            long previous = 0;
            for (int wave = 0; wave < count; wave++) {
                long due = WavePartition.breachDueTick(wave, count, 40);
                check(due > previous, "two waves must never share a tick");
                check(wave > 0 || due == 40, "first spawn after the warning must not move");
                previous = due;
            }
            check(previous == oldCounts[d] * 40 + 1200, "last wave must be exactly 60s later");
        }
        SpawnBudget budget = new SpawnBudget(112, 10, 48);
        for (int count : new int[]{20, 20, 20, 12, 12}) {
            check(budget.tryReserve(count, 1, false), "all three garrisons and both patrols fit");
            budget.commit(count, 1, false);
        }
        check(budget.tryReserve(28, 1, true), "a full D10 breach must fit alongside the guards");
        check(!budget.tryReserve(1, 1, false), "future waves must count against the cap");
        // Wipe the first wave. Only the group remains until later waves arrive.
        budget.commit(4, 1, true);
        for (int i = 0; i < 4; i++) budget.releaseTerminid(true);
        check(budget.activeGroups() == 6 && budget.reservedTerminids() == 24,
                "empty breach must still own its one group and remaining waves");
        budget.commit(24, 0, true);
        check(budget.activeTerminids() == 108 && budget.activeGroups() == 6,
                "later waves join the same group");
        for (int i = 0; i < 24; i++) budget.releaseTerminid(true);
        budget.releaseGroup();
        check(budget.activeTerminids() == 84 && budget.activeGroups() == 5
                        && budget.reinforcementTerminids() == 0 && budget.reservedTerminids() == 0,
                "ending the breach must preserve the garrison and patrol counts");
    }

    private static void wavePlanIsFrozenAndAuditable() {
        CompositionPlan plan = plan(10, "hd2enemies:breach", 200, 31337L, mixedSnapshot());
        EncounterWavePlan wavePlan = EncounterWavePlan.of(EncounterType.BREACH, plan, 4, 4, 31337L);
        check(wavePlan.plannedEntities() == plan.entityCount(),
                "a wave plan must report the composition plan's entity count");
        check(wavePlan.plannedCost() == plan.spentBudget(),
                "a wave plan must report the composition plan's spent budget");
        check(wavePlan.waveCount() <= 4, "a wave plan must respect maxWaves");
        check(wavePlan.describe().contains("encounterSeed=31337"),
                "the audit line must carry the encounter seed");
        check(wavePlan.describe().contains("effectiveBudget="),
                "the audit line must carry the effective budget");
        check(wavePlan.describe().contains("superHeavy="),
                "the audit line must carry the super-heavy count");
        int superHeavy = 0;
        for (CompositionPlan.Entry entry : plan.entries()) {
            if (entry.role() == SpawnRole.SUPER_HEAVY) {
                superHeavy += entry.count();
            }
        }
        check(wavePlan.superHeavyCount() == superHeavy,
                "the wave plan's super-heavy count must match the plan");
    }

    // ------------------------------------------------------------------ accounting

    private static void placementAccountingDerivesRefund() {
        PlacementAccounting full = new PlacementAccounting(24, 96, 24, 96);
        check(full.complete() && full.refundedCost() == 0 && full.placementFailures() == 0,
                "a fully placed encounter refunds nothing and fails nothing");
        PlacementAccounting partial = new PlacementAccounting(24, 96, 21, 84);
        check(partial.refundedCost() == 12,
                "refunded cost must be derived from planned minus placed cost");
        check(partial.placementFailures() == 3,
                "placement failures must be derived from planned minus placed entities");
        check(partial.describe().contains("refundedCost=12")
                        && partial.describe().contains("placementFailures=3"),
                "the accounting line must spell out both derived terms");

        boolean rejected = false;
        try {
            new PlacementAccounting(1, 1, 2, 2);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "placing more than was planned must be rejected, not silently accepted");
    }

    /**
     * The breach reservation life cycle. This is the arithmetic that leaked in the old mixed
     * path, so it is asserted directly rather than inferred from a game log.
     */
    private static void reservationNeverDoubleReleases() {
        // Full success: reserve 24 entities / 1 group, spend four waves of 6, place all 24.
        EncounterReservation full = EncounterReservation.open(24, 96, 1);
        full.noteWaveDispatched(6);
        full.noteGroupSlotResolved();
        full.noteWavePlaced(6, 24);
        for (int wave = 0; wave < 3; wave++) {
            full.noteWaveDispatched(6);
            full.noteWavePlaced(6, 24);
        }
        check(full.remainingEntities() == 0 && full.remainingGroups() == 0,
                "a fully placed encounter must hold nothing back");
        check(full.accounting().complete(), "a fully placed encounter must refund nothing");
        check(full.close() && !full.close(),
                "closing a settled reservation twice must release once");
        check(full.remainingGroups() == 0,
                "closing twice must not hand the same group slot back again");

        // Partial placement: the director already released the entities it could not place, so
        // the ledger must not release them a second time.
        EncounterReservation partial = EncounterReservation.open(24, 96, 1);
        partial.noteWaveDispatched(6);
        partial.noteGroupSlotResolved();
        partial.noteWavePlaced(5, 20);
        partial.noteWaveDispatched(6);
        partial.noteWavePlaced(6, 24);
        partial.noteWaveDispatched(6);
        partial.noteWavePlaced(5, 20);
        check(partial.remainingEntities() == 6,
                "waves that never ran must still be reserved and handed back");
        check(partial.accounting().placementFailures() == 8,
                "placement failures must count both the unplaced and the undispatched");
        check(partial.accounting().refundedCost() == 32,
                "refunded cost must equal planned minus placed");
        partial.close();
        check(partial.remainingEntities() == 0 && partial.remainingGroups() == 0,
                "closing must zero both counters");

        // Wave 1 places nothing: the director returns the group slot itself, and the breach
        // must not return it a second time.
        EncounterReservation refused = EncounterReservation.open(8, 32, 1);
        refused.noteWaveDispatched(4);
        refused.noteGroupSlotResolved();
        check(refused.remainingGroups() == 0,
                "a group slot the director already returned must not be owed again");
        refused.close();
        check(refused.accounting().refundedCost() == 32,
                "an encounter that placed nothing must refund its whole cost");

        // Cancelled before wave 1: both the entities and the group slot are still owed.
        EncounterReservation cancelled = EncounterReservation.open(12, 48, 1);
        check(cancelled.remainingEntities() == 12 && cancelled.remainingGroups() == 1,
                "a breach cancelled during its warning must hand back everything it reserved");

        boolean rejected = false;
        try {
            EncounterReservation.open(-1, 0, 0);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "a negative reservation must be rejected");
    }

    /**
     * The two budgets driven together through one simulated mission.
     *
     * <p>This is the test that would have caught the old mixed-breach double reservation, and it
     * is the reason {@code SpawnBudget} was made pure JDK in the class that
     * decides the server's entity ceiling has to be exercisable without a server.
     *
     * <p>The sequence mirrors the real call order - patrol spawn, breach reserve, wave commits,
     * deaths, patrol recycle, mission close - and asserts the live counters at every step, not
     * just at the end. A leak that only shows up as "the mission slowly filled up" is invisible
     * in a final state check that ends with {@code clear()}.
     */
    private static void runtimeBudgetSurvivesAWholeMission() {
        SpawnBudget budget = new SpawnBudget(40, 8, 24);

        // 1. An automatic patrol: reserve 9 entities + 1 group, place 8.
        check(budget.tryReserve(9, 1, false), "a patrol that fits must be reservable");
        check(budget.reservedTerminids() == 9 && budget.reservedGroups() == 1,
                "a reservation must be visible before anything is placed");
        budget.release(1, 0);          // the director releases what it could not place
        budget.commit(8, 1, false);    // ...then converts the rest
        check(budget.activeTerminids() == 8 && budget.activeGroups() == 1,
                "a placed patrol must count against the runtime caps");
        check(budget.reservedTerminids() == 0 && budget.reservedGroups() == 0,
                "a resolved wave must hold no reservation");
        check(budget.reinforcementTerminids() == 0,
                "patrol members are not reinforcement members");

        // 2. A breach: reserve the whole frozen plan up front, resolve wave by wave.
        EncounterReservation breach = EncounterReservation.open(20, 80, 1);
        check(!budget.tryReserve(30, 1, true),
                "a breach larger than the reinforcement cap must be refused before spawning");
        check(budget.reservedTerminids() == 0,
                "a refused reservation must not leave anything behind");
        check(budget.tryReserve(20, 1, true), "a plan inside every cap must be reservable");

        int[][] waves = {{5, 5}, {5, 4}, {5, 5}, {5, 4}};   // planned, placed
        for (int index = 0; index < waves.length; index++) {
            int planned = waves[index][0];
            int placed = waves[index][1];
            breach.noteWaveDispatched(planned);
            if (index == 0) {
                breach.noteGroupSlotResolved();
            }
            breach.noteWavePlaced(placed, placed * 4);
            budget.release(planned - placed, 0);
            budget.commit(placed, index == 0 ? 1 : 0, true);
        }
        check(budget.reinforcementTerminids() == 18,
                "breach members must count against the reinforcement cap");
        check(budget.activeTerminids() == 26,
                "patrol plus breach members must add up");
        check(budget.activeGroups() == 2, "one patrol group plus one breach group");
        check(breach.remainingEntities() == 0 && breach.remainingGroups() == 0,
                "a breach whose waves all ran owes nothing");
        check(breach.accounting().refundedCost() == 8,
                "the two entities that never placed must be refunded in composition cost "
                        + "(20 planned at 4 each = 80, 18 placed = 72)");
        check(breach.accounting().placementFailures() == 2,
                "the two entities that never placed must be counted as failures");

        // 3. Two breach members die; one patrol member dies.
        budget.releaseTerminid(true);
        budget.releaseTerminid(true);
        budget.releaseTerminid(false);
        check(budget.activeTerminids() == 23 && budget.reinforcementTerminids() == 16,
                "deaths must release exactly one member from the right counter");

        // 4. The patrol is recycled: no death events, so the recycle path owns the release.
        int members = 7;
        for (int i = 0; i < members; i++) {
            budget.releaseTerminid(false);
        }
        budget.releaseGroup();
        check(budget.activeTerminids() == 16 && budget.activeGroups() == 1,
                "recycling a patrol must give its entity and group slots back");
        check(budget.reinforcementTerminids() == 16,
                "recycling a patrol must not disturb the reinforcement counter");

        // 5. A second patrol fits in the freed space and the mission keeps running.
        check(budget.tryReserve(10, 1, false),
                "the freed slot must be usable by the next patrol");
        budget.commit(10, 1, false);
        check(budget.activeTerminids() == 26 && budget.activeGroups() == 2,
                "the second patrol must be accounted for like the first");

        // 6. Mission close.
        budget.clear();
        check(budget.isFullyReleased(),
                "mission close must zero every counter - the cleanup acceptance check");

        boolean rejected = false;
        try {
            new SpawnBudget(-1, 0, 0);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "a negative cap must be rejected, never silently clamped");
    }

    /**
     * Refusals must say <b>which</b> cap said no, with the numbers.
     *
     * <p>This is the assertion behind the first live-test round's most expensive confusion: a
     * D10 breach was refused with "budget, placement or empty plan" - three unrelated causes
     * behind one sentence - while the log line held the answer
     * ({@code terminids 33/40, reinforcement 13/24}). {@code explain()} is now the single
     * implementation {@code tryReserve} decides with, so a reason can never disagree with the
     * decision.
     */
    private static void runtimeBudgetExplainsItsRefusals() {
        SpawnBudget budget = new SpawnBudget(72, 10, 48);
        check(budget.explain(24, 1, true) == null, "a fitting breach must have no refusal reason");
        check(budget.tryReserve(24, 1, true), "a fitting breach must reserve");
        budget.commit(24, 1, true);

        String entityReason = budget.explain(49, 0, true);
        check(entityReason != null && entityReason.contains("maxActiveTerminids")
                        && entityReason.contains("24 live") && entityReason.contains("49 requested"),
                "the reason must name the entity cap and both numbers, not just say 'no'");

        String groupReason = budget.explain(1, 10, false);
        check(groupReason != null && groupReason.contains("maxActiveGroups"),
                "the reason must name the group cap");

        String reinforcementReason = budget.explain(25, 0, true);
        check(reinforcementReason != null
                        && reinforcementReason.contains("maxReinforcementTerminids")
                        && reinforcementReason.contains("24 live"),
                "the reason must name the reinforcement cap and its live count");

        check(budget.explain(-1, 0, false) != null,
                "a negative reservation must have a reason, never a silent success");

        // The decision and the explanation are one implementation: a refusal always has a
        // reason, and a success never does. Two SEPARATE budgets, because tryReserve mutates the
        // one it is called on - asking the same instance to explain afterwards would compare a
        // decision against a state the decision itself changed (which this assertion caught).
        for (int terminids = 0; terminids <= 60; terminids += 3) {
            for (boolean reinforcement : new boolean[]{false, true}) {
                SpawnBudget forReserve = budgetWithOneBreachCommitted();
                SpawnBudget forExplain = budgetWithOneBreachCommitted();
                boolean allowed = forReserve.tryReserve(terminids, 1, reinforcement);
                boolean explained = forExplain.explain(terminids, 1, reinforcement) == null;
                check(allowed == explained,
                        "tryReserve and explain must agree for " + terminids
                                + " terminids (reinforcement=" + reinforcement + ")");
            }
        }

        // The active-counter vocabulary the work order names must be present verbatim.
        SpawnBudget named = new SpawnBudget(72, 10, 48);
        named.tryReserve(5, 1, false);
        named.commit(5, 1, false);
        String described = named.describeActive();
        check(described.contains("activeEntities=5/72") && described.contains("activeGroups=1/10"),
                "describeActive must use activeEntities / activeGroups: " + described);
    }

    /** A budget that already holds one committed 24-entity breach - the live-test starting point. */
    private static SpawnBudget budgetWithOneBreachCommitted() {
        SpawnBudget budget = new SpawnBudget(72, 10, 48);
        budget.tryReserve(24, 1, true);
        budget.commit(24, 1, true);
        return budget;
    }

    private static void encounterConfigRejectsBadValues() {
        check(EncounterConfig.DEFAULT.automaticPatrolEnabled(),
                "automatic patrols are the point of  and must default on");
        check(!EncounterConfig.DEFAULT.automaticAmbientEnabled(),
                "ambient must default off so it cannot quietly share the patrol budget");
        check(EncounterConfig.DEFAULT.patrolDespawnDistance() <= 128.0D,
                "the recycle radius must stay inside the chunk unload radius");
        check(EncounterConfig.DEFAULT.baseBudgetFor(EncounterType.BREACH) > 0,
                "a breach must have a non-zero planner budget");
        check(EncounterConfig.DEFAULT.automaticFor(EncounterType.OBJECTIVE_GUARD) == false,
                "objective guards are requested, never automatic in ");

        // Each bad candidate is built INSIDE the helper, via a supplier: constructing it at the
        // call site would throw before the helper could catch anything, and the failure would
        // read as "the test crashed" instead of "the config was correctly refused".
        expectConfigRejected("min distance above max distance",
                () -> config(56.0D, 24.0D, 112.0D, 60, 4, 4, 5, 25.0D));
        expectConfigRejected("despawn distance past the chunk unload radius",
                () -> config(24.0D, 56.0D, 200.0D, 60, 4, 4, 5, 25.0D));
        expectConfigRejected("a zero spawn interval would mean a per-tick world scan",
                () -> config(24.0D, 56.0D, 112.0D, 0, 4, 4, 5, 25.0D));
        expectConfigRejected("zero entities per wave",
                () -> config(24.0D, 56.0D, 112.0D, 60, 0, 4, 5, 25.0D));
        expectConfigRejected("a wave cap above the hard ceiling",
                () -> config(24.0D, 56.0D, 112.0D, 60, 4, 99, 5, 25.0D));
        expectConfigRejected("a fallback difficulty outside 1..10",
                () -> config(24.0D, 56.0D, 112.0D, 60, 4, 4, 11, 25.0D));
        expectConfigRejected("a negative planner budget",
                () -> new EncounterConfig(true, false, 60, 1, 24.0D, 56.0D, 112.0D,
                        12, 1200, 2, 6, 900, -5, 40, 28, 12, 4, 4, 32, 5, 25.0D));
        expectConfigRejected("a patrol expected size below one",
                () -> new EncounterConfig(true, false, 60, 1, 24.0D, 56.0D, 112.0D,
                        12, 1200, 2, 0, 900, 24, 40, 28, 12, 4, 4, 32, 5, 25.0D));
        expectConfigRejected("a negative patrol respawn cooldown",
                () -> new EncounterConfig(true, false, 60, 1, 24.0D, 56.0D, 112.0D,
                        12, 1200, 2, 6, -1, 24, 40, 28, 12, 4, 4, 32, 5, 25.0D));
    }

    /** Valid in every respect except the arguments the caller varies. */
    private static EncounterConfig config(double minDistance, double maxDistance,
                                          double despawnDistance, int interval,
                                          int entitiesPerWave, int maxWaves,
                                          int difficultyFallback, double viewCone) {
        return new EncounterConfig(true, false, interval, 1, minDistance, maxDistance,
                despawnDistance, 12, 1200, 2, 6, 900, 24, 40, 28, 12, entitiesPerWave, maxWaves,
                32, difficultyFallback, viewCone);
    }

    private static void expectConfigRejected(String what,
                                             java.util.function.Supplier<EncounterConfig> factory) {
        boolean rejected = false;
        try {
            factory.get();
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "config must be rejected: " + what);
    }

    private static void metricsAccumulateWithoutHistory() {
        EncounterMetrics metrics = new EncounterMetrics();
        metrics.recordCompleted(new PlacementAccounting(10, 40, 8, 32));
        metrics.recordCompleted(new PlacementAccounting(4, 16, 4, 16));
        check(metrics.encountersPlanned() == 2 && metrics.encountersPlaced() == 2,
                "every completed encounter must count once as planned and once as placed");
        check(metrics.plannedEntities() == 14 && metrics.placedEntities() == 12,
                "entity totals must accumulate across encounters");
        check(metrics.plannedCost() == 56 && metrics.placedCost() == 48,
                "cost totals must accumulate across encounters");
        check(metrics.refundedCost() == 8 && metrics.placementFailures() == 2,
                "derived totals must add up across encounters");
        check(metrics.describeCosts().contains("refundedCost=8"),
                "the metrics line must report the refunded cost");
        metrics.recordPlanRefusal();
        metrics.recordBreachFinished(true);
        metrics.recordGroupRecycled();
        check(metrics.planRefusals() == 1 && metrics.breachesCancelled() == 1
                        && metrics.groupsRecycled() == 1,
                "refusals, cancellations and recycles must be distinguishable");
        metrics.clear();
        check(metrics.encountersPlanned() == 0 && metrics.refundedCost() == 0,
                "mission close must zero every counter (section 104)");
    }

    private static void splitMixIsNotJavaUtilRandom() {
        EncounterRandom a = new EncounterRandom(42L);
        EncounterRandom b = new EncounterRandom(42L);
        java.util.Random legacy = new java.util.Random(42L);
        boolean identical = true;
        boolean differsFromLegacy = false;
        for (int i = 0; i < 8; i++) {
            long x = a.nextLong();
            if (x != b.nextLong()) {
                identical = false;
            }
            if (x != legacy.nextLong()) {
                differsFromLegacy = true;
            }
        }
        check(identical, "the same seed must replay the same stream");
        check(differsFromLegacy,
                "the stream must not be java.util.Random's - a seed that depends on JDK RNG "
                        + "internals is not reproducible across versions");
        EncounterRandom bounded = new EncounterRandom(7L);
        for (int i = 0; i < 500; i++) {
            int value = bounded.nextInt(5);
            check(value >= 0 && value < 5, "bounded draws must stay inside the bound");
        }
        check(bounded.nextInt(0) == 0, "a zero bound must return 0 rather than throw");
    }

    // ------------------------------------------------------------------ fixtures

    private static CompositionSnapshot mixedSnapshot() {
        List<SpeciesSpawnProfile> species = List.of(
                new SpeciesSpawnProfile("hd2enemies:scavenger", 1, 1.4D, 1, -1, 0, 0,
                        SpawnRole.LIGHT, Set.of("organic")),
                new SpeciesSpawnProfile("hd2enemies:warrior", 3, 1.0D, 1, -1, 0, 0,
                        SpawnRole.MEDIUM, Set.of("organic")),
                new SpeciesSpawnProfile("hd2enemies:hive_guard", 5, 0.6D, 3, -1, 0, 0,
                        SpawnRole.ARMORED_MEDIUM, Set.of("organic")),
                new SpeciesSpawnProfile("hd2enemies:behemoth_charger", 12, 0.3D, 5, -1, 0, 0,
                        SpawnRole.HEAVY, Set.of("organic")),
                new SpeciesSpawnProfile("hd2enemies:bile_titan", 24, 0.3D, 8, -1, 0, 0,
                        SpawnRole.SUPER_HEAVY, Set.of("organic")));
        return snapshot(species, Map.of());
    }

    /** Same shape as the offline planner fixture: all roles enabled, caps derived from the plan. */
    private static CompositionSnapshot snapshot(List<SpeciesSpawnProfile> species,
                                                Map<String, Double> speciesWeightMultipliers) {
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
            difficulties.add(new DifficultyProfile(id, 1.0D, 0, 100_000, 64, 2, 1,
                    EnumSet.allOf(SpawnRole.class), roleWeights, encounterMultipliers));
        }
        List<EncounterProfile> encounters = List.of(
                new EncounterProfile("hd2enemies:patrol", 1.0D, 0, 64, Map.of(),
                        speciesWeightMultipliers, Set.of(), Set.of()),
                new EncounterProfile("hd2enemies:breach", 1.0D, 0, 64, Map.of(),
                        speciesWeightMultipliers, Set.of(), Set.of()),
                new EncounterProfile("hd2enemies:objective_guard", 1.0D, 0, 64, Map.of(),
                        speciesWeightMultipliers, Set.of(), Set.of()),
                new EncounterProfile("hd2enemies:ambient", 1.0D, 0, 64, Map.of(),
                        speciesWeightMultipliers, Set.of(), Set.of()),
                new EncounterProfile("hd2enemies:debug", 1.0D, 0, 64, Map.of(),
                        speciesWeightMultipliers, Set.of(), Set.of()));
        return CompositionSnapshotValidator.validateAndCreate(species, difficulties, encounters);
    }

    private static CompositionPlan plan(int difficulty, String encounter, int budget, long seed,
                                        CompositionSnapshot snapshot) {
        return CompositionPlanner.plan(snapshot, difficulty, encounter, budget, seed);
    }

    private static void printGoldenSeeds() {
        System.out.printf("mix64(0)   = 0x%016XL%n", EncounterSeed.mix64(0L));
        System.out.printf("mix64(1)   = 0x%016XL%n", EncounterSeed.mix64(1L));
        System.out.printf("patrol s0  = 0x%016XL%n",
                EncounterSeed.of(0x0123456789ABCDEFL, 0L, EncounterType.PATROL, 0.0D, 0.0D));
        System.out.printf("breach s7  = 0x%016XL%n",
                EncounterSeed.of(0x0123456789ABCDEFL, 7L, EncounterType.BREACH, 128.0D, -256.0D));
        System.out.printf("mission    = 0x%016XL%n", EncounterSeed.fromMissionId(
                UUID.nameUUIDFromBytes("hd2enemies:golden".getBytes(StandardCharsets.UTF_8))));
    }

    private static void check(boolean result, String message) {
        if (!result) {
            throw new AssertionError(message);
        }
    }
}
