package com.myhd2.hd2enemies.entity.terminid.goal;

import com.myhd2.hd2enemies.combat.director.TerminidCombatDirector;
import com.myhd2.hd2enemies.combat.director.TerminidCombatDirectors;
import com.myhd2.hd2enemies.combat.group.GroupState;
import com.myhd2.hd2enemies.combat.swarm.SwarmControl;
import com.myhd2.hd2enemies.combat.group.PatrolManager;
import com.myhd2.hd2enemies.combat.group.TerminidGroup;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.entity.terminid.BileTitanEntity;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;
import java.util.UUID;

/**
 * Group patrol movement (task sections 12-13).
 * <p>
 * The whole point is that members do <b>not</b> each wander on their own: the leader
 * walks the group's patrol destination and everyone else holds a light ring around the
 * leader. That is why {@link net.minecraft.world.entity.ai.goal.WaterAvoidingRandomStrollGoal}
 * is disabled for grouped Warriors while the group is patrolling - two wander goals
 * would fight each other and the squad would smear out.
 * <p>
 * Also follows a director-issued, short-lived flank route in COMBAT. A close attack,
 * active dash, wall transition or expired lease yields immediately to species AI.
 */
public class GroupPatrolGoal extends Goal {

    private static final double LEADER_SPEED = 1.0D;
    private static final double FOLLOWER_SPEED = 1.15D;

    /** How close the leader must be to consider its patrol target reached. */
    private static final double ARRIVE_DISTANCE_SQR = 4.0D;

    /** Followers stop pushing once roughly in formation. */
    private static final double FOLLOWER_ARRIVE_SQR = 6.25D;

    private final TerminidEntity warrior;

    private Vec3 followerOffset;
    private boolean steering;

    public GroupPatrolGoal(TerminidEntity warrior) {
        this.warrior = warrior;
        this.setFlags(EnumSet.of(Goal.Flag.MOVE));
    }

    @Override
    public boolean canUse() {
        // canPatrol() rather than isEnraged(): the goal is generic, and "am I in a state that
        // forbids patrolling" is a species question, not a Warrior one.
        if (warrior.isDying() || warrior.isStaggered() || warrior.isCallingReinforcement()
                || !warrior.canPatrol()) {
            return false;
        }
        TerminidGroup group = group();
        if (group == null) {
            return false;
        }
        // SEARCHING reuses this goal: the squad walks to the last known position as a
        // unit instead of each member wandering off on its own (task section 49).
        return group.state() == GroupState.PATROL || group.state() == GroupState.SEARCHING
                || (group.state() == GroupState.COMBAT && SwarmControl.canSteer(warrior));
    }

    @Override
    public boolean canContinueToUse() {
        return canUse();
    }

    @Override
    public void start() {
        followerOffset = null;
    }

    @Override
    public void tick() {
        TerminidGroup group = group();
        if (group == null) {
            return;
        }
        if (group.state() == GroupState.COMBAT) {
            steering = true;
            SwarmControl.step(warrior);
            return;
        }
        releaseSteering();
        if (isLeader(group)) {
            tickLeader(group);
        } else {
            tickFollower(group);
        }
    }

    @Override
    public void stop() {
        releaseSteering();
    }

    private void releaseSteering() {
        if (steering) {
            warrior.getNavigation().stop();
            steering = false;
        }
    }

    private void tickLeader(TerminidGroup group) {
        // SEARCHING overrides the patrol route: head for where the target was last seen.
        if (group.state() == GroupState.SEARCHING && group.lastKnownTargetPos() != null) {
            Vec3 searchPos = group.lastKnownTargetPos();
            if (warrior.position().distanceToSqr(searchPos) <= ARRIVE_DISTANCE_SQR) {
                warrior.getNavigation().stop();
                return;
            }
            repath(searchPos, LEADER_SPEED);
            return;
        }

        Vec3 target = group.patrolTarget();
        if (target == null) {
            return;
        }
        if (warrior.position().distanceToSqr(target) <= ARRIVE_DISTANCE_SQR) {
            // Arrived: drop it so the director picks a fresh destination next pass.
            group.setPatrolTarget(null);
            warrior.getNavigation().stop();
            return;
        }
        repath(target, LEADER_SPEED);
    }

    /**
     * Issues a moveTo only when the entity has no path in progress.
     * <p>
     * Calling {@code moveTo} every tick restarts pathfinding every tick. On flat ground
     * that is merely wasteful; around height changes it produces the "spins in a circle
     * before chasing" behaviour, because each fresh path is computed from a slightly
     * different position and the mob never commits to one. Letting the current path run
     * to completion (or until {@code PathNavigation} reports it is done) fixes that.
     */
    private void repath(Vec3 destination, double speed) {
        if (warrior instanceof BileTitanEntity titan) {
            titan.navigateTitanPatrol(destination, speed);
            return;
        }
        if (warrior.getNavigation().isInProgress()) {
            return;
        }
        warrior.getNavigation().moveTo(destination.x, destination.y, destination.z, speed);
    }

    private void tickFollower(TerminidGroup group) {
        UUID leaderId = group.leaderUuid();
        if (leaderId == null || leaderId.equals(warrior.getUUID())) {
            return;
        }
        // getEntity(UUID) only exists on ServerLevel, not Level.
        if (!(warrior.level() instanceof net.minecraft.server.level.ServerLevel level)) {
            return;
        }
        net.minecraft.world.entity.Entity leader = level.getEntity(leaderId);
        if (!(leader instanceof TerminidEntity leaderWarrior) || !leaderWarrior.isAlive()) {
            return;
        }

        Vec3 leaderPos = leaderWarrior.position();
        if (followerOffset == null) {
            followerOffset = PatrolManager.followerOffset(
                    indexOf(group, warrior.getUUID()), Math.max(1, group.size()),
                    warrior.getRandom());
        }
        Vec3 slot = leaderPos.add(followerOffset);

        // Already roughly in place: stop shoving, but re-roll the slot if the leader
        // has walked on so the follower is not chasing a stale point forever.
        if (warrior.position().distanceToSqr(slot) <= FOLLOWER_ARRIVE_SQR) {
            warrior.getNavigation().stop();
            if (warrior.position().distanceToSqr(leaderPos) > 100.0D) {
                followerOffset = null;
            }
            return;
        }
        // The slot moves every tick because the leader does. Re-issuing moveTo here
        // would restart pathfinding each tick and stall the follower on broken ground.
        repath(slot, FOLLOWER_SPEED);
    }

    private boolean isLeader(TerminidGroup group) {
        UUID leaderId = group.leaderUuid();
        return leaderId != null && leaderId.equals(warrior.getUUID());
    }

    private static int indexOf(TerminidGroup group, UUID member) {
        int i = 0;
        for (UUID id : group.memberIds()) {
            if (id.equals(member)) {
                return i;
            }
            i++;
        }
        return 0;
    }

    private TerminidGroup group() {
        if (!(warrior.level() instanceof net.minecraft.server.level.ServerLevel level)) {
            return null;
        }
        TerminidCombatDirector director = TerminidCombatDirectors.peek(level);
        if (director == null || director.isClosed()) {
            return null;
        }
        return director.groups().byMember(warrior.getUUID());
    }
}
