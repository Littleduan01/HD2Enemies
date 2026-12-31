package com.myhd2.hd2enemies.combat.director;

import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.combat.composition.CompositionPlan;
import com.myhd2.hd2enemies.combat.encounter.EncounterConfig;
import com.myhd2.hd2enemies.combat.encounter.EncounterMetrics;
import com.myhd2.hd2enemies.combat.encounter.EncounterSeed;
import com.myhd2.hd2enemies.combat.encounter.EncounterType;
import com.myhd2.hd2enemies.combat.encounter.PatrolDensity;
import com.myhd2.hd2enemies.combat.encounter.PatrolRecyclePolicy;
import com.myhd2.hd2enemies.combat.encounter.PatrolRespawnGate;
import com.myhd2.hd2enemies.combat.encounter.PatrolSpawnGeometry;
import com.myhd2.hd2enemies.combat.group.CallState;
import com.myhd2.hd2enemies.combat.group.TerminidGroup;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The director's encounter scheduler.
 *
 * <p>Everything that turns "a mission is running" into actual encounters. It is a component
 * <b>owned by</b> {@link TerminidCombatDirector}, not a second director: the director still owns
 * the lifecycle, the mission scope and the cleanup (section 4).
 *
 * <p><b>Cadence.</b> {@link #tick(long, EncounterConfig)} is called from the director's tick,
 * but it early-outs unless {@code patrolSpawnInterval} ticks have passed since the last pass.
 * One pass takes one player snapshot, iterates the (tiny) automatic-patrol bookkeeping set, and
 * at most a bounded number of candidate placements. There is no per-tick player scan and no
 * O(groups²) loop (sections 8, 20).
 *
 * <p><b>Bounded state.</b> The scheduler keeps the set of patrol group ids it created, plus one
 * "out of range since" tick per such group. Both are pruned against the live group table on
 * every pass, so the bookkeeping can never outgrow {@code maxPatrolGroups}.
 *
 * <p><b>Multiplayer.</b> The anchor player is only a position - the group is not owned by them,
 * the target is a UUID, threat is per player, and the desired patrol count is mission level
 * (section 23).
 */
public final class EncounterScheduler {

    private final TerminidCombatDirector director;
    private final CompositionSpawnService spawns;
    private final EncounterMetrics metrics = new EncounterMetrics();

    /** Groups this scheduler created. Pruned every pass against the live group table. */
    private final Set<UUID> automaticPatrols = new LinkedHashSet<>();

    /**
     * Groups spawned by an explicit debug command - never recycled.
     *
     * <p>Added 2026-10-03 with the persistence change. The sweep now covers every group the
     * director owns, so "the operator asked for this one" needed an explicit exemption; without
     * it a Titan summoned for inspection would evaporate the moment its owner walked 115 blocks
     * away and waited a minute.
     */
    private final Set<UUID> neverRecycle = new LinkedHashSet<>();

    /** Group id -> the tick it first went out of range, for the grace period. */
    private final Map<UUID, Long> outOfRangeSince = new HashMap<>();

    /**
     * Tick that automatic patrol spawning may resume (see {@link PatrolRespawnGate}).
     *
     * <p>Set when a patrol group is <b>lost</b> - destroyed, not recycled - so a wiped group is
     * not replaced three seconds later. Live feedback, 2026-10-03: "after I wiped a group another
     * one spawned immediately".
     */
    private long patrolBlockedUntil = PatrolRespawnGate.NEVER;

    /** Monotonic per-mission encounter counter. Counter only - no history is retained. */
    private long encounterSerial;

    /**
     * How often an anchor failure is logged.
     *
     * <p>An arena with no standable ground fails on <b>every</b> pass - once every three seconds,
     * forever. The first live test on the project's own 9x9 test platform produced twenty
     * identical lines a minute and buried every other HD2Enemies line in the file.
     */
    private static final long ANCHOR_FAILURE_LOG_EVERY = 20L;

    private long lastPassTick = Long.MIN_VALUE;
    private long patrolPlacementFailures;
    private boolean usedFallbackRing;
    private boolean loggedRingFallback;
    private boolean closed;

    public EncounterScheduler(TerminidCombatDirector director, CompositionSpawnService spawns) {
        this.director = director;
        this.spawns = spawns;
    }

    // ------------------------------------------------------------------ accessors

    public EncounterMetrics metrics() {
        return metrics;
    }

    public long encounterSerial() {
        return encounterSerial;
    }

    /** Live automatic patrol groups. */
    public int automaticPatrolCount() {
        pruneBookkeeping();
        return automaticPatrols.size();
    }

    public long patrolPlacementFailures() {
        return patrolPlacementFailures;
    }

    /** True once a patrol has been placed closer than the configured annulus, for lack of room. */
    public boolean usedFallbackRing() {
        return usedFallbackRing;
    }

    /** Human-readable respawn-gate state, for {@code /hd2enemy encounter status}. */
    public String describeRespawnGate() {
        long now = director.level() == null ? 0L : director.level().getGameTime();
        long remaining = PatrolRespawnGate.remaining(now, patrolBlockedUntil);
        if (remaining <= 0L) {
            return patrolBlockedUntil == PatrolRespawnGate.NEVER
                    ? "disabled or idle" : "open";
        }
        return String.format("blocked for another %.0fs", remaining / 20.0D);
    }

    public boolean isClosed() {
        return closed;
    }

    /** Mission close: drop every scrap of bookkeeping (sections 61-62, 104). */
    public void close() {
        closed = true;
        automaticPatrols.clear();
        neverRecycle.clear();
        outOfRangeSince.clear();
        metrics.clear();
    }

    // ------------------------------------------------------------------ seeds

    /**
     * The next encounter seed, and the only place the serial advances (section 7).
     *
     * @param anchor the encounter's anchor position; only its whole block contributes
     */
    public long nextSeed(EncounterType type, Vec3 anchor) {
        long missionSeed = missionSeed();
        double x = anchor == null ? 0.0D : anchor.x;
        double z = anchor == null ? 0.0D : anchor.z;
        return EncounterSeed.of(missionSeed, encounterSerial++, type, x, z);
    }

    private long missionSeed() {
        return director.combatContext() == null
                ? EncounterSeed.NO_MISSION_SEED : director.combatContext().missionSeed();
    }

    // ------------------------------------------------------------------ tick

    /** One scheduler pass, at most every {@code patrolSpawnInterval} ticks. */
    public void tick(long now, EncounterConfig config) {
        if (closed || config == null) {
            return;
        }
        int lostPatrols = pruneBookkeeping();
        if (lostPatrols > 0) {
            // A registered automatic patrol disappeared without going through the recycle sweep,
            // which means it was destroyed. Do not replace it immediately.
            int cooldown = config.patrolRespawnCooldownTicks();
            patrolBlockedUntil = PatrolRespawnGate.afterLoss(now, cooldown);
            // ⚠️ SLF4J placeholders are `{}` only - `{:.0f}` is NOT interpreted and prints
            // verbatim (found in the 2026-10-03 live test, where the log read
            // "for 900 ticks ({:.0f}s)"). Format in Java, pass a plain value.
            HD2Enemies.logger().info(
                    "[HD2Enemies][Encounter] {} patrol group(s) lost - no automatic patrol will "
                            + "spawn for {} ticks ({}s)",
                    lostPatrols, cooldown, String.format("%.0f", cooldown / 20.0D));
        }
        if (director.combatContext() == null
                || !config.automaticPatrolEnabled() || config.maxPatrolGroups() <= 0) {
            // Disabled: keep the tables clean so re-enabling later does not act on stale ids.
            outOfRangeSince.clear();
            return;
        }
        if (lastPassTick != Long.MIN_VALUE
                && now - lastPassTick < config.patrolSpawnInterval()) {
            return;
        }
        lastPassTick = now;

        ServerLevel level = director.level();
        if (level == null || level.isClientSide) {
            return;
        }
        List<ServerPlayer> players = new ArrayList<>(level.players());
        players.removeIf(player -> !com.myhd2.hd2weapons.combat.DeploymentStatus.available(player));

        recycleGroups(now, players, config);
        maintainPatrols(now, players, config);
    }

    /**
     * Drops ids whose group no longer exists - the bound on this scheduler's memory.
     *
     * @return how many registered automatic patrols disappeared <b>without</b> being recycled,
     *         i.e. were destroyed. The recycle sweep removes its ids itself, so anything this
     *         method finds is a loss.
     */
    private int pruneBookkeeping() {
        int lost = 0;
        if (!automaticPatrols.isEmpty()) {
            for (UUID id : new ArrayList<>(automaticPatrols)) {
                if (director.groups().byId(id) == null) {
                    automaticPatrols.remove(id);
                    lost++;
                }
            }
        }
        if (!neverRecycle.isEmpty()) {
            neverRecycle.removeIf(id -> director.groups().byId(id) == null);
        }
        if (!outOfRangeSince.isEmpty()) {
            outOfRangeSince.keySet().removeIf(id -> director.groups().byId(id) == null);
        }
        return lost;
    }

    // ------------------------------------------------------------------ recycle

    /**
     * The recycle sweep.
     *
     * <p><b>Scope widened 2026-10-03.</b> It used to walk only the automatic patrols this
     * scheduler created. That was safe while vanilla despawning still cleaned up anything the
     * player left behind - but the moment the director's own creatures were made persistent (to
     * stop vanilla from deciding when a group dies), every group the sweep did not cover became
     * <b>permanent</b>: a breach group left behind would sit at 112+ blocks holding runtime
     * budget for the rest of the mission, which is the very failure mode this whole layer exists
     * to prevent.
     *
     * <p>Groups explicitly requested by an operator and one-shot objective garrisons remain
     * until their members are removed or the mission ends.
     */
    private void recycleGroups(long now, List<ServerPlayer> players, EncounterConfig config) {
        List<TerminidGroup> groups = director.groups().snapshot();
        if (groups.isEmpty()) {
            return;
        }
        for (TerminidGroup group : groups) {
            if (group.isObjectiveGuard()) {
                continue;
            }
            UUID groupId = group.groupId();
            Vec3 position = director.groupPosition(group);
            double nearest = PatrolSpawnController.nearestPlayerDistance(
                    director.level(), position, players);
            boolean outOfRange = nearest < 0.0D
                    || nearest > config.patrolDespawnDistance();
            long since;
            if (outOfRange) {
                since = outOfRangeSince.computeIfAbsent(groupId, key -> now);
            } else {
                outOfRangeSince.remove(groupId);
                since = now;
            }
            PatrolRecyclePolicy.Decision decision = PatrolRecyclePolicy.evaluate(
                    new PatrolRecyclePolicy.Input(
                            group.state().isEngaged(),
                            group.callState() == CallState.CALLING,
                            director.reinforcement().isGroupTiedToActiveBreach(groupId),
                            neverRecycle.contains(groupId),
                            nearest, now - since,
                            config.patrolDespawnDistance(), config.patrolDespawnGraceTicks()));
            if (!decision.recycle()) {
                continue;
            }
            if (director.recycleGroup(group, decision.reason())) {
                automaticPatrols.remove(groupId);
                outOfRangeSince.remove(groupId);
                metrics.recordGroupRecycled();
            }
        }
    }

    // ------------------------------------------------------------------ patrol spawn

    private void maintainPatrols(long now, List<ServerPlayer> players, EncounterConfig config) {
        if (players.isEmpty()) {
            return; // nothing to anchor to; an empty mission spawns nothing
        }
        if (!PatrolRespawnGate.allows(now, patrolBlockedUntil)) {
            // A patrol was destroyed recently. This is the "give the player a moment" gate - see
            // PatrolRespawnGate for why a loss starts it and a recycle deliberately does not.
            return;
        }
        int desiredMissing = PatrolDensity.missing(new PatrolDensity.Demand(
                        director.combatContext() == null
                                ? config.missionDifficultyFallback()
                                : director.combatContext().difficulty(),
                        players.size(),
                        director.budget().activeTerminids(),
                        director.budget().maxActiveTerminids(),
                        config.patrolExpectedSize(),
                        config.maxPatrolGroups()),
                automaticPatrols.size());
        int budgetThisPass = Math.min(desiredMissing, Math.max(0, config.patrolSpawnsPerPass()));
        if (budgetThisPass <= 0) {
            return;
        }
        ServerLevel level = director.level();
        for (int i = 0; i < budgetThisPass; i++) {
            // Anchor choice: a uniformly random player from the snapshot. Deliberately not
            // "the closest player to the last patrol" - that would pile patrols onto whoever
            // is standing still, and section 23 asks for an anchor, not an owner.
            ServerPlayer anchorPlayer = players.get(level.getRandom().nextInt(players.size()));
            PatrolSpawnController.Anchor anchor = PatrolSpawnController.findAnchor(
                    level, anchorPlayer, config, level.getRandom());
            if (anchor == null) {
                patrolPlacementFailures++;
                // Throttled: see ANCHOR_FAILURE_LOG_EVERY. A failure here is usually "the arena
                // has no standable ground", which is a property of the map, not of this pass -
                // repeating it 20 times a minute tells the reader nothing new.
                if (patrolPlacementFailures == 1L
                        || patrolPlacementFailures % ANCHOR_FAILURE_LOG_EVERY == 0L) {
                    HD2Enemies.logger().info(
                            "[HD2Enemies][Encounter] no standable ground for a patrol within {} "
                                    + "blocks of {} ({} failure(s) so far) - check the arena, or "
                                    + "/hd2enemy encounter status",
                            PatrolSpawnGeometry.describeConfigured(
                                    config.patrolSpawnMinDistance(),
                                    config.patrolSpawnMaxDistance()),
                            anchorPlayer.getName().getString(), patrolPlacementFailures);
                }
                continue;
            }
            if (!anchor.band().isConfigured()) {
                usedFallbackRing = true;
                if (!loggedRingFallback) {
                    loggedRingFallback = true;
                    HD2Enemies.logger().info(
                            "[HD2Enemies][Encounter] patrol anchored at {} blocks - the "
                                    + "configured {} had no standable ground near {} "
                                    + "(small arena; see  report section 11)",
                            anchor.band().describe(),
                            PatrolSpawnGeometry.describeConfigured(
                                    config.patrolSpawnMinDistance(),
                                    config.patrolSpawnMaxDistance()),
                            anchorPlayer.getName().getString());
                }
            }
            CompositionSpawnService.Placement placement = spawnEncounter(
                    EncounterType.PATROL, anchor.position(), config.patrolBaseBudget(),
                    nextSeed(EncounterType.PATROL, anchor.position()), SpawnSource.PATROL);
            if (placement.placed()) {
                automaticPatrols.add(placement.group().groupId());
                metrics.recordPatrolSpawned();
            } else {
                patrolPlacementFailures++;
            }
        }
    }

    // ------------------------------------------------------------------ public API

    /**
     * The stable entry point  will call for objective guards
     *.
     *
     * <p>Plans through the composition planner, places through the director, and records the
     * accounting. It does not decide <i>whether</i> an encounter should happen - that is the
     * caller's policy, which is exactly what keeps the objective framework out of this class.
     *
     * @param type       which composition profile to use
     * @param anchor     where the encounter should appear
     * @param baseBudget raw planner threat budget, before difficulty multipliers
     * @param seed       encounter seed; callers wanting reproducibility use
     *                   {@link #nextSeed(EncounterType, Vec3)}
     * @param source     recorded on every spawned member
     */
    public CompositionSpawnService.Placement spawnEncounter(EncounterType type, Vec3 anchor,
                                                           int baseBudget, long seed,
                                                           SpawnSource source) {
        return spawnEncounter(type, anchor, baseBudget, seed, source, false);
    }

    /**
     * @param registerAsAutomaticPatrol true to put the new group under this scheduler's patrol
     *                                  bookkeeping (so it becomes recyclable). Only the
     *                                  automatic patrol path sets this: a debug or objective
     *                                  group must never be recycled by the patrol scheduler.
     */
    public CompositionSpawnService.Placement spawnEncounter(EncounterType type, Vec3 anchor,
                                                           int baseBudget, long seed,
                                                           SpawnSource source,
                                                           boolean registerAsAutomaticPatrol) {
        if (closed || anchor == null) {
            return CompositionSpawnService.Placement.refused(0, 0,
                    closed ? "the director is closed (mission over)" : "no anchor position");
        }
        CompositionPlan plan;
        try {
            plan = spawns.plan(type, baseBudget, seed);
        } catch (IllegalArgumentException e) {
            metrics.recordPlanRefusal();
            HD2Enemies.logger().warn(
                    "[HD2Enemies][Encounter] {} plan refused: {}", type.encounterId(),
                    e.getMessage());
            return CompositionSpawnService.Placement.refused(0, 0,
                    "the planner refused: " + e.getMessage());
        }
        return spawnPlan(type, plan, anchor, seed, source, registerAsAutomaticPatrol);
    }

    /**
     * Places an already-frozen plan.
     *
     * <p>Split out from {@link #spawnEncounter} so a breach can plan once and then place wave by
     * wave without re-planning (section 14) - and so a reload landing mid-breach cannot change
     * what is still to come (section 22).
     */
    public CompositionSpawnService.Placement spawnPlan(EncounterType type, CompositionPlan plan,
                                                       Vec3 anchor, long seed, SpawnSource source,
                                                       boolean registerAsAutomaticPatrol) {
        if (closed || plan == null || anchor == null) {
            return CompositionSpawnService.Placement.refused(0, 0,
                    closed ? "the director is closed (mission over)"
                            : "no plan or no anchor position");
        }
        if (plan.entityCount() <= 0) {
            metrics.recordPlanRefusal();
            HD2Enemies.logger().info(
                    "[HD2Enemies][Encounter] {} plan is empty (encounterSeed={}) - nothing to "
                            + "place", type.encounterId(), seed);
            return CompositionSpawnService.Placement.refused(0, 0,
                    "the planner produced an empty plan (budget too small for this profile)");
        }
        boolean reinforcement = source == SpawnSource.REINFORCEMENT;
        CompositionSpawnService.Placement placement = spawns.spawnNew(
                plan.entries(), anchor, source, reinforcement, false);
        metrics.recordCompleted(placement.accounting());
        if (placement.placed() && type == EncounterType.OBJECTIVE_GUARD
                && source == SpawnSource.MISSION) {
            placement.group().guardAt(director.groupPosition(placement.group()));
        }
        if (placement.placed() && registerAsAutomaticPatrol) {
            automaticPatrols.add(placement.group().groupId());
        }
        logPlacement(type, seed, plan, placement);
        return placement;
    }

    /**
     * Debug spawn with an explicit difficulty and seed.
     *
     * <p>Records its accounting exactly like a production encounter, so a debug run and a real
     * breach produce comparable numbers - and so the reservation/refund path is exercised by the
     * command rather than only by gameplay.
     */
    public CompositionSpawnService.Placement spawnEncounterDebug(EncounterType type, Vec3 anchor,
                                                                 int difficulty, int baseBudget,
                                                                 long seed) {
        if (closed || anchor == null) {
            return CompositionSpawnService.Placement.refused(0, 0,
                    closed ? "the director is closed (mission over)" : "no anchor position");
        }
        CompositionPlan plan;
        try {
            plan = spawns.planWithDifficulty(type, difficulty, baseBudget, seed);
        } catch (IllegalArgumentException e) {
            metrics.recordPlanRefusal();
            HD2Enemies.logger().warn("[HD2Enemies][Encounter] debug {} plan refused: {}",
                    type.encounterId(), e.getMessage());
            return CompositionSpawnService.Placement.refused(0, 0,
                    "the planner refused: " + e.getMessage());
        }
        CompositionSpawnService.Placement placement = spawnPlan(type, plan, anchor, seed,
                SpawnSource.DEBUG, false);
        if (placement.placed()) {
            // Sticky: an operator asked for this group by hand, so the recycle sweep leaves it
            // alone. Everything else the director owns is swept.
            neverRecycle.add(placement.group().groupId());
        }
        return placement;
    }

    /** The one audit line every encounter produces. */
    void logPlacement(EncounterType type, long seed, CompositionPlan plan,
                      CompositionSpawnService.Placement placement) {
        HD2Enemies.logger().info(
                "[HD2Enemies][Encounter] {} encounterSeed={} difficulty={} "
                        + "requestedBudget={} effectiveBudget={} plannedSpecies=[{}] | {} | "
                        + "activeEntities={} activeGroups={}{}",
                type.encounterId(), seed,
                // The PLAN's difficulty, not the mission's. A debug spawn may name a difficulty
                // explicitly (section 17), and the first live-test round printed "difficulty=5"
                // for a command that asked for 10 - the plan was right (effectiveBudget=113) and
                // the log line was lying, which is worse than useless during a test.
                plan.difficulty(),
                plan.requestedBudget(), plan.effectiveBudget(),
                CompositionSpawnService.describe(plan.entries()),
                placement.accounting().describe(),
                director.budget().activeTerminids(), director.budget().activeGroups(),
                placement.refusalReason() == null ? ""
                        : " | refused: " + placement.refusalReason());
    }
}
