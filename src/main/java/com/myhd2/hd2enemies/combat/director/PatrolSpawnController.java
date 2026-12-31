package com.myhd2.hd2enemies.combat.director;

import com.myhd2.hd2enemies.combat.encounter.EncounterConfig;
import com.myhd2.hd2enemies.combat.encounter.PatrolSpawnGeometry;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * Where an automatic patrol is allowed to appear.
 *
 * <p>The rule is "never pop into existence in someone's face". Every candidate must be
 * <ul>
 *   <li>inside a loaded chunk (checked, never forced: {@code hasChunkAt} does not load),</li>
 *   <li>on solid ground with two blocks of clearance,</li>
 *   <li>out of any fluid,</li>
 *   <li>inside the configured annulus around the anchor player,</li>
 *   <li>and outside the anchor player's view centre.</li>
 * </ul>
 *
 * <p><b>Distance bands (added after a live-test failure).</b> The configured annulus is tried
 * first; if the world does not offer standable ground in it, the search relaxes towards the
 * player through the bands from {@link PatrolSpawnGeometry}, never closer than its floor. The
 * project's test arena is a platform a few blocks across in a void world, so without this every
 * candidate was over the void and automatic patrols could never spawn there at all - the
 * requirement is "not in the player's face", and the 24-block minimum is a POC number, not the
 * requirement.
 *
 * <p>The view check is horizontal only and is a dot product, not a raycast: a player staring at
 * the ground in front of them should not block a spawn behind the hill, and a raycast per
 * candidate would turn a bounded search into a chunk query. It is also deliberately a
 * <i>soft</i> constraint in the sense that it only rejects - if every candidate this pass falls
 * inside the cone, the pass places nothing and the next pass tries again.
 *
 * <p>Bounded by {@code patrolSpawnAttempts} <b>per band</b>; there is no scan, no flood fill and
 * no reachability graph (section 9 says explicitly not to build one).
 */
public final class PatrolSpawnController {

    private PatrolSpawnController() {
    }

    /**
     * A chosen anchor.
     *
     * @param position where the patrol should appear
     * @param band     which distance band it came from; anything but ring 0 means the configured
     *                 annulus had no standable ground
     */
    public record Anchor(Vec3 position, PatrolSpawnGeometry.Band band) {
    }

    /**
     * One bounded candidate search around a player: configured annulus first, then the closer
     * fallback bands.
     *
     * @return a standable position with the band it came from, or null when every candidate in
     *         every band was rejected
     */
    public static Anchor findAnchor(ServerLevel level, ServerPlayer reference,
                                    EncounterConfig config, RandomSource random) {
        if (level == null || reference == null || config == null || random == null) {
            return null;
        }
        List<PatrolSpawnGeometry.Band> bands;
        try {
            bands = PatrolSpawnGeometry.rings(config.patrolSpawnMinDistance(),
                    config.patrolSpawnMaxDistance());
        } catch (IllegalArgumentException e) {
            return null;
        }
        boolean cone = config.viewConeEnabled();
        double cosLimit = cone
                ? Math.cos(Math.toRadians(config.patrolViewConeDegrees())) : -1.0D;
        Vec3 look = cone ? reference.getLookAngle() : null;

        for (PatrolSpawnGeometry.Band band : bands) {
            Vec3 found = searchBand(level, reference, config, random, band, look, cosLimit);
            if (found != null) {
                return new Anchor(found, band);
            }
        }
        return null;
    }

    /** One band's worth of bounded candidates. */
    private static Vec3 searchBand(ServerLevel level, ServerPlayer reference,
                                   EncounterConfig config, RandomSource random,
                                   PatrolSpawnGeometry.Band band, Vec3 look, double cosLimit) {
        Vec3 origin = reference.position();
        double span = Math.max(0.0D, band.max() - band.min());

        for (int attempt = 0; attempt < config.patrolSpawnAttempts(); attempt++) {
            double angle = random.nextDouble() * Math.PI * 2.0D;
            double distance = band.min() + random.nextDouble() * span;
            double x = origin.x + Math.cos(angle) * distance;
            double z = origin.z + Math.sin(angle) * distance;

            BlockPos column = BlockPos.containing(x, origin.y, z);
            if (!isChunkLoaded(level, column)) {
                continue;
            }
            BlockPos surface = level.getHeightmapPos(
                    Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, column);
            if (!isChunkLoaded(level, surface) || !isStandable(level, surface)) {
                continue;
            }
            Vec3 candidate = new Vec3(surface.getX() + 0.5D, surface.getY(),
                    surface.getZ() + 0.5D);
            double actual = candidate.distanceTo(origin);
            // The heightmap can move a candidate outside its band on a cliff face. Compared
            // against the band this attempt drew from, not against the configured one - the
            // whole point of a fallback band is to accept a closer point.
            if (actual < band.min() || actual > band.max()) {
                continue;
            }
            if (look != null && insideViewCone(look, cosLimit, origin, candidate)) {
                continue;
            }
            return candidate;
        }
        return null;
    }

    /**
     * True when the candidate's chunk is already loaded.
     *
     * <p>Queried through the chunk source rather than through a heightmap call, because a
     * heightmap query on an unloaded chunk would <b>load</b> it - and an encounter scheduler that
     * force-loads a ring of chunks around every player is a memory leak with a nice name. The
     * work order says "loaded or safely accessible"; this is the "loaded" half, and the next
     * pass retries.
     */
    private static boolean isChunkLoaded(ServerLevel level, BlockPos pos) {
        return level.getChunkSource().hasChunk(pos.getX() >> 4, pos.getZ() >> 4);
    }

    /** Solid floor, two blocks of clearance, no fluid - the same test patrol targets use. */
    static boolean isStandable(ServerLevel level, BlockPos surface) {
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

    /**
     * True when the candidate sits near the centre of the player's view.
     *
     * <p>Flattened to the horizontal plane on purpose: looking down at your feet must not veto a
     * spawn thirty blocks away behind you, and a spawn on a cliff above the player is neither
     * "in front" nor hidden.
     */
    private static boolean insideViewCone(Vec3 look, double cosLimit, Vec3 origin, Vec3 candidate) {
        if (look == null) {
            return false;
        }
        double lx = look.x;
        double lz = look.z;
        double length = Math.sqrt(lx * lx + lz * lz);
        if (length < 1.0E-4D) {
            return false; // looking straight up or down - no horizontal view centre at all
        }
        double dx = candidate.x - origin.x;
        double dz = candidate.z - origin.z;
        double distance = Math.sqrt(dx * dx + dz * dz);
        if (distance < 1.0E-4D) {
            return false;
        }
        double dot = (lx / length) * (dx / distance) + (lz / length) * (dz / distance);
        return dot > cosLimit;
    }

    /**
     * Distance from a position to the closest player in the snapshot.
     *
     * <p>Takes the snapshot rather than querying the level: the scheduler pass already has the
     * list, and an AABB query per group per pass is exactly the kind of per-tick world scan the
     * work order rules out. A mission with no players returns a negative value, which the
     * recycle policy reads as "out of range" - an abandoned mission should drain itself.
     */
    public static double nearestPlayerDistance(ServerLevel level, Vec3 position,
                                               List<ServerPlayer> players) {
        if (level == null || position == null || players == null || players.isEmpty()) {
            return -1.0D;
        }
        double best = Double.MAX_VALUE;
        for (ServerPlayer player : players) {
            if (player == null || !player.isAlive() || player.level() != level) {
                continue;
            }
            best = Math.min(best, player.position().distanceTo(position));
        }
        return best == Double.MAX_VALUE ? -1.0D : best;
    }
}
