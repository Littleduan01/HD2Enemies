package com.myhd2.hd2enemies.entity.terminid;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Bounded terrain handling around the Titan's existing ground navigation. */
final class TitanTerrainNavigation {
    private static final double LOOK_AHEAD = 5.0;
    private static final double[] SIDE_OFFSETS = {5.0, -5.0};
    private static final double DESCENT_SPEED = 0.18;
    private static final int DESCENT_TIMEOUT = 45;
    private static final int DETOUR_LEG_TIMEOUT = 450;
    private static final int MAX_SLOPE_LENGTH = 16;
    private static final int MAX_DOWN_NODES = MAX_SLOPE_LENGTH * 2;
    private static final int PATH_LOOKAHEAD_NODES = 4;

    private enum State { DIRECT, DETOUR_RETREAT, DETOUR_ACROSS, DETOUR_DOWN, DESCENDING, LANDED, HOLD }

    private long probeAt;
    private long descendUntil;
    private double descentStartY;
    private boolean leftGround;
    private Vec3 descentDirection = Vec3.ZERO;
    private Vec3 descentOrigin = Vec3.ZERO;
    private double descentDistance;
    private double landingY;
    private Vec3 descentGoal;
    private Vec3 failedOrigin;
    private Vec3 failedGoal;
    private Path checkedPath;
    private int checkedNextNode;
    private long checkPathAt;
    private Vec3 detourGoal;
    private Vec3 detourForward;
    private Vec3 previewAcross;
    private double detourSide;
    private double detourFloor;
    private Vec3 legEnd;
    private BlockPos legPathTarget;
    private long legUntil;
    private State state = State.DIRECT;
    private int bypassCursor;

    String status() {
        return state.name();
    }

    boolean descending() {
        return state == State.DESCENDING;
    }

    boolean detouring() {
        return state == State.DETOUR_RETREAT || state == State.DETOUR_ACROSS || state == State.DETOUR_DOWN;
    }

    void cancelDetour(BileTitanEntity titan) {
        if (detouring()) {
            brake(titan);
            state = State.DIRECT;
            probeAt = titan.level().getGameTime();
        }
    }

    boolean redirecting() {
        return state != State.DIRECT;
    }

    /** True when this class has supplied a detour, is descending or is holding at a ledge. */
    boolean redirect(BileTitanEntity titan, Vec3 destination, double speed) {
        if (descending()) {
            return true;
        }
        long now = titan.level().getGameTime();
        if (detouring()) {
            if (destination.distanceToSqr(detourGoal) <= 4.0) {
                advanceDetour(titan, speed);
                return true;
            }
            cancelDetour(titan);
        }
        if (now < probeAt) {
            return state != State.DIRECT;
        }
        probeAt = now + 8;
        Vec3 offset = destination.subtract(titan.position()).multiply(1.0, 0.0, 1.0);
        double distance = Math.min(LOOK_AHEAD, offset.length());
        if (distance < 1.0) {
            state = State.DIRECT;
            return false;
        }
        Vec3 forward = offset.normalize();
        Corridor direct = measure(titan, forward, distance);
        if (direct.grade() == TitanTerrainGrade.WALK) {
            state = State.DIRECT;
            return false;
        }

        double bottom = Double.isFinite(direct.endY()) ? direct.endY() : destination.y;
        if (titan.onGround() && bottom <= titan.getY() - 1.25 && destination.y <= bottom + 1.0
                && beginDetour(titan, destination, forward, bottom, speed)) {
            return true;
        }

        if (direct.grade() == TitanTerrainGrade.DROP
                && tryDescent(titan, destination, forward, offset.length(), distance, direct)) {
            return true;
        }

        // Before freezing in HOLD, let ground A* or a walkable lateral corridor route around
        // boulders, craters, trees, and ridges while safePathStart still blocks steep cliff drops.
        if (tryBypassRoute(titan, destination, forward, speed)) {
            state = State.DIRECT;
            probeAt = now + 12;
            return true;
        }

        brake(titan);
        state = State.HOLD;
        probeAt = now + 12;
        return true;
    }

    private static final double[] BYPASS_ANGLES = {0.66, -0.66, 1.26, -1.26, 1.88, -1.88};

    private boolean tryBypassRoute(BileTitanEntity titan, Vec3 destination, Vec3 forward, double speed) {
        var nav = titan.getNavigation();
        // Budget at most ONE A* createPath call per tick (eliminating 7-A* spikes).
        int phase = bypassCursor++;
        if ((phase & 1) == 0) {
            BlockPos destPos = BlockPos.containing(destination.x, destination.y, destination.z);
            Path fullPath = nav.createPath(destPos, 1);
            if (fullPath != null && fullPath.getNodeCount() > 0 && safePathStart(titan, fullPath)
                    && nav.moveTo(fullPath, speed)) {
                checkedPath = fullPath;
                checkedNextNode = fullPath.getNextNodeIndex();
                checkPathAt = titan.level().getGameTime() + 8;
                return true;
            }
            return false;
        }
        // Staggered lateral bypass corridors (+-38 deg, +-72 deg, +-108 deg): probe at most 2 per tick, 1 A* max.
        double baseAng = Math.atan2(forward.z, forward.x);
        int startIdx = ((phase >>> 1) * 2) % BYPASS_ANGLES.length;
        for (int k = 0; k < 2; k++) {
            double ang = baseAng + BYPASS_ANGLES[(startIdx + k) % BYPASS_ANGLES.length];
            Vec3 sideDir = new Vec3(Math.cos(ang), 0.0, Math.sin(ang));
            Vec3 clearEnd = walkableEnd(titan, titan.position(), sideDir, LOOK_AHEAD + 1.5);
            if (clearEnd == null) {
                continue;
            }
            BlockPos bp = BlockPos.containing(clearEnd.x, clearEnd.y, clearEnd.z);
            Path leg = nav.createPath(bp, 0);
            if (leg != null && leg.getNodeCount() > 0 && safePathStart(titan, leg) && nav.moveTo(leg, speed)) {
                checkedPath = leg;
                checkedNextNode = leg.getNextNodeIndex();
                checkPathAt = titan.level().getGameTime() + 8;
                return true;
            }
            return false;
        }
        return false;
    }

    /** Called after braking. Both direct and detour descents use the same safety checks. */
    private boolean tryDescent(BileTitanEntity titan, Vec3 destination, Vec3 forward,
                               double available, double distance, Corridor direct) {
        if (direct.grade() != TitanTerrainGrade.DROP || !titan.onGround()
                || destination.y > direct.endY() + 1.0
                || (failedOrigin != null && titan.position().distanceToSqr(failedOrigin) <= 0.25
                    && destination.distanceToSqr(failedGoal) <= 4.0)) {
            return false;
        }
        Vec3 end = titan.position().add(forward.scale(distance));
        if (!hasClearance(titan, new Vec3(end.x, direct.endY(), end.z))) {
            // The centre can be on the lower tread while the back of the body
            // still overlaps the riser. Only extend onto the same landing, after
            // checking the entire longer corridor with the original drop limits.
            double beyond = Math.min(available, distance + titan.getBbWidth() * 0.5);
            if (beyond <= distance) {
                return false;
            }
            Corridor extended = measure(titan, forward, beyond);
            Vec3 exit = titan.position().add(forward.scale(beyond));
            if (extended.grade() != TitanTerrainGrade.DROP
                    || Math.abs(extended.endY() - direct.endY()) > 0.25
                    || !hasClearance(titan, new Vec3(exit.x, extended.endY(), exit.z))) {
                return false;
            }
            distance = beyond;
        }
        state = State.DESCENDING;
        descentDirection = forward;
        descentOrigin = titan.position();
        descentDistance = distance;
        landingY = direct.endY();
        descentGoal = destination;
        descentStartY = titan.getY();
        descendUntil = titan.level().getGameTime() + DESCENT_TIMEOUT;
        leftGround = false;
        stepDescent(titan);
        return true;
    }

    private boolean beginDetour(BileTitanEntity titan, Vec3 destination, Vec3 forward,
                                double bottom, double speed) {
        Vec3 backwards = forward.scale(-1.0);
        double retreatDistance = titan.getBbWidth() + 1.0;
        Vec3 retreat = walkableEnd(titan, titan.position(), backwards, retreatDistance);
        if (retreat == null || Math.abs(retreat.y - titan.getY()) > 0.25) {
            return false;
        }
        for (double side : SIDE_OFFSETS) {
            // This is a terrain preview only. Navigation for the side slope will start
            // from the actual entity position once the retreat has finished.
            Vec3 across = walkableEnd(titan, retreat, lateral(forward, side),
                    Math.abs(side) + titan.getBbWidth() * 0.5);
            if (across == null || findSlopeBottom(titan, across, forward, bottom) == null) {
                continue;
            }
            if (!installLeg(titan, State.DETOUR_RETREAT, retreat, speed)) {
                return false;
            }
            detourGoal = destination;
            detourForward = forward;
            previewAcross = across;
            detourSide = side;
            detourFloor = bottom;
            return true;
        }
        return false;
    }

    private void advanceDetour(BileTitanEntity titan, double speed) {
        if (titan.isNoAi()) {
            return;
        }
        var navigation = titan.getNavigation();
        long now = titan.level().getGameTime();
        if (now >= legUntil) {
            holdDetour(titan);
            return;
        }
        if (navigation.isInProgress()) {
            Path path = navigation.getPath();
            if (!legPathTarget.equals(path.getTarget())) {
                holdDetour(titan);
                return;
            }
            if (path != checkedPath || path.getNextNodeIndex() != checkedNextNode || now >= checkPathAt) {
                checkedPath = path;
                checkedNextNode = path.getNextNodeIndex();
                checkPathAt = now + 8;
                if (!safePathStart(titan, path)) {
                    boolean downhill = state == State.DETOUR_DOWN;
                    holdDetour(titan);
                    if (downhill && titan.onGround()) {
                        tryFinishDescent(titan);
                    }
                }
            }
            return;
        }
        Vec3 actual = titan.position();
        float radius = arrivalRange(titan);
        if (!titan.onGround() || Math.abs(actual.x - legEnd.x) > radius + 0.05
                || Math.abs(actual.z - legEnd.z) > radius + 0.05
                || Math.abs(actual.y - legEnd.y) > 0.25) {
            holdDetour(titan);
            return;
        }

        switch (state) {
            case DETOUR_RETREAT -> {
                Vec3 sideways = lateral(detourForward, detourSide);
                // When the retreat drifts away from the ramp, reach the previewed
                // lane even if navigation finishes the sidestep one radius early.
                // Otherwise the next wide-mob steering node can straddle the cliff.
                double nominal = Math.abs(detourSide) + titan.getBbWidth() * 0.5;
                double remaining = previewAcross.subtract(actual).dot(sideways);
                double distance = remaining > nominal ? remaining + radius : nominal;
                Vec3 across = walkableEnd(titan, actual, sideways, distance);
                if (across == null || !installLeg(titan, State.DETOUR_ACROSS, across, speed)) {
                    holdDetour(titan);
                }
            }
            case DETOUR_ACROSS -> {
                Vec3 bottom = findSlopeBottom(titan, actual, detourForward, detourFloor);
                if (bottom == null || !startDownhill(titan, bottom, speed)) {
                    holdDetour(titan);
                }
            }
            case DETOUR_DOWN -> {
                if (Math.abs(actual.y - detourFloor) > 0.25) {
                    holdDetour(titan);
                } else {
                    state = State.DIRECT;
                    probeAt = now;
                }
            }
            default -> throw new IllegalStateException("Not a detour phase: " + state);
        }
    }

    private boolean startDownhill(BileTitanEntity titan, Vec3 bottom, double speed) {
        if (installLeg(titan, State.DETOUR_DOWN, bottom, speed)) {
            return true;
        }
        // A* can steer a wide mob off the surveyed strip. Try one landing on the
        // same floor, one body width back from the goal and towards our side.
        double width = titan.getBbWidth();
        Vec3 inset = detourGoal.subtract(detourForward.scale(width))
                .add(lateral(detourForward, detourSide).scale(width));
        Vec3 landing = new Vec3(inset.x, detourFloor, inset.z);
        Vec3 offset = landing.subtract(titan.position()).multiply(1.0, 0.0, 1.0);
        return offset.dot(detourForward) > arrivalRange(titan)
                && offset.lengthSqr() <= MAX_SLOPE_LENGTH * MAX_SLOPE_LENGTH
                && hasClearance(titan, landing)
                && installLeg(titan, State.DETOUR_DOWN, landing, speed);
    }

    private void tryFinishDescent(BileTitanEntity titan) {
        // A turn can cut across a steep edge even when consecutive path nodes
        // looked safe. Re-sample from the actual stop towards the selected exit.
        Vec3 offset = legEnd.subtract(titan.position()).multiply(1.0, 0.0, 1.0);
        double available = offset.length();
        if (available < 1.0 || offset.dot(detourForward) <= 0.0) {
            return;
        }
        Vec3 forward = offset.normalize();
        double distance = Math.min(LOOK_AHEAD, available);
        Corridor remaining = measure(titan, forward, distance);
        if (Math.abs(remaining.endY() - detourFloor) <= 0.25) {
            tryDescent(titan, detourGoal, forward, available, distance, remaining);
        }
    }

    private void holdDetour(BileTitanEntity titan) {
        brake(titan);
        state = State.HOLD;
        probeAt = titan.level().getGameTime() + 20;
    }

    private boolean installLeg(BileTitanEntity titan, State phase, Vec3 requested, double speed) {
        var navigation = titan.getNavigation();
        // Raw path targets for a wide mob are offset from their physical steering centre.
        double centreOffset = (int) (titan.getBbWidth() + 1.0F) * 0.5;
        BlockPos block = BlockPos.containing(requested.x - centreOffset + 0.5, requested.y,
                requested.z - centreOffset + 0.5);
        Path path = navigation.createPath(block, 0);
        if (path == null || !path.canReach() || path.getNodeCount() == 0) {
            return false;
        }
        Vec3 actualEnd = path.getEntityPosAtNode(titan, path.getNodeCount() - 1);
        // Before committing to a descent, check the actual steering nodes all
        // the way down. Keep the rolling four-node guard while following it.
        boolean downhill = phase == State.DETOUR_DOWN;
        if (downhill && path.getNodeCount() > MAX_DOWN_NODES) {
            return false;
        }
        if (Math.abs(actualEnd.y - requested.y) > 0.25 || !hasClearance(titan, actualEnd)
                || !safePath(titan, path, downhill ? MAX_DOWN_NODES : PATH_LOOKAHEAD_NODES)
                || !navigation.moveTo(path, speed)) {
            return false;
        }
        legEnd = actualEnd;
        legPathTarget = path.getTarget();
        legUntil = titan.level().getGameTime() + DETOUR_LEG_TIMEOUT;
        state = phase;
        return true;
    }

    private static Vec3 lateral(Vec3 forward, double side) {
        return new Vec3(forward.z, 0.0, -forward.x).scale(Math.signum(side));
    }

    private static Vec3 walkableEnd(BileTitanEntity titan, Vec3 origin, Vec3 direction, double distance) {
        Corridor corridor = measure(titan, origin, direction, distance);
        if (corridor.grade() != TitanTerrainGrade.WALK) {
            return null;
        }
        Vec3 projected = origin.add(direction.scale(distance));
        Vec3 end = new Vec3(projected.x, corridor.endY(), projected.z);
        return hasClearance(titan, end) ? end : null;
    }

    private static Vec3 findSlopeBottom(BileTitanEntity titan, Vec3 origin, Vec3 forward, double bottom) {
        // The second clear point on the lower deck leaves room for vanilla's arrival tolerance.
        // step by 2 blocks (and test MAX_SLOPE_LENGTH) to halve clip probes.
        boolean lowerDeck = false;
        for (int distance = (int) LOOK_AHEAD; distance <= MAX_SLOPE_LENGTH; distance += 2) {
            Corridor down = measure(titan, origin, forward, distance);
            if (down.grade() != TitanTerrainGrade.WALK) {
                return null;
            }
            Vec3 projected = origin.add(forward.scale(distance));
            Vec3 exit = new Vec3(projected.x, down.endY(), projected.z);
            boolean clear = Math.abs(exit.y - bottom) <= 0.25 && hasClearance(titan, exit);
            if (clear && lowerDeck) {
                return exit;
            }
            lowerDeck = clear;
        }
        return null;
    }

    boolean stepDescent(BileTitanEntity titan) {
        if (!descending()) {
            return false;
        }
        long now = titan.level().getGameTime();
        leftGround |= !titan.onGround();
        // Intermediate treads are expected on a stepped drop. Keep travelling
        // inside the checked corridor; the original distance and time caps apply.
        if (leftGround && titan.onGround() && titan.getY() < descentStartY - 1.25
                && titan.getY() <= landingY + 0.25) {
            state = Math.abs(titan.getY() - landingY) <= 0.25 ? State.LANDED : State.HOLD;
        } else if (now >= descendUntil || titan.isNoAi()
                || !loaded(titan, titan.position().add(descentDirection))) {
            state = State.HOLD;
        } else if (titan.position().subtract(descentOrigin).dot(descentDirection) >= descentDistance) {
            // Horizontal travel can finish a few ticks before gravity settles the
            // body. Keep the AI in descent until touchdown or the original timeout.
            if (!titan.onGround()) {
                brake(titan);
                return true;
            }
            state = State.HOLD;
        }
        if (!descending()) {
            if (state == State.HOLD) {
                failedOrigin = titan.position();
                failedGoal = descentGoal;
            }
            brake(titan);
            probeAt = now + 20;
            return true;
        }
        titan.setDeltaMovement(descentDirection.x * DESCENT_SPEED, titan.getDeltaMovement().y,
                descentDirection.z * DESCENT_SPEED);
        return true;
    }

    /** Navigation may select or recompute a route away from the straight line to the goal. */
    void checkInstalledPath(BileTitanEntity titan) {
        Path path = titan.getNavigation().getPath();
        if (path == null || path.isDone()) {
            checkedPath = null;
            return;
        }
        long now = titan.level().getGameTime();
        if (path == checkedPath && path.getNextNodeIndex() == checkedNextNode && now < checkPathAt) {
            return;
        }
        checkedPath = path;
        checkedNextNode = path.getNextNodeIndex();
        checkPathAt = now + 8;
        if (!safePathStart(titan, path)) {
            brake(titan);
            state = State.HOLD;
            probeAt = now + 8;
        }
    }

    private static boolean safePathStart(BileTitanEntity titan, Path path) {
        return safePath(titan, path, PATH_LOOKAHEAD_NODES);
    }

    private static boolean safePath(BileTitanEntity titan, Path path, int nodeLimit) {
        if (path == null) {
            return false;
        }
        int nextIndex = path.getNextNodeIndex();
        if (nextIndex >= path.getNodeCount()) {
            return false;
        }
        Vec3 start = titan.position();
        Vec3 nextPosition = path.getEntityPosAtNode(titan, nextIndex);
        float arrivalRange = arrivalRange(titan);
        // Ground navigation advances one reached node before handing its target to MoveControl.
        // Check the same first segment from the real position without mutating the path.
        int firstSteeringNode = nextIndex;
        if (titan.onGround()
                && Math.abs(start.x - nextPosition.x) <= arrivalRange
                && Math.abs(start.z - nextPosition.z) <= arrivalRange
                && Math.abs(start.y - nextPosition.y) < 1.0) {
            firstSteeringNode++;
        }
        int end = Math.min(path.getNodeCount(), firstSteeringNode + nodeLimit);
        for (int i = firstSteeringNode; i < end; i++) {
            Vec3 next = path.getEntityPosAtNode(titan, i);
            Vec3 direction = next.subtract(start).multiply(1.0, 0.0, 1.0);
            double distance = direction.length();
            if (distance > 0.01 && measure(titan, start, direction.normalize(),
                    Math.min(LOOK_AHEAD, distance)).grade() != TitanTerrainGrade.WALK) {
                return false;
            }
            start = next;
        }
        return true;
    }

    private static float arrivalRange(BileTitanEntity titan) {
        float width = titan.getBbWidth();
        return width > 0.75F ? width / 2.0F : 0.75F - width / 2.0F;
    }

    private static void brake(BileTitanEntity titan) {
        titan.getNavigation().stop();
        titan.getMoveControl().setWantedPosition(titan.getX(), titan.getY(), titan.getZ(), 0.0);
        titan.setDeltaMovement(0.0, titan.getDeltaMovement().y, 0.0);
    }

    private record Corridor(TitanTerrainGrade grade, double endY) {}

    private static Corridor measure(BileTitanEntity titan, Vec3 forward, double distance) {
        return measure(titan, titan.position(), forward, distance);
    }

    private static Corridor measure(BileTitanEntity titan, Vec3 origin, Vec3 forward, double distance) {
        int steps = (int) Math.ceil(distance);
        double[][] lanes = new double[3][steps + 1];
        Vec3 side = new Vec3(forward.z, 0.0, -forward.x).scale(titan.getBbWidth() * 0.45);
        for (int lane = 0; lane < lanes.length; lane++) {
            Vec3 start = origin.add(side.scale(lane - 1));
            for (int step = 0; step <= steps; step++) {
                Vec3 point = start.add(forward.scale(distance * step / steps));
                if (!loaded(titan, point)) {
                    return new Corridor(TitanTerrainGrade.BLOCKED, Double.NaN);
                }
                var hit = titan.level().clip(new ClipContext(point.add(0.0, 1.25, 0.0),
                        point.add(0.0, -7.25, 0.0), ClipContext.Block.COLLIDER,
                        ClipContext.Fluid.NONE, titan));
                lanes[lane][step] = hit.getType() == HitResult.Type.BLOCK
                        ? hit.getLocation().y : Double.NaN;
            }
        }
        return new Corridor(TitanTerrainGrade.classify(lanes), lanes[1][steps]);
    }

    private static boolean loaded(BileTitanEntity titan, Vec3 point) {
        BlockPos pos = BlockPos.containing(point);
        return titan.level().hasChunkAt(pos) && titan.level().getWorldBorder().isWithinBounds(pos);
    }

    private static boolean hasClearance(BileTitanEntity titan, Vec3 point) {
        var box = titan.getBoundingBox()
                .move(point.x - titan.getX(), point.y + 0.01 - titan.getY(), point.z - titan.getZ());
        return titan.level().hasChunksAt(BlockPos.containing(box.minX, box.minY, box.minZ),
                BlockPos.containing(box.maxX, box.maxY, box.maxZ))
                && titan.level().noCollision(titan, box);
    }
}
