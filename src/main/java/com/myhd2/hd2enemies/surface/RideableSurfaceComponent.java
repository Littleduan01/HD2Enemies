package com.myhd2.hd2enemies.surface;

import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2physicslab.collision.ChargerDeck;
import com.myhd2.hd2physicslab.collision.TitanDeck;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Server-authoritative "the creature's back is a moving floor".
 *
 * <p><b>Why this is a component and not code in {@code BehemothChargerEntity#tick}.</b> The
 * work order says so (section 76), and the practical reason is that the hard parts -
 * candidate scanning, the delta transform, the support test - have nothing to do with being
 * a Charger. A future Titan, or a rideable vehicle, reuses all of it by implementing
 * {@link IRideableCarrier}.
 *
 * <p><b>The cost model is the design.</b> Three tiers, and the middle one is the point:
 * <ul>
 *   <li><b>Broad phase</b> - an entity query around the carrier, every {@code idleScanPeriod}
 *       ticks, phase-staggered by entity id so twenty Behemoths do not all scan on the same
 *       tick. This is the only tier that runs when nobody is riding.</li>
 *   <li><b>Narrow phase</b> - only for players the broad phase returned. World to local, patch
 *       footprint, height tolerance.</li>
 *   <li><b>Supported</b> - the per-tick delta transform, and it runs for exactly the players
 *       standing on the back. Two riders is two updates. Not "check every player against every
 *       large creature every tick", which is the N×M shape the research report rejects.</li>
 * </ul>
 */
public final class RideableSurfaceComponent {

    /**
     * How far outside the collision box the broad phase looks, in blocks.
     * <p>
     * <b>Vertical is deliberately generous.</b> A falling player passes the standing height at
     * about 3.9 blocks per tick, so the height of the candidate band IS the number of ticks
     * the acquire scan gets to notice them. At 3 blocks the band is under two ticks wide, and
     * a scan that happens to straddle it misses the fall entirely - which is what "I dropped
     * onto it and went straight through" turned out to be the second time. Eight blocks of
     * headroom gives about five ticks, which is comfortable at one scan per tick.
     * <p>
     * Horizontal stays tight: it is the dimension that decides how many players the query
     * returns when nobody is riding, and it does not have the same problem.
     */
    private static final double BROAD_HORIZONTAL = 4.0D;
    private static final double BROAD_VERTICAL = 8.0D;

    /**
     * How far above a patch a player's feet may be and still count as standing on it.
     * <p>
     * <b>Widened from 0.6 to 1.6 after the in-game readout showed why nothing ever attached.</b>
     * The diagnostic printed a hovering player's feet at local Y 4.73 against a patch at 3.35 -
     * a height error of +1.38, correctly rejected as TOO HIGH. The geometry was right and the
     * scan was finding them every tick; the tolerance was simply narrower than the gap a player
     * leaves when they fly onto a creature this size and stop.
     *
     * <p>Widening it is safe because attaching now SNAPS the player onto the surface (see
     * {@link #attach}), so a generous detection window does not mean a generous standing
     * position - it only decides who gets picked up, and the snap decides where they end up.
     */
    private static final double SUPPORT_TOLERANCE_UP = 1.6D;
    private static final double SUPPORT_TOLERANCE_DOWN = 0.35D;

    /** Re-acquire lockout after a jump, in ticks. */
    private static final int JUMP_COOLDOWN = 4;
    /** Re-acquire lockout after being thrown off. Long enough to read as "you were thrown". */
    private static final int EJECT_COOLDOWN = 12;

    private final List<RideSurfacePatch> patches;
    private final Set<Integer> supportedPlayers = new HashSet<>();

    private SurfaceTransform previous = SurfaceTransform.IDENTITY;
    private SurfaceTransform current = SurfaceTransform.IDENTITY;

    /** Debug counters (work order section 129). Cheap, and there is no profiler here. */
    private long candidateQueries;
    private long narrowChecks;
    private long lastScanNanos;
    private long avgScanNanos;

    /**
     * Section 129's {@code rideSurface.activeCarriers} - how many carriers ran a surface during
     * the CURRENT server tick.
     * <p>
     * Counted as "carriers whose component ticked this tick" rather than "components that
     * exist", because the number the section is actually about is the per-tick cost: a carrier
     * that is not ticking is not being scanned. The map is keyed by carrier UUID and stamped
     * with the tick, so it self-cleans - no removal hook to forget, and no leak if a carrier
     * unloads without one.
     */
    private static final Map<java.util.UUID, Long> LAST_TICK_SEEN =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile long lastPruneTick = Long.MIN_VALUE;

    public static int activeCarriers(long gameTime) {
        int n = 0;
        for (Long t : LAST_TICK_SEEN.values()) {
            if (t != null && t == gameTime) {
                n++;
            }
        }
        return n;
    }

    /** Drops entries older than the current tick so the map cannot grow without bound. */
    public static void pruneInactive(long gameTime) {
        LAST_TICK_SEEN.values().removeIf(t -> t == null || t != gameTime);
    }

    /** Automatic per-tick eviction so unloaded/dead carriers never leak in LAST_TICK_SEEN (D1=B). */
    static void autoPruneSeen(long gameTime) {
        if (gameTime != lastPruneTick) {
            lastPruneTick = gameTime;
            if (!LAST_TICK_SEEN.isEmpty()) {
                LAST_TICK_SEEN.values().removeIf(t -> t == null || t != gameTime);
            }
        }
    }

    static int trackedSeenCount() {
        return LAST_TICK_SEEN.size();
    }

    /**
     * Why the last attach attempt ended, and when. Read by {@code /hd2enemy surface}.
     * <p>
     * A one-shot position readout can only say "you are not supported". It cannot say whether
     * the surface ever picked you up and then dropped you, or never picked you up at all - and
     * those are different bugs with different fixes. Recorded so the next command run answers
     * that instead of another round of guessing.
     */
    private String lastEvent = "(nothing yet)";
    private long lastEventTick = -1L;

    /**
     * Consecutive ticks each rider has been outside the support band.
     * <p>
     * A rider is not detached on the first bad tick. Reported as "sometimes it works but it is
     * very unstable", and one frame outside the band is the most likely shape of that: the
     * player's own movement, the carrier's movement and the server's correction all land in the
     * same tick, and any of them can put them a few centimetres outside for exactly one tick.
     * Detaching on that throws them off the creature for a reason the player cannot see or
     * prevent, and re-acquiring takes another tick, so it reads as flickering.
     */
    private static final int DETACH_GRACE_TICKS = 4;
    private final Map<Integer, Integer> outOfBandTicks = new HashMap<>();

    private void note(String what, Mob carrier) {
        this.lastEvent = what;
        this.lastEventTick = carrier.level().getGameTime();
    }

    /**
     * Players receiving a live per-tick readout. Toggled by {@code /hd2enemy surface debug}.
     *
     * <p><b>A live feed, not a snapshot.</b> A one-shot command can only answer "are you
     * supported right now", which is the least interesting question: the failure is almost
     * always in the TRANSITION - approached, rejected, attached, dropped - and every one of
     * those states lasts a few ticks. Watching it happen removes the guesswork entirely.
     */
    private static final java.util.Set<java.util.UUID> LIVE_DEBUG =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** @return true when the readout is now ON for this player */
    public static boolean toggleLiveDebug(net.minecraft.world.entity.player.Player player) {
        if (LIVE_DEBUG.remove(player.getUUID())) {
            return false;
        }
        LIVE_DEBUG.add(player.getUUID());
        return true;
    }

    /** One compact line: where you are, what each patch thinks, and what the surface thinks. */
    private String liveLine(net.minecraft.world.entity.Entity entity) {
        Vec3 local = current.worldToLocal(entity.position());
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("LOCAL(%.2f, %.2f, %.2f) ", local.x, local.y, local.z));
        for (RideSurfacePatch patch : patches) {
            boolean in = patch.containsHorizontal(local);
            double err = local.y - patch.getHeight(local.x, local.z);
            String tag = !in ? "X" : (err > SUPPORT_TOLERANCE_UP ? "^" : (err < -SUPPORT_TOLERANCE_DOWN ? "v" : "OK"));
            sb.append(String.format("%s%s%+.2f ", patch.name().replace("back_", ""), tag, err));
        }
        sb.append("| riders=").append(supportedPlayers.size());
        sb.append(" | ").append(lastEvent);
        return sb.toString();
    }

    /**
     * Writes the live readout to the SERVER LOG, once per tick, for each player who asked.
     *
     * <p><b>Log, not action bar.</b> The action bar was the first attempt and it is the wrong
     * medium for this: the readout is a per-tick stream you want to read AFTER the attempt, at
     * your own pace, and compare tick against tick - which a line that is overwritten 20 times a
     * second cannot support. The log also means the person diagnosing does not have to be told
     * what happened; they can just read it.
     *
     * <p>One line per tick per watched player, prefixed so it greps cleanly:
     * <pre>
     *   [HD2Enemies] SURFDBG #15 LOCAL(0.35, 4.73, 0.01) front^+1.38 midX+1.73 rearX+1.98 riders=0 | ATTACHED ...
     * </pre>
     */
    private void pumpLiveDebug(Mob carrier) {
        if (LIVE_DEBUG.isEmpty() || !(carrier.level() instanceof ServerLevel level)) {
            return;
        }
        for (java.util.UUID id : LIVE_DEBUG) {
            if (level.getEntity(id) instanceof net.minecraft.server.level.ServerPlayer sp) {
                HD2Enemies.logger().info("[HD2Enemies] SURFDBG #{} {} {}",
                        carrier.getId(), sp.getName().getString(), liveLine(sp));
            }
        }
    }

    /** Patch id -> how many players are standing on it. Debug readout only. */
    private final Map<Integer, Integer> occupancy = new HashMap<>();

    /**
     * Where each candidate's feet were at the previous acquire scan.
     * <p>
     * Needed for the swept acquire below, and the reason a falling player used to fall
     * straight through the back. A player at terminal velocity covers about 3.9 blocks per
     * tick, so the 0.6-block support window is crossed in a sixth of a tick - while the
     * acquire scan runs every ten ticks when nobody is riding. The point test could not
     * catch them at any scan rate that is affordable.
     */
    private final Map<Integer, Vec3> lastFoot = new HashMap<>();

    public RideableSurfaceComponent(List<RideSurfacePatch> patches) {
        this.patches = List.copyOf(patches);
    }

    public List<RideSurfacePatch> patches() {
        return patches;
    }

    public SurfaceTransform currentTransform() {
        return current;
    }

    public SurfaceTransform previousTransform() {
        return previous;
    }

    public Set<Integer> supportedPlayerIds() {
        return supportedPlayers;
    }

    public int supportedCount() {
        return supportedPlayers.size();
    }

    public long candidateQueries() {
        return candidateQueries;
    }

    public long narrowChecks() {
        return narrowChecks;
    }

    public long lastScanNanos() {
        return lastScanNanos;
    }

    public long avgScanNanos() {
        return avgScanNanos;
    }

    public Map<Integer, Integer> occupancy() {
        return occupancy;
    }

    // ------------------------------------------------------------------ tick

    /**
     * One server tick of the carrier.
     *
     * <p>Order matters and follows the research report's recommended sequence: the carrier has
     * already moved by the time this runs (it is called after {@code super.tick()}), so
     * {@code previous} and {@code current} bracket exactly the motion this tick produced. That
     * is what the riders need to be carried by.
     */
    public void serverTick(Mob carrier) {
        previous = current;
        current = ((IRideableCarrier) carrier).getSurfaceTransform();
        if (carrier.level() instanceof ServerLevel slPrune) {
            autoPruneSeen(slPrune.getGameTime());
        }

        // Section 129. Stamped with the tick, not incremented/decremented, so there is no
        // removal hook to forget on death, unload or dimension change.
        if (carrier.level() instanceof ServerLevel sl) {
            LAST_TICK_SEEN.put(carrier.getUUID(), sl.getGameTime());
        }

        if (ChargerDeck.ENABLED && carrier instanceof com.myhd2.hd2enemies.entity.terminid.BehemothChargerEntity c
                && !ChargerDeck.live(c)) {
            if (carrier.level() instanceof ServerLevel server) detachAll(server);
            lastFoot.clear();
            return;
        }
        updateRiders(carrier);

        if (scanDue(carrier)) {
            long start = System.nanoTime();
            acquireNearbyPlayers(carrier);
            lastScanNanos = System.nanoTime() - start;
            avgScanNanos = avgScanNanos == 0
                    ? lastScanNanos : (avgScanNanos * 7 + lastScanNanos) / 8;
        }
        pumpLiveDebug(carrier);
    }

    /**
     * Is an acquire scan due this tick?
     * <p>
     * <b>Every tick, and the low-frequency idle scan is deliberately gone.</b> The research
     * report suggests 10-20 ticks when nobody is near, and that is the right answer for a
     * carrier whose surface only has to be found by someone WALKING onto it. It is the wrong
     * answer here, and the arithmetic is not close:
     * <pre>
     *   the broad-phase band a falling player passes through
     *       = 3 above the box + 3.6 of box + 3 below  ~ 9.6 blocks
     *   a player at terminal velocity covers            ~ 3.9 blocks per tick
     *   so they are a candidate for                     ~ 2.5 ticks
     * </pre>
     * A ten-tick scan therefore has roughly a one-in-four chance of seeing them at all - and
     * if it does not, they have already landed and are gone. The first version of the swept
     * test was correct and still could not fire, because the scan never ran while they were
     * falling: reported as "I dropped onto it and went straight through" a second time.
     *
     * <p>The cost argument for the slow scan was that a query is expensive. It is not - it is
     * one {@code getEntitiesOfClass} against a tight box that returns nothing at all when
     * nobody is near. <b>A cheap query run often beats an expensive one run rarely</b>, and
     * the idle case is still effectively free because the box is small.
     */
    private boolean scanDue(Mob carrier) {
        return true;
    }

    // ------------------------------------------------------------------ broad phase

    private void acquireNearbyPlayers(Mob carrier) {
        if (!(carrier.level() instanceof ServerLevel level)) {
            return;
        }
        AABB query = carrier.getBoundingBox().inflate(
                BROAD_HORIZONTAL, BROAD_VERTICAL, BROAD_HORIZONTAL);

        // A level entity query, NOT the player list. The research report is explicit: walking
        // every player on the server to find the one standing on a creature is the N×M shape
        // that does not scale, and it is worse on a network with a proxy because the list
        // includes players in other worlds.
        List<ServerPlayer> candidates = level.getEntitiesOfClass(ServerPlayer.class, query,
                p -> p.isAlive() && !p.isSpectator() && !supportedPlayers.contains(p.getId()));
        candidateQueries += candidates.size();
        if (ChargerDeck.ENABLED) {
            // A swept crossing only makes sense between two consecutive nearby samples.
            lastFoot.keySet().removeIf(id -> !(level.getEntity(id) instanceof ServerPlayer p)
                    || !p.getBoundingBox().intersects(query) || !TitanDeck.eligible(p));
        }

        for (ServerPlayer player : candidates) {
            tryAcquire(carrier, player);
        }
    }

    // ------------------------------------------------------------------ narrow phase

    private void tryAcquire(Mob carrier, ServerPlayer player) {
        RideState state = SurfaceAttachments.stateOf(player);
        if (ChargerDeck.ENABLED) {
            if (state.isAttached()) {
                var old = player.level().getEntity(state.carrierId());
                if (old instanceof com.myhd2.hd2enemies.entity.terminid.BehemothChargerEntity previousOwner
                        && ChargerDeck.live(previousOwner)
                        && previousOwner.rideableSurface().supportedPlayerIds().contains(player.getId())
                        && previousOwner.getBoundingBox().inflate(BROAD_HORIZONTAL, BROAD_VERTICAL, BROAD_HORIZONTAL)
                                .intersects(player.getBoundingBox())) {
                    lastFoot.remove(player.getId());
                    return;
                }
                state.clear(0);
            }
            if (!TitanDeck.eligible(player) || player.getDeltaMovement().y > .05) {
                lastFoot.remove(player.getId());
                return;
            }
            state.tickCooldownOnce(player.tickCount);
        } else {
            state.tickCooldown();
        }
        if (state.reacquireCooldown() > 0) {
            lastFoot.remove(player.getId());
            return;
        }

        // Feet, not eye height: a player standing on a back has their eye 1.6 blocks up and
        // testing that against the shell would never match.
        Vec3 localFoot = current.worldToLocal(player.position());
        // The previous scan's foot position, for the swept test. Read BEFORE overwriting it.
        Vec3 previousFoot = lastFoot.put(player.getId(), localFoot);
        if (ChargerDeck.ENABLED && previousFoot != null && !player.onGround()
                && localFoot.y > previousFoot.y + .08) return;

        for (RideSurfacePatch patch : patches) {
            narrowChecks++;

            // ---- 1. the point test: already standing, or close enough ----
            if (patch.containsHorizontal(localFoot)) {
                double heightError = localFoot.y - patch.getHeight(localFoot.x, localFoot.z);
                // Above the surface: must be close, or it is a player walking past.
                // Below it: a small tolerance, because standing on a moving platform sinks a
                // little between ticks.
                // Keep magnetic capture below the shell. Let a jumping or descending player
                // reach the physical top first instead of pulling them out of the air.
                if (heightError <= (ChargerDeck.ENABLED ? .08 : SUPPORT_TOLERANCE_UP)
                        && heightError >= -SUPPORT_TOLERANCE_DOWN) {
                    attach(carrier, player, state, patch, localFoot);
                    return;
                }
            }

            // ---- 2. the SWEPT test: crossed the surface since the last scan ----
            //
            // Work order section 110, and the fix for "I flew above it, dropped, and went
            // straight through". A falling player moves too far per tick for a point test to
            // ever see them inside the tolerance window; what matters is that the SEGMENT they
            // travelled crossed the standing plane from above.
            //
            // The segment spans since the last acquire scan, not since the last tick, because
            // the scan is what is rare. Ten ticks of fall is plenty to cover the gap.
            Vec3 crossing = crossingPoint(previousFoot, localFoot, patch);
            if (crossing != null) {
                attach(carrier, player, state, patch, crossing);
                return;
            }
        }
    }

    /**
     * Where a downward segment crosses a patch's standing plane, or null.
     *
     * @param from previous foot position, carrier-local
     * @param to   current foot position, carrier-local
     */
    private Vec3 crossingPoint(Vec3 from, Vec3 to, RideSurfacePatch patch) {
        if (from == null) {
            return null;
        }
        double plane = patch.surfaceY();
        // Must go from at-or-above to at-or-below: an upward crossing is a jump leaving.
        if (!(from.y >= plane && to.y <= plane)) {
            return null;
        }
        double dy = from.y - to.y;
        if (dy < 1.0E-6D) {
            return null;
        }
        double t = (from.y - plane) / dy;
        Vec3 at = new Vec3(from.x + (to.x - from.x) * t, plane,
                from.z + (to.z - from.z) * t);
        return patch.containsHorizontal(at) ? at : null;
    }

    private void attach(Mob carrier, ServerPlayer player, RideState state,
                        RideSurfacePatch patch, Vec3 localFoot) {
        // ---- put the player ON the surface, through the normal movement path ----
        //
        // A swept attach fires after the player has already crossed the plane, so they are
        // below it - and `stillSupported` would fail on the very next tick, detaching them
        // again. They have to be lifted onto the standing height.
        //
        // `move`, not `teleportTo` (work order section 96): this goes through the same
        // collision and step-up path their own input does, so a lift that would put them
        // inside a block is resolved rather than ignored. The downward velocity is zeroed
        // because they have landed - leaving it would have the next tick's movement carry
        // them back through the surface.
        // Both directions, not just upward. A player who flew on and stopped is ABOVE the
        // patch, so the first version - which only ever lifted - detected them, "attached", and
        // dropped them again on the next tick.
        double lift = patch.getHeight(localFoot.x, localFoot.z) - localFoot.y;
        Vec3 motion = player.getDeltaMovement();
        // Move to the point ON the surface at their X/Z, not by a Y offset.
        //
        // The offset version was wrong for a swept attach: the crossing point is already on the
        // plane, so `lift` was 0, nothing moved, and the player stayed wherever they actually
        // were - which the log caught as "ATTACHED back_front at local (..., 1.41, ...), snapped
        // -0.00" while the patch is at 3.35. They were attached at a height they were not at.
        Vec3 onSurface = current.localToWorld(
                new Vec3(localFoot.x, patch.getHeight(localFoot.x, localFoot.z), localFoot.z));
        if (ChargerDeck.ENABLED && !freePath(player, onSurface)) return;
        player.setDeltaMovement(motion.x, 0.0D, motion.z);
        if (!ChargerDeck.ENABLED || onSurface.distanceToSqr(player.position()) > CORRECTION_EPSILON * CORRECTION_EPSILON) {
            movePlayer(player, onSurface);
        }
        lastFoot.remove(player.getId());
        // Re-read: where they actually ended up.
        Vec3 anchor = current.worldToLocal(player.position());

        state.attach(carrier.getId(), patch.id(), anchor);
        supportedPlayers.add(player.getId());
        occupancy.merge(patch.id(), 1, Integer::sum);
        note(String.format("ATTACHED %s at local (%.2f, %.2f, %.2f), snapped %.2f",
                patch.name(), anchor.x, anchor.y, anchor.z, -lift), carrier);
        HD2Enemies.logger().debug("[HD2Enemies] {} attached to {} surface {} at {}",
                player.getName().getString(), carrier.getId(), patch.id(), anchor);
    }

    // ------------------------------------------------------------------ supported

    private void updateRiders(Mob carrier) {
        if (supportedPlayers.isEmpty()) {
            return;
        }
        if (!(carrier.level() instanceof ServerLevel level)) {
            return;
        }
        // Copy: detach mutates the set, and iterating it directly is a ConcurrentModification.
        for (int playerId : new ArrayList<>(supportedPlayers)) {
            ServerPlayer player = (ServerPlayer) level.getEntity(playerId);
            if (player == null || !player.isAlive()) {
                removeRider(playerId, -1);
                continue;
            }
            updateSupportedPlayer(carrier, player);
        }
    }

    /**
     * Carries one rider by this tick's carrier motion, then re-projects where they ended up.
     *
     * <p><b>The order is the whole mechanism.</b> The anchor is not fixed - the player walks
     * around on the back - so it is re-read from the world position every tick rather than
     * treated as constant. Getting this backwards is what makes WASD on the back impossible:
     * the player moves, the next tick snaps them back to a stale anchor, and they appear
     * glued to one spot.
     */
    private void updateSupportedPlayer(Mob carrier, ServerPlayer player) {
        RideState state = SurfaceAttachments.stateOf(player);
        if (!state.isSupported() || state.carrierId() != carrier.getId()) {
            supportedPlayers.remove(player.getId());
            return;
        }

        // Which patch they are on, and where they are on it. Both looked up FIRST because the
        // carry below needs the patch's standing height.
        RideSurfacePatch patch = patchById(state.surfaceId());
        if (patch == null) {
            detach(carrier, player, RideMode.NONE, 0);
            return;
        }
        Vec3 local = current.worldToLocal(player.position());

        if (ChargerDeck.ENABLED) {
            if (!TitanDeck.eligible(player)) {
                detach(carrier, player, RideMode.NONE, 0);
                return;
            }
            if (!player.onGround() && local.y > patch.surfaceY() + .15
                    && local.y > state.localAnchor().y + .10 && player.getY() > player.yo + .06) {
                detach(carrier, player, RideMode.NONE, JUMP_COOLDOWN);
                return;
            }
            // Change patches in place before the height correction. The old height must
            // never drag someone back up after they crossed a seam or left the footprint.
            if (!patch.containsHorizontal(local)) {
                for (RideSurfacePatch next : patches) {
                    if (!stillSupported(local, next)) continue;
                    occupancy.computeIfPresent(patch.id(), (k, count) -> count <= 1 ? null : count - 1);
                    occupancy.merge(next.id(), 1, Integer::sum);
                    state.attach(carrier.getId(), next.id(), local);
                    patch = next;
                    break;
                }
            }
        }

        Vec3 motion = SurfaceTransform.delta(previous, current, state.localAnchor());

        // ---- horizontal ----
        //
        // The client already predicted this motion (see RideClientPrediction), so the position
        // arriving from the client normally ALREADY includes it and moving them again would
        // double the carrier's speed. The server's job here is only to catch the case where the
        // client did not predict - a player who just landed, or one whose client is behind - and
        // that is exactly what a correction is for.
        //
        // ⚠️ Only when the error is real. A per-tick teleport sets `awaitingTeleport`, which
        // makes the server ignore the client's movement packets entirely: the player could then
        // stand on the creature but not walk on it, and the camera stuttered because the client
        // was being yanked back every tick. That was the previous version.
        Vec3 target = player.position();

        // ---- vertical: hold them ON the surface, but never pull them UP ----
        //
        // The first version applied the carrier's delta and nothing else, and gravity then did
        // what gravity does: the log shows a rider sinking 3.35 -> 2.20 -> 1.76 at about
        // 0.03 blocks per tick until they fell out of the band and were dropped. Standing on a
        // logical plane means the plane has to hold them up every tick - a delta cannot, because
        // gravity is applied after it.
        //
        // Downward only. Pulling them up would make jumping impossible: the player would leave
        // the surface, still be inside the 1.6 tolerance, and be yanked straight back down. As
        // it is, a jump goes up freely and they land again on the way down.
        double surfaceWorldY = current.position().y
                + patch.getHeight(local.x, local.z);
        if (target.y < surfaceWorldY - CORRECTION_EPSILON
                && (!ChargerDeck.ENABLED || stillSupported(local, patch))) {
            target = new Vec3(target.x, surfaceWorldY, target.z);
        }
        if (target.distanceToSqr(player.position()) > CORRECTION_EPSILON * CORRECTION_EPSILON) {
            if (ChargerDeck.ENABLED && !freePath(player, target)) {
                detach(carrier, player, RideMode.NONE, JUMP_COOLDOWN);
                return;
            }
            movePlayer(player, target);
        }

        // Re-project: where is the player NOW, in the carrier's frame?
        local = current.worldToLocal(player.position());

        // Section 110: the support test is done against the surface as it is now, so a rider
        // carried forward by a fast charge is still supported at the new position rather than
        // being detached because the world moved under them.
        if (!stillSupported(local, patch)) {
            // Grace, not instant detach - see DETACH_GRACE_TICKS.
            int bad = outOfBandTicks.merge(player.getId(), 1, Integer::sum);
            if (bad < DETACH_GRACE_TICKS) {
                // Keep them anchored where they were and let the next tick decide. Their own
                // movement still applies, so they can walk back onto the patch.
                return;
            }
            double err = local.y - patch.getHeight(local.x, local.z);
            note(String.format("DETACHED: %s %s (heightError %+.2f, footprint %s, %d bad ticks)",
                    patch.name(),
                    patch.containsHorizontal(local) ? "out of height band" : "left footprint",
                    err, patch.containsHorizontal(local), bad), carrier);
            outOfBandTicks.remove(player.getId());
            detach(carrier, player, RideMode.NONE, 0);
            return;
        }
        outOfBandTicks.remove(player.getId());

        state.setLocalAnchor(local);
    }

    /**
     * Still standing, or did they walk off?
     * <p>
     * A player who steps off the edge keeps their own velocity and is NOT pulled back (section
     * 99). That is why this only detaches - it never nudges them toward the patch.
     */
    private boolean stillSupported(Vec3 local, RideSurfacePatch patch) {
        if (!patch.containsHorizontal(local)) {
            return false;
        }
        double heightError = local.y - patch.getHeight(local.x, local.z);
        return heightError <= SUPPORT_TOLERANCE_UP && heightError >= -SUPPORT_TOLERANCE_DOWN;
    }

    /**
     * Why is (or isn't) this entity on the surface? One line per patch, with the numbers.
     *
     * <p>Written after five failed attempts to fix "I cannot stand on it" by reasoning about the
     * code. The failure had four independent causes and three of them were found by reading;
     * the fourth took a disassembly. The next one gets measured instead.
     *
     * @return human-readable lines, empty when the component has no patches
     */
    public List<String> diagnose(net.minecraft.world.entity.Entity entity) {
        List<String> out = new ArrayList<>();
        Vec3 world = entity.position();
        Vec3 local = current.worldToLocal(world);
        out.add(String.format("  carrier pos=(%.2f, %.2f, %.2f) yaw=%.1f",
                current.position().x, current.position().y, current.position().z,
                current.yaw()));
        out.add(String.format("  your feet world=(%.2f, %.2f, %.2f) -> LOCAL=(%.2f, %.2f, %.2f)",
                world.x, world.y, world.z, local.x, local.y, local.z));
        out.add(String.format("  last event (%d ticks ago): %s",
                lastEventTick < 0 ? -1 : current == null ? -1
                        : entity.level().getGameTime() - lastEventTick, lastEvent));
        out.add(String.format("  supported now: %d   your mode: %s",
                supportedPlayers.size(),
                entity instanceof net.minecraft.server.level.ServerPlayer sp
                        ? SurfaceAttachments.stateOf(sp).mode() : "?"));
        for (RideSurfacePatch patch : patches) {
            boolean inFootprint = patch.containsHorizontal(local);
            double err = local.y - patch.getHeight(local.x, local.z);
            String verdict;
            if (!inFootprint) {
                verdict = String.format("NOT IN FOOTPRINT (X %.2f..%.2f, Z %.2f..%.2f)",
                        patch.minX(), patch.maxX(), patch.minZ(), patch.maxZ());
            } else if (err > SUPPORT_TOLERANCE_UP) {
                verdict = String.format("TOO HIGH by %.2f (max %.2f)", err, SUPPORT_TOLERANCE_UP);
            } else if (err < -SUPPORT_TOLERANCE_DOWN) {
                verdict = String.format("TOO LOW by %.2f (max %.2f)", -err, SUPPORT_TOLERANCE_DOWN);
            } else {
                verdict = "SUPPORTED";
            }
            out.add(String.format("  %-11s y=%.2f  heightError=%+.2f  %s",
                    patch.name(), patch.surfaceY(), err, verdict));
        }
        return out;
    }

    /**
     * Moves a player from the server, in a way that STICKS.
     *
     * <p><b>This is the whole reason the surface did not work, and it took a log to find.</b>
     * The first implementation used {@code player.move(MoverType.SELF, delta)}, which is the
     * normal entity movement path the work order asks for (section 96). It does not work on a
     * player. The log showed it exactly:
     * <pre>
     *   LOCAL(0.77, 3.35, -0.67) riders=1  ATTACHED, snapped 1.49    <- server put them on it
     *   LOCAL(0.79, 4.37, -0.64) riders=1                            <- client's next packet won
     *   3.83 -> 3.22 -> 2.55 -> 1.81 -> DETACHED -> ... -> ground
     * </pre>
     * A player's position is client-authoritative: the server moved them, the client had already
     * predicted its own fall, and the server accepted the client's packet. That is precisely the
     * rubber-band section 179 warns about, and no amount of tolerance tuning could fix it.
     *
     * <p>{@code ServerGamePacketListenerImpl#teleport} is the mechanism that does stick: it sends
     * a position packet AND sets {@code awaitingTeleport}, so the server ignores the client's
     * movement packets until the client confirms. It is not a teleport in the "skip the world"
     * sense - the destination is a small offset, and it is what makes a server-driven player
     * position possible at all.
     */
    private static boolean freePath(ServerPlayer player, Vec3 target) {
        Vec3 delta = target.subtract(player.position());
        if (delta.lengthSqr() > 4.0) return false;
        AABB travel = player.getBoundingBox().expandTowards(delta).deflate(1e-6);
        return !player.level().getBlockCollisions(player, travel).iterator().hasNext();
    }

    private static void movePlayer(ServerPlayer player, Vec3 target) {
        player.connection.teleport(target.x, target.y, target.z,
                player.getYRot(), player.getXRot());
        // ⚠️ Without this the player is KICKED with "Flying is not enabled on this server".
        // ServerGamePacketListenerImpl counts ticks a player spends off the ground without
        // permission to fly and disconnects past 80. Standing on a logical surface IS that, by
        // its definition - there is no block under them - so every rider trips it. resetPosition
        // is the method vanilla calls after its own teleports, and it clears the counter.
        player.connection.resetPosition();
    }

    /**
     * How far out of place a rider may be before the server corrects them, in blocks.
     * <p>
     * Small on purpose. The client predicts the carrier motion, so the normal error is zero and
     * this only catches the genuinely-out-of-place case. Every correction costs the client its
     * input for a tick, so it has to be rare.
     */
    private static final double CORRECTION_EPSILON = 0.05D;
    private int clientSample = Integer.MIN_VALUE;

    /**
     * The client's tick: keeps the transform pair current and returns how far a player standing
     * on the surface should be carried this tick.
     *
     * <p><b>Returns the motion instead of applying it</b>, because applying it means touching
     * {@code LocalPlayer} and this class is common code that a dedicated server loads. The
     * client-only caller does the application; see {@code RideClientPrediction}.
     *
     * <p>No acquire, no detach, no support bookkeeping: those are the server's decisions. The
     * client only needs to know how much the ground under the player moved, so that its own
     * physics produces a position the server will agree with.
     *
     * @return the carrier's motion for this tick, or {@link Vec3#ZERO} when the player is not on
     *         the surface
     */
    public Vec3 clientTick(Mob carrier, net.minecraft.world.entity.Entity player) {
        previous = current;
        current = ((IRideableCarrier) carrier).getSurfaceTransform();
        if (ChargerDeck.ENABLED) {
            int last = clientSample;
            clientSample = carrier.tickCount;
            if (clientSample - last != 1 || current.position().distanceToSqr(previous.position()) > 4
                    || Math.abs(Mth.wrapDegrees(current.yaw() - previous.yaw())) > 65) {
                previous = current;
                return Vec3.ZERO;
            }
            Vec3 anchor = previous.worldToLocal(player.position());
            return SurfaceTransform.delta(previous, current, anchor);
        }
        if (!isWithinSurfaceBand(player)) {
            return Vec3.ZERO;
        }
        Vec3 local = current.worldToLocal(player.position());
        return SurfaceTransform.delta(previous, current, local);
    }

    /**
     * World Y of the standing surface under this entity, or {@code NaN} when it is not on one.
     *
     * <p>Exposed so the client can hold itself up the same way the server would. Without it the
     * client predicted only the HORIZONTAL carry, gravity kept pulling it down, the server saw a
     * rider below the surface and corrected every tick - and a correction is a teleport, which
     * sets {@code awaitingTeleport} and yanks the camera. Reported as "the view keeps getting
     * pulled back".
     */
    public double surfaceYFor(net.minecraft.world.entity.Entity entity) {
        Vec3 local = current.worldToLocal(entity.position());
        for (RideSurfacePatch patch : patches) {
            if (!patch.containsHorizontal(local)) {
                continue;
            }
            double error = local.y - patch.getHeight(local.x, local.z);
            if (error >= -SUPPORT_TOLERANCE_DOWN && error <= BAND_ABOVE) {
                return current.position().y + patch.getHeight(local.x, local.z);
            }
        }
        return Double.NaN;
    }

    /**
     * Is this player inside the band where the surface owns them, rather than the collision box?
     *
     * <p><b>This is what stops the creature shoving its own rider off.</b> A player standing on
     * the back is INSIDE the entity's collision box - the box is 3.6 tall and the standing
     * height is 3.35 - so Minecraft's {@code pushEntities} pushed them out every tick. The
     * surface was geometrically correct and physically unusable: reported as "I dropped onto it
     * and I think I am being pushed away by the entity".
     *
     * <p><b>Geometric on purpose, so it needs no synced state.</b> The client predicts its own
     * movement, so an exemption the client could not evaluate would leave it pushing the player
     * locally while the server did not - textbook rubber-band. Both sides have the entity's
     * transform and the player's position, so both sides reach the same answer.
     *
     * <p>The band is deliberately generous ABOVE the surface. During the fall the player is
     * inside the box but not yet on the patch, and a tight band would have the creature shove
     * them sideways out of the landing zone before they ever got there.
     */
    public boolean isWithinSurfaceBand(net.minecraft.world.entity.Entity entity) {
        Vec3 local = current.worldToLocal(entity.position());
        for (RideSurfacePatch patch : patches) {
            if (!patch.containsHorizontal(local)) {
                continue;
            }
            double error = local.y - patch.getHeight(local.x, local.z);
            if (error >= -SUPPORT_TOLERANCE_DOWN && error <= BAND_ABOVE) {
                return true;
            }
        }
        return false;
    }

    /**
     * How far above a patch still counts as "landing on it" for the no-push exemption.
     * <p>
     * Covers a full fall through the collision box plus the acquire scan's reaction time. It
     * does NOT extend down to the ground: a player walking into the creature's flank is still
     * inside the box and is still pushed, which is what keeps the creature solid to walk into.
     */
    private static final double BAND_ABOVE = 4.0D;

    // ------------------------------------------------------------------ detach

    public void detach(Mob carrier, ServerPlayer player, RideMode mode, int cooldown) {
        RideState state = SurfaceAttachments.stateOf(player);
        int patchId = state.surfaceId();
        state.clear(cooldown);
        state.setMode(mode);
        removeRider(player.getId(), patchId);
    }

    private void removeRider(int playerId, int patchId) {
        supportedPlayers.remove(playerId);
        lastFoot.remove(playerId);
        outOfBandTicks.remove(playerId);
        if (patchId >= 0) {
            occupancy.computeIfPresent(patchId, (k, v) -> v <= 1 ? null : v - 1);
        }
    }

    /**
     * Throw a rider off (work order sections 103, 106-107).
     * <p>
     * The velocity is the player's own, PLUS the surface's motion, PLUS the impulse. Section
     * 107 is the reason for the middle term: a rider thrown off a charging Behemoth that only
     * received the impulse would drop straight down at the spot the creature has already left,
     * which reads as the shake having teleported them rather than thrown them.
     */
    public void eject(ServerPlayer player, Vec3 impulse) {
        RideState state = SurfaceAttachments.stateOf(player);
        if (!state.isSupported() || (ChargerDeck.ENABLED
                && (!(player.level().getEntity(state.carrierId()) instanceof IRideableCarrier owner)
                        || owner.rideableSurface() != this))) {
            return;
        }
        Vec3 surfaceMotion = SurfaceTransform.delta(previous, current, state.localAnchor());
        player.setDeltaMovement(player.getDeltaMovement().add(surfaceMotion).add(impulse));
        player.hurtMarked = true;
        if (ChargerDeck.ENABLED) removeRider(player.getId(), state.surfaceId());
        state.clear(EJECT_COOLDOWN);
    }

    /** Section 108: a crash throws everyone off. */
    public void ejectAll(ServerLevel level, Vec3 impulse) {
        for (int id : new ArrayList<>(supportedPlayers)) {
            if (level.getEntity(id) instanceof ServerPlayer p) {
                eject(p, impulse);
            }
        }
    }

    /**
     * Sections 104-107: buck every rider off, OUTWARD.
     *
     * <p>A single shared impulse is wrong for this one. A shake throws riders away from the
     * creature, so each rider's push has to point from the carrier's centre at them - a straight
     * up impulse would leave them all stacked on the same spot and reads as the surface
     * flickering rather than as being thrown off. The upward component is added on top of the
     * outward one.
     *
     * <p>Section 107's rule applies here too: the final velocity is the player's own, plus the
     * surface's, plus this impulse. {@link #eject} adds the surface term; a rider thrown off a
     * charging Behemoth who only received the impulse would drop straight down at a spot the
     * creature has already left.
     *
     * @param outward horizontal push away from the carrier, in blocks/tick
     * @param upward  vertical push, in blocks/tick
     */
    /**
     * Sections 104-107: throw every rider off, then let the caller start the cooldown.
     * <p>
     * ⚠️ <b>Creative-mode players are NOT thrown.</b> A creative player is standing on the
     * back to look at something, and being launched off every eight seconds makes the
     * creature impossible to inspect - which is exactly the report that produced this:
     * "只能站一会就会被甩出去 … 我用创造模式测的它应该没反应". The animation still plays,
     * so the shake is still visible and testable; only the impulse is withheld. A spectator
     * is skipped for the same reason.
     *
     * @param outward horizontal push away from the carrier, in blocks/tick
     * @param upward  vertical push, in blocks/tick
     * @return how many riders were actually thrown - 0 means everyone aboard was exempt
     */
    public int shakeOff(ServerLevel level, double outward, double upward) {
        int thrown = 0;
        for (int id : new ArrayList<>(supportedPlayers)) {
            if (!(level.getEntity(id) instanceof ServerPlayer p)) {
                continue;
            }
            if (p.isCreative() || p.isSpectator()) {
                continue;
            }
            Vec3 away = p.position().subtract(current.position());
            Vec3 flat = new Vec3(away.x, 0.0D, away.z);
            flat = flat.lengthSqr() > 1.0E-4D
                    ? flat.normalize().scale(outward)
                    : new Vec3(-Mth.sin(current.yaw() * Mth.DEG_TO_RAD), 0.0D,
                            Mth.cos(current.yaw() * Mth.DEG_TO_RAD)).scale(outward);
            eject(p, new Vec3(flat.x, upward, flat.z));
            thrown++;
        }
        return thrown;
    }

    /** Section 120/121: the carrier died or unloaded. Nobody is left holding a dead id. */
    public void detachAll(ServerLevel level) {
        for (int id : new ArrayList<>(supportedPlayers)) {
            if (level.getEntity(id) instanceof ServerPlayer p) {
                detach(null, p, RideMode.NONE, 0);
            } else {
                supportedPlayers.remove(id);
            }
        }
        supportedPlayers.clear();
        occupancy.clear();
    }

    /** The patch a rider is on, falling back to the one passed in when the id is stale. */
    private RideSurfacePatch patchOf(int id, RideSurfacePatch fallback) {
        RideSurfacePatch p = patchById(id);
        return p == null ? fallback : p;
    }

    private RideSurfacePatch patchById(int id) {
        for (RideSurfacePatch p : patches) {
            if (p.id() == id) {
                return p;
            }
        }
        return null;
    }
}
