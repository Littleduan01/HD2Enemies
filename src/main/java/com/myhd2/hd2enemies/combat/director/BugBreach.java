package com.myhd2.hd2enemies.combat.director;

import com.myhd2.hd2enemies.combat.FarParticles;
import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.combat.composition.CompositionPlan;
import com.myhd2.hd2enemies.combat.encounter.EncounterReservation;
import com.myhd2.hd2enemies.combat.encounter.EncounterWavePlan;
import com.myhd2.hd2enemies.combat.encounter.PlacementAccounting;
import com.myhd2.hd2enemies.combat.encounter.WavePartition;
import com.myhd2.hd2enemies.combat.group.GroupState;
import com.myhd2.hd2enemies.combat.group.TerminidGroup;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.UUID;

/**
 * One in-progress Bug Breach (task sections 32-36, 60-61; ).
 * <p>
 * A logical object, not an entity: the ground "hole" is particles only, so a breach
 * leaves nothing behind if the mission ends mid-warning.
 * <p>
 * Lifecycle is REQUESTED -> WARNING -> SPAWNING -> COMPLETE, and every delay is
 * expressed as a tick comparison rather than a scheduler callback - which means
 * {@link #cancel()} is total: there is no queued task left to fire after a mission
 * closes.
 * <p>
 * <b> changed where the roster comes from.</b> A breach used to read a POC wave
 * table ({@code waveSizes = [2,2]}) and spawn the default species. It now carries one
 * {@link EncounterWavePlan}: a composition plan produced once by the planner, partitioned once,
 * and then <b>frozen</b>. Re-planning per wave would let the total drift away from what was
 * reserved, and a resource reload landing mid-breach would silently change the species of the
 * next wave - both forbidden by the work order.
 * <p>
 * The runtime reservation is still taken for the <i>whole</i> plan up front, so a breach either
 * happens completely or not at all. What is new is that who-owes-what is tracked by
 * {@link EncounterReservation} instead of by subtracting wave sizes inline - the old arithmetic
 * double-reserved on the mixed path and leaked for the rest of the mission.
 * <p>
 * The legacy single-species path survives only for the window before the composition snapshot is
 * published (a mission that starts mid-reload). It logs {@code legacy=true} every time it runs,
 * so it can never be mistaken for the production path.
 */
public final class BugBreach {

    public enum Phase {
        REQUESTED,
        WARNING,
        SPAWNING,
        COMPLETE
    }

    /** Candidate positions tried before giving up (task section 34). */
    private static final int POSITION_ATTEMPTS = 16;

    private final TerminidCombatDirector director;
    private final UUID sourceGroupId;
    private final Vec3 position;
    private final UUID targetPlayer;
    private final CombatConfig config;

    /** Frozen roster, or null on the legacy fallback path. */
    private final EncounterWavePlan plan;

    /** Total terminids this breach will introduce. */
    private final int plannedEntities;

    private final EncounterReservation reservation;

    private Phase phase = Phase.REQUESTED;
    private long phaseStartTick;
    private int waveIndex;
    private int spawnedTotal;
    private int spawnedCost;

    /**
     * The single group this breach owns.
     * <p>
     * Created by wave 1; later waves join it. One breach = one group, because
     * {@code maxActiveGroups} is a small cap and a group slot per wave would exhaust it
     * after two calls.
     */
    private TerminidGroup group;

    private boolean cancelled;
    private boolean metricsRecorded;

    BugBreach(TerminidCombatDirector director, UUID sourceGroupId, Vec3 position,
              UUID targetPlayer, CombatConfig config, EncounterWavePlan plan,
              EncounterReservation reservation) {
        this.director = director;
        this.sourceGroupId = sourceGroupId;
        this.position = position;
        this.targetPlayer = targetPlayer;
        this.config = config;
        this.plan = plan;
        this.reservation = reservation;
        this.plannedEntities = reservation.plannedEntities();
        this.phaseStartTick = director.level().getGameTime();
    }

    public Phase phase() {
        return phase;
    }

    public Vec3 position() {
        return position;
    }

    /** The group that called this breach in, for the recycle policy's "do not touch" test. */
    public UUID sourceGroupId() {
        return sourceGroupId;
    }

    /** The group this breach created, or null before wave 1. */
    public UUID ownedGroupId() {
        return group == null ? null : group.groupId();
    }

    public boolean isLegacyRoster() {
        return plan == null;
    }

    public boolean wasCancelled() {
        return cancelled;
    }

    public boolean isComplete() {
        return phase == Phase.COMPLETE || cancelled;
    }

    public PlacementAccounting accounting() {
        return reservation.accounting();
    }

    public int plannedEntities() {
        return plannedEntities;
    }

    // ------------------------------------------------------------------ tick

    void tick(long now) {
        if (cancelled || phase == Phase.COMPLETE) {
            return;
        }
        // A mission that closed underneath us must not keep spawning.
        if (director.isClosed() || director.level().isClientSide) {
            cancel();
            return;
        }

        // Carry the caller's yellow plume over to the actual hole, including quiet
        // intervals between waves. Campfire puffs outlive this four-tick emission period.
        if (phase == Phase.REQUESTED || (now & 3L) == 0) {
            FarParticles.send(director.level(), ReinforcementManager.CALL_DUST,
                    position.x, position.y + 1.1D, position.z, 8, .38D, .58D, .38D, .005D);
            if (phase != Phase.WARNING)
                FarParticles.send(director.level(), ParticleTypes.CAMPFIRE_COSY_SMOKE,
                        position.x, position.y + .2D, position.z, 3, .48D, .07D, .48D, .01D);
        }
        switch (phase) {
            case REQUESTED -> {
                phase = Phase.WARNING;
                phaseStartTick = now;
            }
            case WARNING -> {
                emitWarningParticles();
                if (now - phaseStartTick >= config.breachWarnTicks()) {
                    phase = Phase.SPAWNING;
                    phaseStartTick = now;
                }
            }
            case SPAWNING -> {
                // The clock starts at the end of the warning and stays there for every wave.
                if (waveIndex >= waveCount() || now - phaseStartTick >=
                        WavePartition.breachDueTick(waveIndex, waveCount(), config.waveDelayTicks())) {
                    spawnNextWave();
                }
            }
            case COMPLETE -> {
                // unreachable
            }
        }
    }

    private void spawnNextWave() {
        int waves = waveCount();
        if (waves == 0) {
            finish();
            return;
        }
        if (waveIndex >= waves) {
            finish();
            return;
        }
        int index = waveIndex;
        waveIndex++;

        int count = waveEntities(index);
        if (count <= 0) {
            if (waveIndex >= waves) {
                finish();
            }
            return;
        }

        CompositionSpawnService.Placement placement = placeWave(index, count);

        // The wave's reservation is resolved by the spawn path itself (exactly once, whether it
        // placed everything, part of it, or nothing), and the group slot is resolved by the
        // first attempt either way. Recording both here is what keeps the ledger honest.
        reservation.noteWaveDispatched(count);
        if (index == 0) {
            reservation.noteGroupSlotResolved();
        }
        reservation.noteWavePlaced(placement.placedEntities(), placement.placedCost());

        if (!placement.placed()) {
            HD2Enemies.logger().info(
                    "[HD2Enemies] breach wave {} refused - aborting breach ({})",
                    waveIndex, accounting().describe());
            finish();
            return;
        }
        group = placement.group();
        if (group.leaderUuid() == null) {
            // A previous wave can be wiped while this breach still owns the group slot.
            group.promoteNewLeader();
        }
        spawnedTotal += placement.placedEntities();
        spawnedCost += placement.placedCost();

        // Inherit the caller group's target so the reinforcement joins the same fight
        // (task section 74-75).
        if (targetPlayer != null) {
            group.setTargetPlayerUuid(targetPlayer);
            group.rememberTargetPos(position, director.level().getGameTime());
            ServerPlayer player = director.level().getServer().getPlayerList()
                    .getPlayer(targetPlayer);
            if (player != null) {
                group.addThreat(targetPlayer,
                        com.myhd2.hd2enemies.combat.group.ThreatManager.THREAT_SPOTTED);
            }
        }
        // Reinforcement groups are born engaged (task section 75).
        if (group.state() != GroupState.COMBAT) {
            group.transitionTo(GroupState.COMBAT, director.level().getGameTime());
        }

        // Per-wave numbers only. The cumulative accounting is deliberately NOT printed here:
        // mid-breach its "placementFailures" counts entities that simply have not spawned YET,
        // and the 2026-10-03 live test showed exactly how that reads -
        // "wave 1/4 placed 2/2 (total 2/14) ... placementFailures=12" looks like twelve failures
        // in a wave that placed everything. The full picture belongs on the finish/cancel line.
        HD2Enemies.logger().info(
                "[HD2Enemies] breach wave {}/{} placed {}/{} this wave (total {}/{}) legacy={} "
                        + "budget={}",
                waveIndex, waves, placement.placedEntities(), count, spawnedTotal, plannedEntities,
                isLegacyRoster(), director.budget().describe());

        if (waveIndex >= waves) {
            finish();
        }
    }

    /** One wave's placement, through the planner path when there is a frozen plan. */
    private CompositionSpawnService.Placement placeWave(int index, int count) {
        if (plan != null) {
            List<CompositionPlan.Entry> entries = plan.wave(index);
            return group == null
                    ? director.spawns().spawnNew(entries, position, SpawnSource.REINFORCEMENT,
                            true, true)
                    : director.spawns().join(group, entries, position, SpawnSource.REINFORCEMENT,
                            true);
        }
        // Legacy: the composition snapshot is not published yet. One species, no composition
        // cost to report - hence plannedCost 0 and the loud legacy flag in every log line.
        if (group == null) {
            TerminidGroup spawned = director.spawnGroup(position, count,
                    SpawnSource.REINFORCEMENT, true, true);
            int placed = spawned == null ? 0 : spawned.size();
            return new CompositionSpawnService.Placement(spawned, count, 0, placed, 0,
                    spawned == null ? "legacy roster: no member could be placed" : null);
        }
        int before = group.size();
        boolean ok = director.addMembersToGroup(group, position, count,
                SpawnSource.REINFORCEMENT, true);
        int placed = ok ? group.size() - before : 0;
        return new CompositionSpawnService.Placement(ok ? group : null, count, 0, placed, 0,
                ok ? null : "legacy roster: no member could be placed");
    }

    private int waveCount() {
        return plan != null ? plan.waveCount() : config.waveSizes().size();
    }

    private int waveEntities(int index) {
        if (plan != null) {
            int total = 0;
            for (CompositionPlan.Entry entry : plan.wave(index)) {
                total += Math.max(0, entry.count());
            }
            return total;
        }
        return Math.max(0, config.waveSizes().get(index));
    }

    private void finish() {
        releaseRemaining("complete");
        phase = Phase.COMPLETE;
        recordMetrics(false);
        HD2Enemies.logger().info(
                "[HD2Enemies] breach {} (waves={}, legacy={}) {} spawnedCost={} budget={}",
                isLegacyRoster() ? "finished (legacy roster)" : "complete", waveIndex,
                isLegacyRoster(), accounting().describe(), spawnedCost,
                director.budget().describe());
    }

    /** Mission close / abort: release everything this breach still holds. */
    void cancel() {
        if (cancelled) {
            return;
        }
        // Captured BEFORE the phase is overwritten: "cancelled at phase COMPLETE" would say
        // nothing about how far the breach actually got.
        Phase cancelledAt = phase;
        cancelled = true;
        releaseRemaining("cancelled");
        phase = Phase.COMPLETE;
        recordMetrics(true);
        HD2Enemies.logger().info(
                "[HD2Enemies] breach cancelled at phase {} ({} spawned, {})",
                cancelledAt, spawnedTotal, accounting().describe());
    }

    /**
     * Hands back whatever was reserved but never spawned.
     *
     * <p>Idempotent through {@link EncounterReservation#close()}: {@code finish()} and
     * {@code cancel()} can both run (a breach that completes while the mission closes), and the
     * second one releases nothing.
     */
    private void releaseRemaining(String reason) {
        int entities = reservation.remainingEntities();
        int groups = reservation.remainingGroups();
        boolean first = reservation.close();
        if (!first || (entities == 0 && groups == 0)) {
            return;
        }
        director.budget().release(entities, groups);
        HD2Enemies.logger().info(
                "[HD2Enemies] breach {} - released {} reserved entity/entities and {} group "
                        + "slot(s) ({})",
                reason, entities, groups, director.budget().describe());
    }

    /** Mission metrics: the plan was recorded when it was frozen; the placement is recorded once. */
    private void recordMetrics(boolean wasCancelled) {
        if (metricsRecorded) {
            return;
        }
        metricsRecorded = true;
        director.metrics().recordPlaced(accounting());
        director.metrics().recordBreachFinished(wasCancelled);
    }

    /** Dust kicked up from the ground for the duration of the warning. */
    private void emitWarningParticles() {
        ServerLevel level = director.level();
        // A breach is meant to be seen coming from across the map; Level#sendParticles
        // stops at 32 blocks, so past that the warning simply did not exist.
        FarParticles.send(level, ParticleTypes.CAMPFIRE_COSY_SMOKE,
                position.x, position.y + 0.2D, position.z,
                4, 0.6D, 0.05D, 0.6D, 0.01D);
        FarParticles.send(level, ParticleTypes.CRIT,
                position.x, position.y + 0.1D, position.z,
                6, 0.8D, 0.1D, 0.8D, 0.02D);
    }

    // ------------------------------------------------------------------ placement

    /**
     * Finds a standable spot near the caller, away from the player (task sections 33-34).
     * <p>
     * Bounded candidate search over the heightmap - never a block scan of the chunk.
     *
     * @return a valid position, or null if nothing suitable was found
     */
    static Vec3 findBreachPosition(ServerLevel level, Vec3 origin, CombatConfig config) {
        var random = level.getRandom();
        double min = config.breachMinDistance();
        double max = Math.max(min + 1.0D, config.breachMaxDistance());

        for (int attempt = 0; attempt < POSITION_ATTEMPTS; attempt++) {
            double angle = random.nextDouble() * Math.PI * 2.0D;
            double distance = min + random.nextDouble() * (max - min);
            double x = origin.x + Math.cos(angle) * distance;
            double z = origin.z + Math.sin(angle) * distance;

            BlockPos column = BlockPos.containing(x, origin.y, z);
            if (!level.hasChunkAt(column)) {
                continue;
            }
            BlockPos surface = level.getHeightmapPos(
                    Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, column);

            if (!isBreachable(level, surface)) {
                continue;
            }
            return new Vec3(surface.getX() + 0.5D, surface.getY(), surface.getZ() + 0.5D);
        }
        return null;
    }

    /** Solid floor, clear space above, not in fluid - and not floating or buried. */
    private static boolean isBreachable(ServerLevel level, BlockPos surface) {
        BlockState floor = level.getBlockState(surface.below());
        if (floor.getCollisionShape(level, surface.below()).isEmpty()) {
            return false;
        }
        if (!level.getFluidState(surface).isEmpty()) {
            return false;
        }
        return level.getBlockState(surface).getCollisionShape(level, surface).isEmpty()
                && level.getBlockState(surface.above())
                        .getCollisionShape(level, surface.above()).isEmpty();
    }
}
