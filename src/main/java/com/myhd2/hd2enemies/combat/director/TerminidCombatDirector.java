package com.myhd2.hd2enemies.combat.director;

import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.combat.encounter.EncounterMetrics;
import com.myhd2.hd2enemies.combat.encounter.EncounterType;
import com.myhd2.hd2enemies.combat.encounter.MissionCombatContext;
import com.myhd2.hd2enemies.combat.group.CallState;
import com.myhd2.hd2enemies.combat.group.GroupManager;
import com.myhd2.hd2enemies.combat.group.GroupState;
import com.myhd2.hd2enemies.combat.group.PatrolManager;
import com.myhd2.hd2enemies.combat.group.TerminidGroup;
import com.myhd2.hd2enemies.combat.group.ThreatManager;
import com.myhd2.hd2enemies.combat.swarm.SwarmControl;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.entity.terminid.WarriorEntity;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Strategic brain for Terminid combat, scoped to one {@link ServerLevel}
 * (task sections 5, 65, 78).
 * <p>
 * Scoping to a level rather than a static singleton gives mission isolation for free:
 * the Destroyer has no {@code mission_*} world, so it never runs combat AI, and a
 * mission's director dies with its world. No cross-module dependency is needed.
 * <p>
 * <b>Tick budget.</b> {@link #tick()} is called every server tick but does almost
 * nothing most of the time - the real work happens on the strategic interval and is
 * staggered across groups, so no two groups decide on the same tick. Individual
 * Warriors keep their own vanilla AI tick; this layer never drives movement directly.
 * <p>
 * <b>Authority.</b> Everything here is server-side. Detection, target selection, caller
 * choice and breach decisions are never made on the client.
 */
public final class TerminidCombatDirector {

    /** How many group decisions are spread across the strategic interval. */
    private static final int DECISION_PHASES = 2;

    /** Bounded candidate search when placing a patrol group (task section 34). */
    private static final int SPAWN_PLACEMENT_ATTEMPTS = 16;

    /**
     * Outer radius of the ring a group's members are laid out on.
     *
     * <p>Named rather than inline so the refusal message ("no standable ground within N blocks")
     * cannot drift away from what {@code findSpawnPos} actually does.
     */
    private static final double SPAWN_PLACEMENT_RADIUS = 4.5D;

    private final ServerLevel level;
    private final UUID missionId;

    /**
     * Mission combat context captured at creation.
     *
     * <p><b>Immutable for the life of the mission on purpose.</b> A reload may change the
     * composition profiles, but it must never quietly move a running mission from difficulty 5
     * to difficulty 10 - every encounter already planned was planned under the old number, and
     * the new encounters have to stay comparable with them.
     */
    private final MissionCombatContext combatContext;

    private final GroupManager groupManager = new GroupManager();
    private final SwarmControl swarm = new SwarmControl();
    private final SpawnBudget budget;
    private final ReinforcementManager reinforcement;

    /** Production bridge to the composition planner (section 12). */
    private final CompositionSpawnService spawns;

    /** Automatic patrol scheduling and recycling (sections 8-11). */
    private final EncounterScheduler encounters;

    /** POI landmark garrisons spawned once per mission attempt (Q8). */
    private final java.util.Set<String> spawnedPoiGarrisons = new java.util.HashSet<>();
    private long nextPoiCheckTick;

    /** Mission-wide gate so several groups cannot open breaches at once (task section 58). */
    private long lastSuccessfulCallTick = Long.MIN_VALUE;

    private boolean closed;
    private long lastAudioAlertTick = -1000L;
    private long nextInvestigationTick;
    private Vec3 pendingGunfire;

    public TerminidCombatDirector(ServerLevel level, UUID missionId) {
        this(level, missionId, null);
    }

    /**
     * @param context mission combat context, or null to derive the POC fallback from the
     *                mission id. Passing null is not "no difficulty": a mission world always
     *                gets a difficulty, it is just marked as a POC fallback so no log line can
     *                be mistaken for real mission data (section 6)
     */
    public TerminidCombatDirector(ServerLevel level, UUID missionId, MissionCombatContext context) {
        this.level = level;
        this.combatContext = context != null ? context
                : (missionId == null ? null : MissionCombatContext.poc(missionId,
                        CombatConfigLoader.current().encounters().missionDifficultyFallback()));
        this.missionId = missionId != null ? missionId
                : (this.combatContext == null ? null : this.combatContext.missionId());
        this.budget = new SpawnBudget(CombatConfigLoader.current().maxActiveTerminids(),
                CombatConfigLoader.current().maxActiveGroups(),
                CombatConfigLoader.current().maxReinforcementTerminids());
        this.reinforcement = new ReinforcementManager(this);
        this.spawns = new CompositionSpawnService(this);
        this.encounters = new EncounterScheduler(this, this.spawns);
    }

    // ------------------------------------------------------------------ accessors

    public ServerLevel level() {
        return level;
    }

    public UUID missionId() {
        return missionId;
    }

    public GroupManager groups() {
        return groupManager;
    }

    public SwarmControl swarm() { return swarm; }

    public SpawnBudget budget() {
        return budget;
    }

    public ReinforcementManager reinforcement() {
        return reinforcement;
    }

    /** Mission combat context: difficulty and seed for every planner call (section 6). */
    public MissionCombatContext combatContext() {
        return combatContext;
    }

    /** The planner bridge, for the debug commands and for the breach path. */
    public CompositionSpawnService spawns() {
        return spawns;
    }

    /** Automatic encounter scheduling: patrol maintenance and recycling (sections 8-11). */
    public EncounterScheduler encounters() {
        return encounters;
    }

    public EncounterMetrics metrics() {
        return encounters.metrics();
    }

    /**
     * The stable encounter entry point  will call (section 18).
     *
     * <p>{@code spawnEncounter(encounterProfile, anchor, baseBudget, seed, source)} - including
     * {@code objective_guard}, which this task only has to make reachable.
     */
    public CompositionSpawnService.Placement spawnEncounter(EncounterType type, Vec3 anchor,
                                                            int baseBudget, long seed,
                                                            SpawnSource source) {
        return encounters.spawnEncounter(type, anchor, baseBudget, seed, source);
    }

    /** The next reproducible encounter seed for an anchor, advancing the mission serial. */
    public long nextEncounterSeed(EncounterType type, Vec3 anchor) {
        return encounters.nextSeed(type, anchor);
    }

    public boolean isClosed() {
        return closed;
    }

    // ------------------------------------------------------------------ tick

    /**
     * Entry point, called once per server tick by the director registry.
     */
    public void tick() {
        if (closed) {
            return;
        }
        long now = level.getGameTime();
        CombatConfig config = CombatConfigLoader.current();

        // Breach waves have their own short cadence and must keep running even between
        // strategic passes, otherwise a wave delay would stretch unpredictably.
        reinforcement.tick(now);

        // Call-window advancement runs EVERY tick, not on the strategic cadence.
        // It is state progression, not a strategic decision: at 20-tick granularity the
        // 32-tick window would complete anywhere between tick 32 and 52, and killing a
        // caller would take up to a second to register as an interrupt.
        boolean calling = false;
        for (TerminidGroup group : groupManager.snapshot()) {
            if (swarm.enabled() && group.state() == GroupState.COMBAT) {
                int refresh = Math.max(4, config.targetRefreshInterval());
                if (Math.floorMod(now + group.groupId().hashCode(), refresh) == 0)
                    swarm.distribute(level, groupManager, group, config, now);
            }
            // A call already in progress must still finish or be interrupted if sight is lost.
            if (group.state() == GroupState.COMBAT || (swarm.enabled()
                    && group.state() == GroupState.SEARCHING && group.callState() == CallState.CALLING)) {
                reinforcement.tickCall(group, now, config);
                calling |= group.callState() == CallState.CALLING;
            }
        }
        reinforcement.updateInvasion(calling, now);
        swarm.tick(level, groupManager, now);

        if (now % Math.max(1, config.strategicTickInterval()) != 0) {
            return;
        }

        if (pendingGunfire != null) {
            Vec3 source = pendingGunfire;
            pendingGunfire = null;
            PatrolManager.investigate(level, groupManager, source, config);
        }

        // Report high-level squad combat state for adaptive music (once every 20 ticks).
        if (now % 20 == 0) {
            int combat = groupManager.countInState(GroupState.COMBAT);
            int suspicious = groupManager.countInState(GroupState.SUSPICIOUS);
            int searching = groupManager.countInState(GroupState.SEARCHING);
            var kind = combat > 0 ? com.myhd2.hd2weapons.audio.CombatAudioEvent.Kind.COMBAT
                    : (suspicious > 0 || searching > 0) ? com.myhd2.hd2weapons.audio.CombatAudioEvent.Kind.ALERT
                    : com.myhd2.hd2weapons.audio.CombatAudioEvent.Kind.CALM;
            boolean triggerCue = false;
            if (kind == com.myhd2.hd2weapons.audio.CombatAudioEvent.Kind.ALERT && lastAudioAlertTick + 160L < now) {
                lastAudioAlertTick = now;
                triggerCue = true;
            }
            net.minecraft.world.phys.Vec3 origin = net.minecraft.world.phys.Vec3.ZERO;
            if (kind != com.myhd2.hd2weapons.audio.CombatAudioEvent.Kind.CALM) {
                for (TerminidGroup g : groupManager.snapshot()) {
                    if (g.state() == GroupState.COMBAT || g.state() == GroupState.SUSPICIOUS) {
                        var anchor = g.lastKnownTargetPos();
                        if (anchor != null) { origin = anchor; break; }
                    }
                }
            }
            net.neoforged.neoforge.common.NeoForge.EVENT_BUS.post(
                    new com.myhd2.hd2weapons.audio.CombatAudioEvent(level, kind, origin, triggerCue));
        }

        int phase = (int) ((now / Math.max(1, config.strategicTickInterval()))
                % DECISION_PHASES);
        List<TerminidGroup> snapshot = groupManager.snapshot();
        for (int i = 0; i < snapshot.size(); i++) {
            // Stagger: only groups in this phase make a decision this pass.
            if (i % DECISION_PHASES != phase) {
                continue;
            }
            TerminidGroup group = snapshot.get(i);
            if (group.isEmpty() || group.state().isTerminal()) {
                continue;
            }
            decide(group, now, config);
        }

        // Automatic encounters run on their own, much slower cadence.
        // Placed after the group decisions so a pass that recycles a patrol and one that creates
        // a replacement happen in the same order every time, which keeps the logs readable.
        encounters.tick(now, config.encounters());
        spawnPoiGarrisons(now);

        // Backstop BEFORE the empty-group sweep, so a group whose members all vanished is
        // dissolved by the same pass that releases their slots.
        reconcileMembers();
        reapEmptyGroups();
    }

    private void decide(TerminidGroup group, long now, CombatConfig config) {
        group.setLastDecisionTick(now);

        // Safety net: a group must never sit leaderless. This also repairs groups whose
        // leader was removed through a path that missed the reassignment hook.
        UUID leaderId = group.leaderUuid();
        if (leaderId == null || !group.contains(leaderId)) {
            UUID promoted = group.promoteNewLeader();
            if (promoted != null) {
                logGroup(group, "had no valid leader - promoted {}",
                        promoted.toString().substring(0, 8));
            }
        }

        switch (group.state()) {
            case PATROL -> decidePatrol(group, now, config);
            case SUSPICIOUS -> decideSuspicious(group, now, config);
            case COMBAT -> decideCombat(group, now, config);
            case SEARCHING -> decideSearching(group, now, config);
            case DEFEATED -> {
                // handled by reapEmptyGroups
            }
        }
    }

    // ------------------------------------------------------------------ PATROL

    private void decidePatrol(TerminidGroup group, long now, CombatConfig config) {
        // Sample before selecting the next step, including after a leader change.
        Vec3 leaderPos = positionOf(group.leaderUuid());
        if (leaderPos != null) group.noteLeaderPos(leaderPos, now);
        boolean stuck = leaderPos != null && now - group.lastLeaderMoveTick() > 200L;
        if (group.patrolTarget() == null || stuck) {
            Vec3 target = PatrolManager.pickPatrolTarget(group, level, level.getRandom());
            if (target != null) group.setPatrolTarget(target);
            if (stuck) group.setLastLeaderMoveTick(now);
        }

        if (now - group.lastDetectionTick() < config.detectionInterval()) {
            return;
        }
        group.setLastDetectionTick(now);

        Sighting contact = scanForPlayers(group, config);
        ServerPlayer spotted = contact.player();
        if (spotted == null) {
            return;
        }

        // Edge of perception -> confirm first; dead centre -> straight to combat.
        group.rememberTargetPos(spotted.position(), now);
        group.addThreat(spotted.getUUID(), ThreatManager.THREAT_SPOTTED);
        group.setTargetPlayerUuid(spotted.getUUID());

        double immediate = config.closeDetectionRange() * 2.0D;
        if (contact.distanceSqr() <= immediate * immediate) {
            enterCombat(group, now, spotted);
        } else if (group.transitionTo(GroupState.SUSPICIOUS, now)) {
            logGroup(group, "PATROL -> SUSPICIOUS target={}", spotted.getUUID());
        }
    }

    // ------------------------------------------------------------------ SUSPICIOUS

    private void decideSuspicious(TerminidGroup group, long now, CombatConfig config) {
        ServerPlayer spotted = scanForPlayers(group, config).player();
        if (spotted != null) {
            group.rememberTargetPos(spotted.position(), now);
            group.addThreat(spotted.getUUID(), ThreatManager.THREAT_SPOTTED);
            group.setTargetPlayerUuid(spotted.getUUID());
            enterCombat(group, now, spotted);
            return;
        }
        // Nothing confirmed within the window - give up and resume patrol.
        if (group.ticksInState(now) >= config.suspiciousTicks()) {
            group.clearThreat();
            group.setTargetPlayerUuid(null);
            group.transitionTo(GroupState.PATROL, now);
        }
    }

    // ------------------------------------------------------------------ COMBAT

    private void decideCombat(TerminidGroup group, long now, CombatConfig config) {
        // Losing every visible contact hands the frozen last-known position to SEARCHING.
        if (swarm.distribute(level, groupManager, group, config, now)) return;
        ServerPlayer target = currentTarget(group);

        // Target invalid (disconnected / dead / left the level) - drop it and search.
        if (target == null) {
            if (group.targetPlayerUuid() != null) {
                logGroup(group, "target lost (invalid uuid) -> SEARCHING");
                group.removeThreat(group.targetPlayerUuid());
                group.setTargetPlayerUuid(null);
            }
            clearMemberTargets(group);
            group.transitionTo(GroupState.SEARCHING, now);
            return;
        }

        // Refresh last-known position whenever the target is actually visible.
        if (hasLineOfSight(group, target, config)) {
            group.rememberTargetPos(target.position(), now);
        }

        // Shared target (task sections 20, 24): the group decides, individuals receive.
        // This is the core of the task - without it each Warrior would pick its own
        // player and the squad would scatter across different targets.
        pushTargetToMembers(group, target);

        // Leash: do not chase across the map (task section 52).
        Vec3 anchor = group.patrolCenter();
        if (anchor != null && target.position().distanceTo(anchor) > config.combatLeash()) {
            logGroup(group, "leash exceeded -> SEARCHING");
            clearMemberTargets(group);
            group.transitionTo(GroupState.SEARCHING, now);
            return;
        }

        // NOTE: the reinforcement call window is advanced every tick in tick(), not
        // here - see the comment there for why the strategic cadence is too coarse.
    }

    // ------------------------------------------------------------------ SEARCHING

    private void decideSearching(TerminidGroup group, long now, CombatConfig config) {
        ServerPlayer spotted = scanForPlayers(group, config).player();
        if (spotted != null) {
            // Reacquire skips SUSPICIOUS entirely (task section 98).
            group.rememberTargetPos(spotted.position(), now);
            group.addThreat(spotted.getUUID(), ThreatManager.THREAT_SPOTTED);
            group.setTargetPlayerUuid(spotted.getUUID());
            enterCombat(group, now, spotted);
            return;
        }
        if (group.ticksInState(now) >= config.searchTicks()) {
            // Disengage: wipe the encounter so the next contact can call again
            // (task section 51).
            clearMemberTargets(group);
            group.clearEngagement();
            group.transitionTo(GroupState.PATROL, now);
            logGroup(group, "SEARCHING -> PATROL (disengaged)");
        }
    }

    /** Drops every member's attack target - used when a group stops hunting. */
    private void clearMemberTargets(TerminidGroup group) {
        for (UUID memberId : group.memberIds()) {
            Entity entity = entityOf(memberId);
            if (entity instanceof TerminidEntity terminid
                    && terminid.getTarget() != null
                    && !terminid.hasDebugDuelTarget()) {
                // Bile Titan manages its own 104-block persistent hunt leash; don't yank it off an active prey.
                var t = terminid.getTarget();
                if (terminid instanceof com.myhd2.hd2enemies.entity.terminid.BileTitanEntity titan
                        && t.isAlive()
                        && !(t instanceof net.minecraft.world.entity.player.Player p && (p.isSpectator() || p.isCreative()))
                        && titan.distanceTo(t) <= com.myhd2.hd2enemies.entity.terminid.BileTitanEntity.AI_LEASH) {
                    continue;
                }
                terminid.setTarget(null);
                terminid.getNavigation().stop();
            }
        }
    }

    // ------------------------------------------------------------------ helpers

    private void enterCombat(TerminidGroup group, long now, ServerPlayer target) {
        if (group.transitionTo(GroupState.COMBAT, now)) {
            // Tag with the group id: a bare "[Director] -> COMBAT" cannot tell you
            // WHICH group engaged, which makes log auditing guesswork.
            logGroup(group, "-> COMBAT target={}", target.getUUID());
        }
        pushTargetToMembers(group, target);
    }

    /**
     * Hands the group's shared target to every living member (task section 24).
     * <p>
     * Members that are mid-call or dying keep their own state - a caller should not
     * suddenly turn and charge.
     */
    private void pushTargetToMembers(TerminidGroup group, ServerPlayer target) {
        if (target == null) {
            return;
        }
        for (UUID memberId : group.memberIds()) {
            Entity entity = entityOf(memberId);
            if (!(entity instanceof TerminidEntity terminid) || !terminid.isAlive()) {
                continue;
            }
            if (terminid.isCallingReinforcement() || terminid.hasDebugDuelTarget()) {
                continue;
            }
            if (terminid instanceof com.myhd2.hd2enemies.entity.terminid.BileTitanEntity titan) {
                // Bile Titan does not omnisciently lock onto a distant shooter via group alert:
                // lock directly only if it can already spot the player; otherwise search along hit direction.
                if (titan.getTarget() == null) {
                    if (titan.canSpotTarget(target)) {
                        titan.setTarget(target);
                    } else {
                        titan.alertFromHitDirection(target.position());
                    }
                }
                continue;
            }
            if (terminid.getTarget() != target) {
                terminid.setTarget(target);
            }
        }
    }

    /**
     * One detection scan: nearest visible player within range.
     * <p>
     * Distance and line of sight only - no sound, light or crouch model in v1
     * (task section 17). Inside {@code closeDetectionRange} line of sight is waived,
     * so a Warrior cannot be stood next to while "hidden" behind a fence post.
     */
    private Sighting scanForPlayers(TerminidGroup group, CombatConfig config) {
        double range = config.detectionRange();
        double close = config.closeDetectionRange();
        double leash = config.combatLeash();
        boolean seeking = swarm.enabled() && group.state() == GroupState.SEARCHING;
        Vec3 anchor = group.patrolCenter();
        ServerPlayer best = null;
        double bestSqr = Double.POSITIVE_INFINITY;
        // Same mission roster as SwarmControl. No entity queries or chunk loads; the
        // same living observer must supply both range and sight, even for stragglers.
        for (ServerPlayer player : level.players()) {
            if (player.isRemoved() || !com.myhd2.hd2weapons.combat.DeploymentStatus.available(player)
                    || (anchor != null && player.position().distanceToSqr(anchor) > leash * leash)) continue;
            for (UUID id : group.memberIds()) {
                if (!(entityOf(id) instanceof TerminidEntity observer) || !observer.isAlive()
                        || observer.isDying()) continue;
                double d2 = observer.distanceToSqr(player);
                Detection check = Detection.check(d2, bestSqr, range, close, seeking);
                if (check == Detection.SKIP || (check == Detection.REQUIRE_SIGHT
                        && !observer.hasLineOfSight(player))) continue;
                best = player;
                bestSqr = d2;
            }
        }
        return new Sighting(best, bestSqr);
    }

    private record Sighting(ServerPlayer player, double distanceSqr) {}

    enum Detection {
        SKIP, REQUIRE_SIGHT, CLOSE;

        static Detection check(double d2, double bestSqr, double range, double close, boolean seeking) {
            if (d2 >= bestSqr || d2 > range * range) return SKIP;
            return !seeking && d2 <= close * close ? CLOSE : REQUIRE_SIGHT;
        }
    }

    /** Line of sight from the nearest living member's eyes to the player. */
    private boolean hasLineOfSight(TerminidGroup group, ServerPlayer player,
                                   CombatConfig config) {
        for (UUID memberId : group.memberIds()) {
            Entity member = entityOf(memberId);
            if (member instanceof TerminidEntity terminid && terminid.isAlive()) {
                if (terminid.hasLineOfSight(player)) {
                    return true;
                }
            }
        }
        return false;
    }

    private ServerPlayer currentTarget(TerminidGroup group) {
        UUID uuid = group.targetPlayerUuid();
        if (uuid == null) {
            return null;
        }
        ServerPlayer player = level.getServer().getPlayerList().getPlayer(uuid);
        if (player == null || player.level() != level
                || !com.myhd2.hd2weapons.combat.DeploymentStatus.available(player)) {
            return null;
        }
        return player;
    }

    private Vec3 positionOf(UUID memberUuid) {
        Entity entity = entityOf(memberUuid);
        return entity == null ? null : entity.position();
    }

    private Entity entityOf(UUID uuid) {
        if (uuid == null) {
            return null;
        }
        return level.getEntity(uuid);
    }

    // ------------------------------------------------------------------ spawn

    /**
     * The single sanctioned way to create a Terminid group (task section 41).
     * <p>
     * Reserves budget first, so a group that would exceed a cap is refused before any
     * entity exists.
     *
     * @return the new group, or null if budget refused or no member could be placed
     */
    public TerminidGroup spawnGroup(Vec3 centre, int count, SpawnSource source,
                                    boolean reinforcementGroup) {
        return spawnGroup(centre, count, source, reinforcementGroup, false);
    }

    /**
     * Species-aware spawn.
     * <p>
     * The composition of a reinforcement wave is currently 100% Warrior, so every existing
     * caller keeps working through the overload above - but the pipeline underneath now takes
     * a species id, which is what makes a mixed wave (Scavengers screening, a Hive Guard
     * anchoring) a data change rather than a rewrite of this class.
     */
    public TerminidGroup spawnGroup(Vec3 centre, int count, net.minecraft.resources
            .ResourceLocation speciesId, SpawnSource source, boolean reinforcementGroup) {
        return spawnGroup(centre, count, speciesId, source, reinforcementGroup, false);
    }

    /**
     * @param budgetAlreadyReserved true when the caller has already reserved capacity
     *                              (breach waves do this up front so a breach either
     *                              happens completely or not at all)
     */
    public TerminidGroup spawnGroup(Vec3 centre, int count, SpawnSource source,
                                    boolean reinforcementGroup, boolean budgetAlreadyReserved) {
        // Default composition: the Warrior. Kept as an overload so the breach and
        // reinforcement paths did not have to change in the same commit as the refactor.
        return spawnGroup(centre, count, DEFAULT_SPECIES, source, reinforcementGroup,
                budgetAlreadyReserved);
    }

    public TerminidGroup spawnGroup(Vec3 centre, int count, net.minecraft.resources
            .ResourceLocation speciesId, SpawnSource source, boolean reinforcementGroup,
                                    boolean budgetAlreadyReserved) {
        if (closed || count <= 0) {
            return null;
        }
        boolean isReinforcement = source == SpawnSource.REINFORCEMENT || reinforcementGroup;
        if (!budgetAlreadyReserved && !budget.tryReserve(count, 1, isReinforcement)) {
            log("spawn refused by budget ({}) source={}", budget.describe(), source);
            return null;
        }

        TerminidGroup group = groupManager.create(missionId,
                level.dimension().location().toString(), centre, reinforcementGroup,
                level.getGameTime());

        int placed = placeMembers(group, centre, count, speciesId, source);

        return finishSpawn(group, count, placed, source, isReinforcement);
    }

    /**
     * Adds members to an EXISTING group (reinforcement waves 2+).
     * <p>
     * A breach must produce ONE group, not one per wave: {@code maxActiveGroups} is a
     * small cap, and spending a group slot per wave would exhaust the budget after two
     * calls.
     * <p>
     * <b>Precondition:</b> the caller has already reserved budget for these members.
     * This method converts the reservation, it does not create one - see
     * {@link #placeMembers} and {@code BugBreach}, which reserves the whole wave plan
     * up front.
     *
     * @return true if at least one member was placed
     */
    /**
     * Adds a MIXED set of members to an existing group (reinforcement waves 2+).
     * <p>
     * Mirrors {@link #addMembersToGroup} but takes a species plan instead of one species,
     * and lays the entries out around one shared ring so the species interleave rather
     * than stacking - the same reason {@link #spawnMixedGroup} passes an index offset.
     *
     * @return true when at least one member was placed
     */
    public boolean addMixedMembersToGroup(TerminidGroup group, Vec3 centre,
                                          java.util.List<SpawnEntry> plan, SpawnSource source,
                                          boolean budgetAlreadyReserved) {
        return addMixedMembersTracked(group, centre, plan, source, budgetAlreadyReserved).placed();
    }

    /**
     * What one spawn call actually did.
     *
     * <p>Exists because "planned 24 / placed 21" is a legitimate outcome and the missing three
     * have to be attributable: they cost composition budget, they occupied runtime reservation
     * until the call resolved, and they are neither an error nor a silent success.
     *
     * @param group           the group created or joined, or null when nothing landed
     * @param plannedEntities entities this call was asked for
     * @param placedEntities  entities that reached the world
     * @param placedBySpecies per-species placed counts, keyed by species id
     * @param refusalReason   <b>why</b> nothing landed - the named cap and its numbers, or the
     *                        placement failure. Null when something was placed. Without it the
     *                        caller can only say "budget, placement or empty plan", which is
     *                        three different causes behind one sentence
     */
    public record SpawnOutcome(TerminidGroup group, int plannedEntities, int placedEntities,
                               Map<String, Integer> placedBySpecies, String refusalReason) {

        public static SpawnOutcome refused(int planned, String reason) {
            return new SpawnOutcome(null, planned, 0, Map.of(), reason);
        }

        public boolean placed() {
            return group != null && placedEntities > 0;
        }
    }

    /**
     * Species-aware mixed join that reports what it placed.
     *
     * <p>Same body as the boolean version, which now delegates here, so the two cannot drift on
     * how they account for the runtime budget.
     */
    public SpawnOutcome addMixedMembersTracked(TerminidGroup group, Vec3 centre,
                                               java.util.List<SpawnEntry> plan,
                                               SpawnSource source,
                                               boolean budgetAlreadyReserved) {
        int total = 0;
        if (plan != null) {
            for (SpawnEntry e : plan) {
                total += Math.max(0, e.count());
            }
        }
        if (closed || group == null || plan == null || plan.isEmpty() || total <= 0) {
            if (budgetAlreadyReserved && total > 0) {
                // Same contract as the new-group path: a pre-reserved wave that places nothing
                // is handed back in full, exactly once.
                budget.release(total, 0);
            }
            return SpawnOutcome.refused(total,
                    group == null ? "the group no longer exists" : "the wave plan is empty");
        }
        boolean isReinforcement = source == SpawnSource.REINFORCEMENT;
        if (!budgetAlreadyReserved) {
            String refusal = budget.explain(total, 0, isReinforcement);
            if (refusal != null) {
                log("mixed join refused by budget ({}) - {}", budget.describe(), refusal);
                return SpawnOutcome.refused(total, refusal);
            }
            budget.tryReserve(total, 0, isReinforcement);
        }
        Map<String, Integer> placedBySpecies = new LinkedHashMap<>();
        int placed = 0;
        for (SpawnEntry entry : plan) {
            if (entry.count() <= 0) {
                continue;
            }
            placed += placeMembers(group, centre, entry.count(), entry.speciesId(), source,
                    placed, total, placedBySpecies);
        }
        if (placed == 0) {
            budget.release(total, 0);
            log("mixed join produced no entities - reservation released");
            return SpawnOutcome.refused(total,
                    "no member could be placed near (" + String.format("%.0f, %.0f, %.0f",
                            centre.x, centre.y, centre.z) + ")");
        }
        if (placed < total) {
            budget.release(total - placed, 0);
        }
        budget.commit(placed, 0, isReinforcement);
        HD2Enemies.logger().info(
                "[HD2Enemies] group {} reinforced with {} mixed member(s) (budget: {})",
                group.shortId(), placed, budget.describe());
        return new SpawnOutcome(group, total, placed, placedBySpecies, null);
    }

    public boolean addMembersToGroup(TerminidGroup group, Vec3 centre, int count,
                                     SpawnSource source, boolean budgetAlreadyReserved) {
        if (closed || group == null || count <= 0) {
            return false;
        }
        boolean isReinforcement = source == SpawnSource.REINFORCEMENT;
        if (!budgetAlreadyReserved
                && !budget.tryReserve(count, 0, isReinforcement)) {
            log("join refused by budget ({})", budget.describe());
            return false;
        }
        int placed = placeMembers(group, centre, count, DEFAULT_SPECIES, source);
        if (placed < count) {
            budget.release(count - placed, 0);
        }
        if (placed > 0) {
            budget.commit(placed, 0, isReinforcement);
        }
        return placed > 0;
    }

    /** Shared placement loop. Reserves nothing - callers own the reservation. */
    /**
     * Creates the members of a group through the species factory.
     * <p>
     * This method used to say {@code new WarriorEntity(...)} outright, which meant the only
     * way to spawn a different creature was to edit the director. It now asks
     * {@link com.myhd2.hd2enemies.data.TerminidSpeciesRegistry} for whatever species the
     * caller named - the same path {@code /summon} uses, so a creature that spawns here
     * spawns there and vice versa.
     */
    private int placeMembers(TerminidGroup group, Vec3 centre, int count,
                             net.minecraft.resources.ResourceLocation speciesId,
                             SpawnSource source) {
        return placeMembers(group, centre, count, speciesId, source, 0, count);
    }

    /**
     * Creates {@code count} members of one species, positioned as slots
     * {@code [indexOffset, indexOffset + count)} of a ring of {@code totalCount}.
     * <p>
     * The offset/total split exists so a MIXED group can lay its species out around one
     * shared ring. Placing each species with its own {@code total = count} would stack them
     * on top of each other, since slot 0 of every species would land at the same angle.
     */
    private int placeMembers(TerminidGroup group, Vec3 centre, int count,
                             net.minecraft.resources.ResourceLocation speciesId,
                             SpawnSource source, int indexOffset, int totalCount) {
        return placeMembers(group, centre, count, speciesId, source, indexOffset, totalCount, null);
    }

    /**
     * @param placedBySpecies optional accumulator, keyed by species id. Null when the caller
     *                        does not need per-species accounting (the legacy single-species
     *                        paths). This is what lets an encounter report <i>which</i> species
     *                        failed to place rather than only how many entities did
     */
    private int placeMembers(TerminidGroup group, Vec3 centre, int count,
                             net.minecraft.resources.ResourceLocation speciesId,
                             SpawnSource source, int indexOffset, int totalCount,
                             Map<String, Integer> placedBySpecies) {
        int placed = 0;
        for (int i = 0; i < count; i++) {
            Vec3 pos = findSpawnPos(centre, indexOffset + i, totalCount);
            if (pos == null) {
                continue;
            }
            com.myhd2.hd2enemies.entity.TerminidEntity member =
                    com.myhd2.hd2enemies.data.TerminidSpeciesRegistry.spawn(level, speciesId,
                            pos, level.getRandom().nextFloat() * 360.0F,
                            net.minecraft.world.entity.MobSpawnType.EVENT);
            if (member == null) {
                continue;
            }
            member.setSpawnSource(source);
            // 🔴 , 2026-10-03 live test: the DIRECTOR owns when one of its
            // creatures leaves the world, not vanilla despawning.
            //
            // Terminids are Monsters, so vanilla removes any of them that is more than 128
            // blocks from the nearest player (Mob.checkDespawn). That radius sits just OUTSIDE
            // the recycle radius (112), which meant the designed path - idle, out of range, past
            // the grace period, no kill credit - could essentially never run: a player who flew
            // or teleported away crossed 128 before the 60 s grace elapsed, and the group was
            // removed by vanilla with the log reading "defeated" and the recycled counter stuck
            // at 0. Verified on the live server: two forceloaded (so definitely not chunk
            // unloaded) patrols vanished in the same second, 583 blocks from the player.
            //
            // Marking them persistent makes the director's own sweep the only thing that removes
            // a distant group. The pairing matters: this is only safe because the sweep now
            // covers EVERY group the director owns (see EncounterScheduler.recycleGroups) - with
            // the old patrol-only sweep a stranded breach group would have become permanent.
            //
            // Not applied to /summon: a creature an operator spawned by hand keeps vanilla
            // behaviour unless it went through a director encounter.
            member.setPersistenceRequired();
            if (source == SpawnSource.REINFORCEMENT) {
                // Task section 77: a breach must not instantly delete a player standing on
                // it. This used to be a bare mute - the note here read "no emergence
                // animation exists". One does now (HD2's 出土), so the same window also
                // hands the rig to the emergence clip: the animation and the invulnerability
                // are one timer instead of two that can drift apart.
                int window = CombatConfigLoader.current().spawnProtectionTicks();
                member.applySpawnProtection(window);
                member.beginEmergence(window);
            }
            member.setGroupId(group.groupId());
            groupManager.addMember(group, member.getUUID());
            placed++;
            if (placedBySpecies != null) {
                placedBySpecies.merge(speciesId.toString(), 1, Integer::sum);
            }
        }
        return placed;
    }

    /**
     * One species' share of a mixed composition.
     *
     * @param speciesId a registered species id
     * @param count     how many of it to place
     */
    public record SpawnEntry(net.minecraft.resources.ResourceLocation speciesId, int count) {
    }

    /**
     * Spawns ONE group containing several species (task sections 91-92).
     * <p>
     * Mixed composition is the whole reason the species registry exists: before it, a group
     * was a {@code List<WarriorEntity>} by construction and "a Scavenger screening for a
     * Hive Guard" was not expressible. Now it is a list of {@link SpawnEntry}.
     * <p>
     * Order matters only for placement - entries are laid out around the same ring in the
     * order given, so listing the screening species first puts it in front.
     *
     * @return the group, or null when the budget refused or nothing could be placed
     */
    public TerminidGroup spawnMixedGroup(Vec3 centre, List<SpawnEntry> plan, SpawnSource source,
                                         boolean reinforcementGroup) {
        return spawnMixedGroupTracked(centre, plan, source, reinforcementGroup, false).group();
    }

    /**
     * Species-aware mixed spawn that reserves and reports explicitly.
     *
     * <p>This is the production path for every planned encounter: automatic patrols, breach
     * waves, objective guards and the debug commands all land here.
     *
     * @param budgetAlreadyReserved true when the caller has ALREADY reserved the whole
     *                              encounter's runtime capacity. A breach does this once, at
     *                              request time, for its entire frozen plan - which is exactly
     *                              where the old code double-reserved: it reserved the plan and
     *                              then called a spawn method that reserved the wave again,
     *                              leaking the difference for the rest of the mission
     */
    public SpawnOutcome spawnMixedGroupTracked(Vec3 centre, List<SpawnEntry> plan,
                                               SpawnSource source, boolean reinforcementGroup,
                                               boolean budgetAlreadyReserved) {
        int total = 0;
        if (plan != null) {
            for (SpawnEntry entry : plan) {
                if (entry.count() > 0) {
                    total += entry.count();
                }
            }
        }
        if (closed || plan == null || plan.isEmpty() || total <= 0) {
            if (budgetAlreadyReserved && total > 0) {
                // The caller reserved this wave up front. Nothing was placed, so hand the whole
                // wave back - otherwise that reservation would leak for the rest of the mission.
                budget.release(total, 1);
            }
            return SpawnOutcome.refused(total, "the director is closed, or the wave plan is empty");
        }
        boolean isReinforcement = source == SpawnSource.REINFORCEMENT || reinforcementGroup;
        if (!budgetAlreadyReserved) {
            String refusal = budget.explain(total, 1, isReinforcement);
            if (refusal != null) {
                log("mixed spawn refused by budget ({}) source={} - {}", budget.describe(),
                        source, refusal);
                return SpawnOutcome.refused(total, refusal);
            }
            budget.tryReserve(total, 1, isReinforcement);
        }

        TerminidGroup group = groupManager.create(missionId,
                level.dimension().location().toString(), centre, reinforcementGroup,
                level.getGameTime());

        Map<String, Integer> placedBySpecies = new LinkedHashMap<>();
        int placed = 0;
        for (SpawnEntry entry : plan) {
            if (entry.count() <= 0) {
                continue;
            }
            placed += placeMembers(group, centre, entry.count(), entry.speciesId(), source,
                    placed, total, placedBySpecies);
        }

        TerminidGroup result = finishSpawn(group, total, placed, source, isReinforcement);
        String reason = placed > 0 ? null
                : "no member could be placed near (" + String.format("%.0f, %.0f, %.0f",
                        centre.x, centre.y, centre.z)
                        + ") - no standable ground within " + SPAWN_PLACEMENT_RADIUS
                        + " blocks of it";
        return new SpawnOutcome(result, total, placed, placedBySpecies, reason);
    }

    /**
     * Shared tail of every group spawn: release what was not placed, promote a leader, and
     * convert the reservation. Factored out so a mixed spawn and a single-species spawn
     * cannot drift apart in how they account for the budget - the kind of difference that
     * shows up as a slow leak rather than an error.
     */
    private TerminidGroup finishSpawn(TerminidGroup group, int planned, int placed,
                                      SpawnSource source, boolean isReinforcement) {
        if (placed == 0) {
            groupManager.remove(group);
            budget.release(planned, 1);
            log("spawn produced no entities - reservation released");
            return null;
        }
        if (placed < planned) {
            budget.release(planned - placed, 0);
        }
        group.promoteNewLeader();
        budget.commit(placed, 1, isReinforcement);
        HD2Enemies.logger().info(
                "[HD2Enemies] group {} created ({} members, source={}, budget: {})",
                group.shortId(), placed, source, budget.describe());
        return group;
    }

    /**
     * Default species for callers that do not name one.
     * <p>
     * The Warrior, because that is what the current reinforcement composition is. When mixed
     * waves arrive this becomes a per-wave plan rather than a constant - see the 0005E
     * report's note on {@code List<SpawnEntry>}.
     */
    public static final net.minecraft.resources.ResourceLocation DEFAULT_SPECIES =
            com.myhd2.hd2enemies.entity.terminid.WarriorEntity.SPECIES;

    /** Bounded placement around a centre point; no chunk scanning. */
    private Vec3 findSpawnPos(Vec3 centre, int index, int count) {
        var random = level.getRandom();
        for (int attempt = 0; attempt < SPAWN_PLACEMENT_ATTEMPTS; attempt++) {
            double angle = (Math.PI * 2.0D / Math.max(1, count)) * index
                    + random.nextDouble() * 0.8D;
            double distance = 1.5D + random.nextDouble() * (SPAWN_PLACEMENT_RADIUS - 1.5D);
            double x = centre.x + Math.cos(angle) * distance;
            double z = centre.z + Math.sin(angle) * distance;
            var column = net.minecraft.core.BlockPos.containing(x, centre.y, z);
            if (!level.hasChunkAt(column)) {
                continue;
            }
            var surface = level.getHeightmapPos(
                    net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                    column);
            if (PatrolSpawnController.isStandable(level, surface)) {
                return new Vec3(surface.getX() + 0.5D, surface.getY(), surface.getZ() + 0.5D);
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ events

    /** A member died or was removed from the world (task sections 11, 55). */
    public void onMemberRemoved(UUID memberUuid) {
        if (closed) {
            return;
        }
        TerminidGroup group = groupManager.byMember(memberUuid);
        if (group == null) {
            return;
        }
        boolean wasReinforcement = group.isReinforcementGroup();
        boolean wasCaller = memberUuid.equals(group.reinforcementCaller());
        // Snapshot BEFORE removal: removeMember() nulls leaderUuid when the leader is
        // the one leaving, so comparing afterwards would never match and the
        // reassignment required by task section 14 would silently never run.
        boolean wasLeader = memberUuid.equals(group.leaderUuid());
        swarm.forget(memberUuid);
        groupManager.removeMember(memberUuid);
        budget.releaseTerminid(wasReinforcement);

        if (wasCaller && group.callState() == CallState.CALLING) {
            reinforcement.onCallerLost(group, "death");
        }

        if (group.isEmpty()) {
            // Keep the one reserved group registered between waves. Otherwise a wipe would
            // send the next wave into a detached group whose members can never be accounted.
            if (awaitingNextWave(group)) {
                return;
            }
            group.transitionTo(GroupState.DEFEATED, level.getGameTime());
            groupManager.remove(group);
            budget.releaseGroup();
            HD2Enemies.logger().info("[HD2Enemies] group {} defeated - removed", group.shortId());
            return;
        }
        if (wasLeader) {
            UUID promoted = group.promoteNewLeader();
            HD2Enemies.logger().info(
                    "[HD2Enemies] group {} leader reassigned to {}",
                    group.shortId(), promoted == null ? "-" : promoted.toString().substring(0, 8));
        }
    }

    /**
     * A member took damage from a player (task sections 22-23).
     * <p>
     * Being shot is itself a detection event and is <b>not</b> limited by
     * {@code detectionRange}: a patrol that gets hit from beyond its sight radius must
     * turn and fight, not walk on as if nothing happened. That is the whole point of an
     * ambush being a choice rather than a free kill.
     */
    public void onMemberDamaged(UUID memberUuid, ServerPlayer attacker, float damage) {
        if (closed || attacker == null) {
            return;
        }
        long now = level.getGameTime();
        if (now >= nextInvestigationTick && damage > 0 && attacker.level() == level
                && CombatConfigLoader.current().alertPropagationEnabled()
                && com.myhd2.hd2weapons.combat.DeploymentStatus.available(attacker)) {
            // One frozen sound position, not a target UUID or a relay between groups.
            pendingGunfire = attacker.position();
            nextInvestigationTick = now + 80;
        }
        TerminidGroup group = groupManager.byMember(memberUuid);
        if (group == null) {
            return;
        }
        if (group.state().isTerminal()) {
            return;
        }

        double threat = ThreatManager.addDamageThreat(group, attacker.getUUID(), damage);
        // The group now knows where the shooter is, whatever it was doing.
        group.rememberTargetPos(attacker.position(), level.getGameTime());

        // PATROL and SUSPICIOUS both mean "not yet engaged" - gunfire settles it.
        // SEARCHING means "looking for you" - gunfire hands over the answer.
        if (group.state() == GroupState.PATROL
                || group.state() == GroupState.SUSPICIOUS
                || group.state() == GroupState.SEARCHING) {
            group.setTargetPlayerUuid(attacker.getUUID());
            group.addThreat(attacker.getUUID(), ThreatManager.THREAT_SPOTTED);
            double distance = attacker.position().distanceTo(group.patrolCenter());
            HD2Enemies.logger().info(
                    "[HD2Enemies][Group {}] shot at {} blocks - alerted ({} -> COMBAT, threat={})",
                    group.shortId(), String.format("%.1f", distance), group.state(),
                    String.format("%.1f", threat));
            enterCombat(group, level.getGameTime(), attacker);
        }
    }

    /** A member was killed by a player. */
    public void onMemberKilledBy(ServerPlayer killer) {
        if (closed || killer == null) {
            return;
        }
        for (TerminidGroup group : groupManager.all()) {
            if (group.threatOf(killer.getUUID()) > 0.0D) {
                group.addThreat(killer.getUUID(), ThreatManager.THREAT_KILL);
            }
        }
    }

    /** A player disconnected - drop them from every threat map (task section 67). */
    public void onPlayerGone(UUID playerUuid) {
        swarm.playerGone(playerUuid);
        for (TerminidGroup group : groupManager.all()) {
            group.removeThreat(playerUuid);
            if (playerUuid.equals(group.targetPlayerUuid())) {
                group.setTargetPlayerUuid(null);
            }
        }
    }

    /** Gates successful calls across the whole mission (task section 58). */
    public boolean reinforcementCooldownElapsed(long now, CombatConfig config) {
        return lastSuccessfulCallTick == Long.MIN_VALUE
                || now - lastSuccessfulCallTick >= config.globalReinforcementCooldownTicks();
    }

    public void noteSuccessfulCall(long now) {
        lastSuccessfulCallTick = now;
    }

    // ------------------------------------------------------------------ lifecycle

    private boolean awaitingNextWave(TerminidGroup group) {
        return group.isReinforcementGroup()
                && reinforcement.isGroupTiedToActiveBreach(group.groupId());
    }

    private void reapEmptyGroups() {
        for (TerminidGroup group : groupManager.snapshot()) {
            if (group.isEmpty() && !group.state().isTerminal() && !awaitingNextWave(group)) {
                group.transitionTo(GroupState.DEFEATED, level.getGameTime());
                groupManager.remove(group);
                budget.releaseGroup();
            }
        }
    }

    /**
     * Reconciliation pass: a group member whose entity is no longer in the level is treated as
     * gone.
     *
     * <p><b>Why a second mechanism exists at all.</b> {@code TerminidEntity.remove()} already
     * reports every removal, and that is the exact fix for the void-fall leak. This pass is the
     * backstop for the case that produced the leak in the first place: the counters described a
     * world that no longer matched reality, and nothing in the mission could ever notice. A
     * budget that can only go up is worse than a bug - it silently disables reinforcements for
     * the rest of the mission, which is precisely what the live test hit
     * ({@code terminids 33/40} with an empty world).
     *
     * <p>Bounded and cheap: it walks the groups the director already owns - never the world - so
     * the cost is one hash lookup per member per strategic pass. No scan, no chunk query.
     *
     * <p>A member in an unloaded chunk also reads as gone. That is accepted deliberately: such
     * an entity is outside every player's simulation distance, and holding a runtime slot for it
     * is exactly the behaviour that disabled the feature. It comes back as an unaffiliated
     * Terminid if the chunk reloads.
     */
    private void reconcileMembers() {
        if (groupManager.isEmpty()) {
            return;
        }
        List<UUID> gone = null;
        for (TerminidGroup group : groupManager.snapshot()) {
            if (group.state().isTerminal()) {
                continue;
            }
            for (UUID memberId : group.memberIds()) {
                if (level.getEntity(memberId) == null) {
                    if (gone == null) {
                        gone = new ArrayList<>();
                    }
                    gone.add(memberId);
                }
            }
        }
        if (gone == null) {
            return;
        }
        for (UUID memberId : gone) {
            log("member {} is no longer in the level - releasing its budget slot",
                    memberId.toString().substring(0, 8));
            onMemberRemoved(memberId);
        }
    }

    /**
     * Recycles an idle automatic patrol.
     *
     * <p>Members are removed with {@code discard()} on purpose. A death would fire
     * {@code LivingDeathEvent}, which credits the killer's threat, drops loot, awards XP and
     * reports a kill - none of which may happen because a patrol wandered too far away. The
     * work order is explicit: recycling must not pay out and must not trigger kill credit.
     *
     * <p>Because no death event fires, this method owns the runtime bookkeeping itself: it
     * releases one terminid per removed member and one group slot. That is also why it is the
     * <b>only</b> removal path that calls {@code budget.releaseTerminid} directly.
     *
     * <p>Nothing is teleported. The creatures are simply gone; that is the whole point.
     *
     * @return true when the group was actually recycled
     */
    public boolean recycleGroup(TerminidGroup group, String reason) {
        if (closed || group == null || group.state().isTerminal()) {
            return false;
        }
        boolean wasReinforcement = group.isReinforcementGroup();
        int members = group.size();
        // discard() reaches TerminidEntity.remove() synchronously. Detach the reverse index
        // before that callback so only this recycle path releases the members and group.
        groupManager.remove(group);
        for (UUID id : group.memberIds()) swarm.forget(id);
        int reached = 0;
        for (UUID memberId : new ArrayList<>(group.memberIds())) {
            Entity entity = entityOf(memberId);
            if (entity instanceof TerminidEntity terminid) {
                terminid.discard();
                reached++;
            }
        }
        long now = level.getGameTime();
        group.transitionTo(GroupState.DEFEATED, now);
        for (int i = 0; i < members; i++) {
            budget.releaseTerminid(wasReinforcement);
        }
        budget.releaseGroup();
        if (reached < members) {
            // Chunks can unload under a distant patrol. The budget is still released - the
            // group no longer exists as far as the mission is concerned - but the leftovers
            // are worth a line, because "recycled" would otherwise overstate what happened.
            HD2Enemies.logger().warn(
                    "[HD2Enemies][Group {}] recycled ({}) but {} of {} member entity/entities "
                            + "were not reachable (chunk unloaded) - budget released anyway",
                    group.shortId(), reason, members - reached, members);
        }
        HD2Enemies.logger().info(
                "[HD2Enemies][Group {}] recycled ({}): {} member(s) discarded, no kill credit, "
                        + "budget={}", group.shortId(), reason, members, budget.describe());
        return true;
    }

    /**
     * A group's current position: the leader if it resolves, else the patrol centre.
     *
     * <p>Used by the recycle policy, which must not care whether the group is still standing
     * where it was created.
     */
    public Vec3 groupPosition(TerminidGroup group) {
        if (group == null) {
            return null;
        }
        Vec3 leader = positionOf(group.leaderUuid());
        return leader != null ? leader : group.patrolCenter();
    }

    /** Forces a group into combat - used by the debug command (task section 47). */
    public boolean forceAlert(TerminidGroup group, ServerPlayer player) {
        if (group == null || group.state().isTerminal()) {
            return false;
        }
        if (player != null) {
            group.rememberTargetPos(player.position(), level.getGameTime());
            group.setTargetPlayerUuid(player.getUUID());
            group.addThreat(player.getUUID(), ThreatManager.THREAT_SPOTTED);
        }
        if (group.state() != GroupState.COMBAT) {
            group.transitionTo(GroupState.COMBAT, level.getGameTime());
        }
        return true;
    }

    /**
     * Mission close: cancel pending work, drop all groups and zero the budget
     * (task sections 61-62, 104).
     */
    private void spawnPoiGarrisons(long now) {
        if (now < nextPoiCheckTick) return;
        nextPoiCheckTick = now + 40L;
        var layout = com.myhd2.hd2core.mission.MissionWorldLayout.get(level);
        if (layout == null || layout.landmarks().isEmpty()) return;
        for (var poi : layout.landmarks()) {
            String key = poi.id() + "@" + poi.anchor().getX() + "," + poi.anchor().getZ();
            if (spawnedPoiGarrisons.contains(key)) continue;
            if (!level.hasChunkAt(poi.anchor())) continue;
            spawnedPoiGarrisons.add(key);
            Vec3 anchor = Vec3.atBottomCenterOf(poi.anchor().above());
            long seed = nextEncounterSeed(EncounterType.OBJECTIVE_GUARD, anchor);
            // Budget 8 -> small 2-4 bug garrison at low difficulty; scales to Hive Guard/Charger at high difficulty.
            CompositionSpawnService.Placement placement = spawnEncounter(
                    EncounterType.OBJECTIVE_GUARD, anchor, 8, seed, SpawnSource.MISSION);
            if (placement.placed() && placement.group() != null) {
                placement.group().guardAt(anchor);
                HD2Enemies.logger().info("[HD2Enemies][POI] mission={} poi={} garrisonGroup={} members={}",
                        missionId, poi.id(), placement.group().groupId().toString().substring(0, 8),
                        placement.group().size());
            }
        }
    }

    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        spawnedPoiGarrisons.clear();
        // Captured BEFORE the scheduler closes: closing it zeroes the mission metrics (section
        // 104), so reading them afterwards would print a tidy row of zeros and quietly lose the
        // one record of what the mission's encounter director actually did.
        pendingGunfire = null;
        swarm.close();
        String encounterSummary = metrics().describeCosts() + " | " + swarm.describe();
        reinforcement.cancelAll();
        encounters.close();
        List<TerminidGroup> removed = groupManager.clear();
        budget.clear();
        HD2Enemies.logger().info(
                "[HD2Enemies] combat director closed ({} groups released, mission={}, {})",
                removed.size(), missionId == null ? "-" : missionId.toString().substring(0, 8),
                encounterSummary);
    }

    /** Debug summary for /hd2enemy director status (task section 118). */
    public String describe() {
        return String.format(
                "mission=%s %s | groups=%d (patrol %d, suspicious %d, combat %d, searching %d) "
                        + "| terminids=%d | %s | breaches active=%d pending=%d "
                        + "| autoPatrols=%d/%d recycled=%d | %s",
                missionId == null ? "-" : missionId.toString().substring(0, 8),
                combatContext == null ? "difficulty=- seed=-" : combatContext.describe(),
                groupManager.size(),
                groupManager.countInState(GroupState.PATROL),
                groupManager.countInState(GroupState.SUSPICIOUS),
                groupManager.countInState(GroupState.COMBAT),
                groupManager.countInState(GroupState.SEARCHING),
                groupManager.memberCount(),
                budget.describe(),
                reinforcement.activeBreachCount(),
                reinforcement.pendingBreachCount(),
                encounters.automaticPatrolCount(),
                CombatConfigLoader.current().encounters().maxPatrolGroups(),
                metrics().groupsRecycled(),
                metrics().describeCosts()) + " | " + swarm.describe();
    }

    /** Live members of a group, skipping anything that left the world. */
    /**
     * Every living member of a group, of any species.
     * <p>
     * Generic on purpose. This used to be typed to {@code WarriorEntity}, which quietly made
     * "a group member" mean "a Warrior" - so a group containing a Scavenger would have had
     * that Scavenger invisible to caller selection, breach targeting and every other consumer.
     * Found the moment a second species was added to a group.
     */
    public List<TerminidEntity> liveMembers(TerminidGroup group) {
        List<TerminidEntity> out = new ArrayList<>();
        if (group == null) {
            return out;
        }
        for (UUID memberId : group.memberIds()) {
            Entity entity = entityOf(memberId);
            if (entity instanceof TerminidEntity terminid && terminid.isAlive()) {
                out.add(terminid);
            }
        }
        return out;
    }

    private void log(String message, Object... args) {
        HD2Enemies.logger().info("[HD2Enemies][Director] " + message, args);
    }

    /**
     * Group-scoped log line.
     * <p>
     * Always includes the group id: without it a line like "-> COMBAT target=..." says
     * what happened but not to whom, which makes the log audit script (and a human
     * reading it) unable to attribute the event.
     */
    private void logGroup(TerminidGroup group, String message, Object... args) {
        HD2Enemies.logger().info("[HD2Enemies][Group {}] " + message,
                prepend(group.shortId(), args));
    }

    private static Object[] prepend(String first, Object[] rest) {
        Object[] out = new Object[rest.length + 1];
        out[0] = first;
        System.arraycopy(rest, 0, out, 1, rest.length);
        return out;
    }
}
