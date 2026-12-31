package com.myhd2.hd2enemies.combat.group;

import net.minecraft.world.phys.Vec3;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Server-authoritative state for one Terminid patrol / combat group
 * (task sections 7, 20-21, 52).
 * <p>
 * Holds UUIDs, coordinates and primitives only - <b>never</b> a {@code ServerPlayer},
 * {@code Level} or {@code Entity} reference. Entities are looked up through the current
 * {@code ServerLevel} when actually needed. That is what keeps a group from pinning a
 * world (or a disconnected player) in memory after a mission ends.
 * <p>
 * All mutation happens on the server thread; nothing here is thread-safe by design.
 */
public final class TerminidGroup {

    private final UUID groupId = UUID.randomUUID();
    private final UUID missionId;
    private final String worldName;

    private final Set<UUID> memberIds = new LinkedHashSet<>();
    private final Map<UUID, Double> threat = new LinkedHashMap<>();

    private GroupState state = GroupState.PATROL;
    private CallState callState = CallState.IDLE;

    private UUID leaderUuid;
    private UUID targetPlayerUuid;
    private UUID reinforcementCaller;

    /** Centre the group patrols around; also the leash anchor. */
    private Vec3 patrolCenter;
    private Vec3 patrolTarget;
    private boolean objectiveGuard;
    private Vec3 lastKnownTargetPos;

    private long lastTargetSeenTick;
    private long stateEnteredTick;
    private long alertStartedTick;
    private long callStartedTick;
    private long lastDetectionTick;
    private long lastDecisionTick;

    /** Leader position last seen, for the "has it actually moved" stuck check. */
    private Vec3 lastLeaderPos;
    private long lastLeaderMoveTick;

    private int callAttempts;
    private boolean reinforcementCalled;

    /**
     * Broken-part mask captured when the current call started.
     * <p>
     * The interrupt rule is "a part was destroyed DURING the call", not "this Warrior
     * has ever lost a part". Without the baseline, a Warrior that lost a leg earlier
     * would be interrupted the instant it was chosen - which would make calls
     * impossible for any wounded survivor.
     */
    private long callStartBrokenMask;

    /** Breach-spawned groups skip patrol entirely and go straight to COMBAT. */
    private final boolean reinforcementGroup;

    public TerminidGroup(UUID missionId, String worldName, Vec3 patrolCenter,
                         boolean reinforcementGroup, long now) {
        this.missionId = missionId;
        this.worldName = worldName;
        this.patrolCenter = patrolCenter;
        this.reinforcementGroup = reinforcementGroup;
        // Both timestamps must start at the CURRENT tick. Leaving them at 0 would make
        // ticksInState() return the whole world age, so any timeout added later on
        // COMBAT would fire instantly.
        this.stateEnteredTick = now;
        this.lastLeaderMoveTick = now;
        if (reinforcementGroup) {
            this.state = GroupState.COMBAT;
            this.alertStartedTick = now;
        }
    }

    // ------------------------------------------------------------------ identity

    public UUID groupId() {
        return groupId;
    }

    /** Short form used in logs and commands. */
    public String shortId() {
        return groupId.toString().substring(0, 8);
    }

    public UUID missionId() {
        return missionId;
    }

    public String worldName() {
        return worldName;
    }

    public boolean isReinforcementGroup() {
        return reinforcementGroup;
    }

    // ------------------------------------------------------------------ state

    public GroupState state() {
        return state;
    }

    /**
     * The ONLY way to change state (task section 9). Illegal transitions are refused
     * and reported rather than silently applied, so a stale caller cannot resurrect a
     * DEFEATED group.
     *
     * @return true if the transition happened
     */
    public boolean transitionTo(GroupState next, long now) {
        if (next == state) {
            return false;
        }
        if (!state.canTransitionTo(next)) {
            com.myhd2.hd2enemies.HD2Enemies.logger().warn(
                    "[HD2Enemies][Group {}] refused illegal transition {} -> {}",
                    shortId(), state, next);
            return false;
        }
        GroupState previous = state;
        state = next;
        stateEnteredTick = now;
        if (next == GroupState.COMBAT) {
            alertStartedTick = now;
        }
        if (next == GroupState.DEFEATED) {
            clearEngagement();
        }
        com.myhd2.hd2enemies.HD2Enemies.logger().info(
                "[HD2Enemies][Group {}] {} -> {}", shortId(), previous, next);
        return true;
    }

    public long stateEnteredTick() {
        return stateEnteredTick;
    }

    public long ticksInState(long now) {
        return now - stateEnteredTick;
    }

    // ------------------------------------------------------------------ members

    public Set<UUID> memberIds() {
        return Collections.unmodifiableSet(memberIds);
    }

    public int size() {
        return memberIds.size();
    }

    public boolean isEmpty() {
        return memberIds.isEmpty();
    }

    public boolean contains(UUID member) {
        return memberIds.contains(member);
    }

    public void addMember(UUID member) {
        memberIds.add(member);
    }

    /**
     * @return true if the group is now empty (caller should mark it DEFEATED)
     */
    public boolean removeMember(UUID member) {
        memberIds.remove(member);
        threat.remove(member);
        if (member.equals(leaderUuid)) {
            leaderUuid = null;
        }
        if (member.equals(reinforcementCaller)) {
            reinforcementCaller = null;
        }
        return memberIds.isEmpty();
    }

    public UUID leaderUuid() {
        return leaderUuid;
    }

    public void setLeaderUuid(UUID leader) {
        this.leaderUuid = leader;
    }

    /** Picks a replacement leader from the surviving members (task section 14). */
    public UUID promoteNewLeader() {
        leaderUuid = memberIds.isEmpty() ? null : memberIds.iterator().next();
        return leaderUuid;
    }

    // ------------------------------------------------------------------ target

    public UUID targetPlayerUuid() {
        return targetPlayerUuid;
    }

    public void setTargetPlayerUuid(UUID target) {
        this.targetPlayerUuid = target;
    }

    public Vec3 lastKnownTargetPos() {
        return lastKnownTargetPos;
    }

    public void rememberTargetPos(Vec3 pos, long now) {
        this.lastKnownTargetPos = pos;
        this.lastTargetSeenTick = now;
    }

    public long lastTargetSeenTick() {
        return lastTargetSeenTick;
    }

    public long alertStartedTick() {
        return alertStartedTick;
    }

    // ------------------------------------------------------------------ patrol

    public Vec3 patrolCenter() {
        return patrolCenter;
    }

    public void setPatrolCenter(Vec3 center) {
        this.patrolCenter = center;
    }

    /** Use a real, successfully occupied ground position as the post, even on a tall tower. */
    public void guardAt(Vec3 post) {
        objectiveGuard = true;
        patrolCenter = post;
        patrolTarget = post;
    }

    public boolean isObjectiveGuard() {
        return objectiveGuard;
    }

    public Vec3 patrolTarget() {
        return patrolTarget;
    }

    public void setPatrolTarget(Vec3 target) {
        this.patrolTarget = target;
    }

    public Vec3 lastLeaderPos() {
        return lastLeaderPos;
    }

    public void noteLeaderPos(Vec3 pos, long now) {
        if (lastLeaderPos == null || lastLeaderPos.distanceToSqr(pos) > 1.0D) {
            lastLeaderPos = pos;
            lastLeaderMoveTick = now;
        }
    }

    public long lastLeaderMoveTick() {
        return lastLeaderMoveTick;
    }

    /** Reset after re-rolling a patrol destination so the stuck check starts fresh. */
    public void setLastLeaderMoveTick(long tick) {
        this.lastLeaderMoveTick = tick;
    }

    // ------------------------------------------------------------------ scheduling

    public long lastDetectionTick() {
        return lastDetectionTick;
    }

    public void setLastDetectionTick(long tick) {
        this.lastDetectionTick = tick;
    }

    public long lastDecisionTick() {
        return lastDecisionTick;
    }

    public void setLastDecisionTick(long tick) {
        this.lastDecisionTick = tick;
    }

    // ------------------------------------------------------------------ threat

    public Map<UUID, Double> threatMap() {
        return Collections.unmodifiableMap(threat);
    }

    public void addThreat(UUID player, double amount) {
        if (player == null || amount == 0.0D) {
            return;
        }
        threat.merge(player, amount, Double::sum);
    }

    public double threatOf(UUID player) {
        return threat.getOrDefault(player, 0.0D);
    }

    public void clearThreat() {
        threat.clear();
    }

    /** Drops a player from the threat map (disconnect / death, task sections 67-68). */
    public void removeThreat(UUID player) {
        threat.remove(player);
    }

    // ------------------------------------------------------------------ call

    public CallState callState() {
        return callState;
    }

    public void setCallState(CallState next) {
        this.callState = next;
    }

    public UUID reinforcementCaller() {
        return reinforcementCaller;
    }

    public void setReinforcementCaller(UUID caller, long now) {
        this.reinforcementCaller = caller;
        this.callStartedTick = now;
    }

    public long callStartBrokenMask() {
        return callStartBrokenMask;
    }

    /** Snapshots the caller's existing damage so only NEW breaks count as interrupts. */
    public void setCallStartBrokenMask(long mask) {
        this.callStartBrokenMask = mask;
    }

    public long callStartedTick() {
        return callStartedTick;
    }

    public int callAttempts() {
        return callAttempts;
    }

    public int incrementCallAttempts() {
        return ++callAttempts;
    }

    public boolean reinforcementCalled() {
        return reinforcementCalled;
    }

    public void markReinforcementCalled() {
        this.reinforcementCalled = true;
        this.callState = CallState.SUCCESS;
    }

    // ------------------------------------------------------------------ lifecycle

    /** Drops every engagement-related field, keeping identity and membership. */
    public void clearEngagement() {
        targetPlayerUuid = null;
        lastKnownTargetPos = null;
        threat.clear();
        reinforcementCaller = null;
        callState = CallState.IDLE;
        callAttempts = 0;
        reinforcementCalled = false;
    }

    /** Full release for mission cleanup (task sections 62, 104). */
    public void clearAll() {
        clearEngagement();
        memberIds.clear();
        patrolTarget = null;
        lastLeaderPos = null;
    }
}
