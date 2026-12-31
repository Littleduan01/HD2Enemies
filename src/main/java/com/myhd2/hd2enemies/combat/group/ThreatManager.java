package com.myhd2.hd2enemies.combat.group;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

import java.util.Map;
import java.util.UUID;

/**
 * Threat rules and target selection (task sections 22-23, 66).
 * <p>
 * Stateless on purpose: the per-group map lives in {@link TerminidGroup}, and threat
 * only ever changes through explicit events (spotted, damaged, killed) rather than a
 * periodic recompute. That keeps the strategic tick cheap.
 * <p>
 * The map is bounded by construction - entries are only ever added for players the
 * group has actually interacted with, and {@link TerminidGroup#clearThreat()} runs on
 * disengage.
 */
public final class ThreatManager {

    /** Spotted a player at all. */
    public static final double THREAT_SPOTTED = 10.0D;

    /** Threat per point of damage dealt to a member. */
    public static final double THREAT_PER_DAMAGE = 1.0D;

    /** A member died - whoever did it jumps to the top. */
    public static final double THREAT_KILL = 30.0D;

    private ThreatManager() {
    }

    /**
     * Picks the group's shared target: highest threat among players who are still
     * valid (online, alive, in the same level).
     * <p>
     * Ties break toward the closer player so the group does not dither between two
     * equally threatening targets. Returns null when nobody qualifies.
     */
    public static ServerPlayer selectTarget(TerminidGroup group, ServerLevel level,
                                            Vec3 groupPos) {
        ServerPlayer best = null;
        double bestThreat = Double.NEGATIVE_INFINITY;
        double bestDistance = Double.MAX_VALUE;

        for (Map.Entry<UUID, Double> entry : group.threatMap().entrySet()) {
            ServerPlayer player = level.getServer().getPlayerList().getPlayer(entry.getKey());
            if (player == null || !player.isAlive() || player.level() != level) {
                continue;
            }
            double threat = entry.getValue();
            double distance = player.position().distanceToSqr(groupPos);
            if (threat > bestThreat
                    || (threat == bestThreat && distance < bestDistance)) {
                best = player;
                bestThreat = threat;
                bestDistance = distance;
            }
        }
        return best;
    }

    /** Applies the kill bonus and returns the new threat value. */
    public static double addKillThreat(TerminidGroup group, UUID killer) {
        group.addThreat(killer, THREAT_KILL);
        return group.threatOf(killer);
    }

    /** Applies the damage-proportional threat and returns the new value. */
    public static double addDamageThreat(TerminidGroup group, UUID attacker, float damage) {
        group.addThreat(attacker, damage * THREAT_PER_DAMAGE);
        return group.threatOf(attacker);
    }
}
