package com.myhd2.hd2enemies.combat;

import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

/**
 * Sends particles far enough that an event can be seen from where it happened.
 *
 * <p><b>Why not {@code Level#sendParticles}.</b> That overload builds the packet with the
 * limiter ON, and the limiter is what decides who receives it:
 *
 * <pre>
 *   if (player.blockPosition().closerToCenterThan(pos, force ? 512.0 : 32.0)) send(packet);
 * </pre>
 *
 * <p>Thirty-two blocks. Everything past that got nothing - no error, no warning, the
 * particles simply were not sent. It surfaced as "from a distance you see absolutely
 * nothing, but the damage still lands": damage is resolved server-side and never cared.
 *
 * <p>For a hit flash the shooter is usually close enough that it did not matter. For the
 * breach and the reinforcement call it does - both are events the player is meant to be
 * able to see coming from across the map, and both were silently capped at 32 blocks.
 */
public final class FarParticles {

    private FarParticles() {
    }

    /** Emits one batch to every player, bypassing the 32-block send limit. */
    public static void send(ServerLevel level, ParticleOptions particle, Vec3 centre,
                            int count, double xd, double yd, double zd, double speed) {
        for (ServerPlayer player : level.players()) {
            level.sendParticles(player, particle, true,
                    centre.x, centre.y, centre.z, count, xd, yd, zd, speed);
        }
    }

    /** Emits one batch to every player, bypassing the 32-block send limit. */
    public static void send(ServerLevel level, ParticleOptions particle,
                            double x, double y, double z,
                            int count, double xd, double yd, double zd, double speed) {
        for (ServerPlayer player : level.players()) {
            level.sendParticles(player, particle, true, x, y, z, count, xd, yd, zd, speed);
        }
    }
}
