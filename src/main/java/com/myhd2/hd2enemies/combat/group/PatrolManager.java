package com.myhd2.hd2enemies.combat.group;

import com.myhd2.hd2enemies.combat.director.CombatConfig;
import com.myhd2.hd2enemies.combat.director.CombatConfigLoader;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

/**
 * Patrol destination selection and follower offsets (task sections 12-16).
 * <p>
 * Deliberately not a navigation graph. A patrol target is a point on a ring around the
 * group's centre; the walkability check is a bounded number of heightmap lookups, never
 * a chunk scan (task section 34's rule applied to patrol as well).
 * <p>
 * Followers are placed on a light ring around the leader rather than computed with
 * boids - four Warriors do not need flocking, they need to not stack.
 */
public final class PatrolManager {

    /** Candidate points tried before giving up and keeping the previous target. */
    private static final int MAX_CANDIDATES = 12;

    /** Inner edge of the patrol ring, so the group actually moves. */
    private static final double MIN_RING = 5.0D;

    /** Follower ring around the leader. */
    private static final double FOLLOWER_MIN = 2.0D;
    private static final double FOLLOWER_MAX = 5.0D;

    private PatrolManager() {
    }

    /**
     * Picks a walkable patrol destination inside the group's patrol radius.
     *
     * @return a valid destination, or null if no candidate was walkable this pass
     *         (the caller then keeps the existing target instead of thrashing)
     */
    public static Vec3 pickPatrolTarget(TerminidGroup group, ServerLevel level,
                                        RandomSource random) {
        Vec3 center = group.patrolCenter();
        if (group.isObjectiveGuard()) {
            // Ordinary detection, pursuit and search are unchanged. When those end, the
            // leader returns to the post and followers resume formation around it.
            return center;
        }
        var config = CombatConfigLoader.current();
        double radius = Math.max(MIN_RING + 1.0D, config.patrolRadius());

        // Advance from the leader, not the immutable spawn/leash anchor. Reserve a
        // detection radius inside that leash so new contacts can still be pursued.
        Vec3 from = group.lastLeaderPos() == null ? center : group.lastLeaderPos();
        double limit = Math.max(0.0D, config.combatLeash() - config.detectionRange());
        double[] guided = PatrolGuidance.chooseWaypointXZ(from, level, random);
        if (guided != null) {
            for (int attempt = 0; attempt < 4; attempt++) {
                double jitterA = random.nextDouble() * Math.PI * 2.0D;
                double jitterR = attempt == 0 ? 0.0D : 3.0D + random.nextDouble() * 5.0D;
                double x = guided[0] + Math.cos(jitterA) * jitterR;
                double z = guided[1] + Math.sin(jitterA) * jitterR;
                BlockPos column = BlockPos.containing(x, center.y, z);
                if (!level.hasChunkAt(column)) continue;
                BlockPos surface = level.getHeightmapPos(
                        Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, column);
                Vec3 step = Vec3.atBottomCenterOf(surface);
                if (acceptGuidedStep(step.distanceToSqr(from), step.distanceToSqr(center), limit)
                        && isStandable(level, surface)) {
                    return step;
                }
            }
        }

        for (int attempt = 0; attempt < MAX_CANDIDATES; attempt++) {
            double angle = random.nextDouble() * Math.PI * 2.0D;
            double distance = MIN_RING + random.nextDouble() * (radius - MIN_RING);
            double x = center.x + Math.cos(angle) * distance;
            double z = center.z + Math.sin(angle) * distance;

            BlockPos column = BlockPos.containing(x, center.y, z);
            if (!level.hasChunkAt(column)) {
                continue;
            }
            BlockPos surface = level.getHeightmapPos(
                    Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, column);

            if (isStandable(level, surface)) {
                return new Vec3(surface.getX() + 0.5D, surface.getY(), surface.getZ() + 0.5D);
            }
        }
        return null;
    }

    /** Idle listeners investigate where shooting happened. Only normal sight can acquire a target. */
    public static void investigate(ServerLevel level, GroupManager groups, Vec3 source, CombatConfig config) {
        double radius = Math.min(48, config.nearbyAlertRadius());
        if (!(radius > 0) || !level.hasChunkAt(BlockPos.containing(source))) return;
        int soloBudget = 4;
        for (TerminidEntity mob : level.getEntitiesOfClass(TerminidEntity.class, new AABB(source, source).inflate(radius))) {
            if (!mob.isAlive() || mob.isDying() || mob.isNoAi() || mob.isEmerging() || mob.isStaggered()
                    || mob.isCallingReinforcement() || mob.getTarget() != null || !mob.canPatrol()
                    || !hears(mob.distanceToSqr(source), radius)) continue;
            TerminidGroup group = groups.byMember(mob.getUUID());
            if (group != null) {
                if (group.isObjectiveGuard() || group.state() != GroupState.PATROL
                        || !mob.getUUID().equals(group.leaderUuid())
                        || group.patrolCenter().distanceToSqr(source) > config.combatLeash() * config.combatLeash()) continue;
                Vec3 previous = group.patrolTarget();
                if (previous != null && previous.distanceToSqr(source) <= 9) continue;
                group.setPatrolTarget(source);
                mob.getNavigation().stop(); // The normal patrol goal will repath once.
            } else if (!mob.isGrouped() && soloBudget > 0 && mob.getNavigation().isDone()) {
                soloBudget--;
                mob.getNavigation().moveTo(source.x, source.y, source.z, 1.0D);
            }
        }
    }

    static boolean hears(double distanceSqr, double radius) {
        return radius > 0 && distanceSqr > 9 && distanceSqr <= radius * radius;
    }

    static boolean acceptGuidedStep(double travelSqr, double anchorDistanceSqr, double limit) {
        // Arrival tolerance is 2 blocks; the sampled leader can lag by another block.
        return travelSqr > 9.0D && anchorDistanceSqr <= limit * limit;
    }

    /** Solid floor with two blocks of clearance above. */
    private static boolean isStandable(ServerLevel level, BlockPos surface) {
        BlockState floor = level.getBlockState(surface.below());
        if (floor.getCollisionShape(level, surface.below()).isEmpty()) {
            return false;
        }
        BlockState feet = level.getBlockState(surface);
        BlockState head = level.getBlockState(surface.above());
        return feet.getCollisionShape(level, surface).isEmpty()
                && head.getCollisionShape(level, surface.above()).isEmpty()
                && level.getFluidState(surface).isEmpty();
    }

    /**
     * Where a follower should stand relative to its leader.
     * <p>
     * Spread around a ring by member index so the group does not collapse onto a single
     * point, with a small per-member jitter so they are not perfectly geometric.
     */
    public static Vec3 followerOffset(int index, int count, RandomSource random) {
        double slice = (Math.PI * 2.0D) / Math.max(1, count);
        double angle = slice * index + random.nextDouble() * 0.6D - 0.3D;
        double distance = FOLLOWER_MIN + random.nextDouble() * (FOLLOWER_MAX - FOLLOWER_MIN);
        return new Vec3(Math.cos(angle) * distance, 0.0D, Math.sin(angle) * distance);
    }

    /** True when a follower has drifted too far from its leader. */
    public static boolean isOutOfFormation(Vec3 followerPos, Vec3 leaderPos) {
        return followerPos.distanceToSqr(leaderPos) > (FOLLOWER_MAX + 3.0D) * (FOLLOWER_MAX + 3.0D);
    }
}
