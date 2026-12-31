package com.myhd2.hd2enemies.combat.group;

import com.myhd2.hd2core.mission.MissionPatrolSignals;
import com.myhd2.hd2core.mission.MissionWorldLayout;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * Steers non-guard Terminid patrols intentionally toward active incomplete objectives,
 * undestroyed nests, and the extraction point (ONLY once extraction has been called).
 * When already inside the standoff radius, patrols orbit around the site instead of clumping.
 * Can be disabled with {@code -Dhd2enemies.patrolAttraction=false}.
 */
public final class PatrolGuidance {

    public enum Kind { OBJECTIVE, NEST, EXTRACTION }

    public record Target(String id, double x, double y, double z, Kind kind, boolean active) {}

    public static final double DEFAULT_ATTRACTION_CHANCE = 0.65D;
    public static final double DEFAULT_STANDOFF_RADIUS = 14.0D;
    public static final double MAX_STEP_BLOCKS = 26.0D;

    private PatrolGuidance() {}

    public static boolean enabled() {
        return !"false".equalsIgnoreCase(System.getProperty("hd2enemies.patrolAttraction", "true"));
    }

    /** Builds active attraction targets from MissionWorldLayout + MissionPatrolSignals. */
    public static List<Target> collectTargets(ServerLevel level) {
        MissionWorldLayout layout = MissionWorldLayout.get(level);
        if (layout == null) return List.of();
        var dim = level.dimension();
        List<Target> out = new ArrayList<>(layout.objectives().size() + 1);
        for (var obj : layout.objectives()) {
            boolean done = MissionPatrolSignals.isSlotDone(dim, obj.slotId());
            if (done) continue;
            Kind kind = obj.definitionId().contains("nest") ? Kind.NEST : Kind.OBJECTIVE;
            out.add(new Target(obj.slotId(),
                    obj.anchor().getX() + 0.5D, obj.anchor().getY(), obj.anchor().getZ() + 0.5D,
                    kind, true));
        }
        if (MissionPatrolSignals.isExtractionCalled(dim) && layout.extractionSite() != null) {
            var e = layout.extractionSite();
            out.add(new Target("extraction", e.x() + 0.5D, e.padY() + 1.0D, e.z() + 0.5D,
                    Kind.EXTRACTION, true));
        }
        return out;
    }

    /**
     * Pure target-selection helper (unit-testable without Minecraft ServerLevel).
     *
     * @return desired XZ waypoint to project onto the terrain heightmap, or null to fall back to random patrol
     */
    public static double[] chooseWaypointXZ(double gx, double gz, List<Target> targets,
                                            boolean extractionCalled, double attractionChance,
                                            double standoffRadius, double rollChance,
                                            double rollPick, double orbitAngle) {
        if (targets == null || targets.isEmpty() || attractionChance <= 0.0D || rollChance >= attractionChance) {
            return null;
        }
        List<Target> eligible = new ArrayList<>(targets.size());
        double totalWeight = 0.0D;
        double[] weights = new double[targets.size()];
        for (Target t : targets) {
            if (!t.active()) continue;
            if (t.kind() == Kind.EXTRACTION && !extractionCalled) continue;
            double dist = Math.hypot(t.x() - gx, t.z() - gz);
            // Weight closer sites higher, give active extraction a strong pull.
            double w = 1.0D / Math.max(20.0D, dist);
            if (t.kind() == Kind.EXTRACTION) w *= 2.5D;
            weights[eligible.size()] = w;
            totalWeight += w;
            eligible.add(t);
        }
        if (eligible.isEmpty() || totalWeight <= 0.0D) return null;
        double pick = Math.max(0.0D, Math.min(0.999999D, rollPick)) * totalWeight;
        Target chosen = eligible.get(eligible.size() - 1);
        double acc = 0.0D;
        for (int i = 0; i < eligible.size(); i++) {
            acc += weights[i];
            if (pick <= acc) {
                chosen = eligible.get(i);
                break;
            }
        }
        double dx = chosen.x() - gx;
        double dz = chosen.z() - gz;
        double dist = Math.hypot(dx, dz);
        if (dist <= standoffRadius + 6.0D) {
            // Orbit around the site instead of piling directly onto the anchor.
            return new double[]{
                    chosen.x() + Math.cos(orbitAngle) * standoffRadius,
                    chosen.z() + Math.sin(orbitAngle) * standoffRadius
            };
        }
        double step = Math.min(MAX_STEP_BLOCKS, dist - standoffRadius);
        return new double[]{gx + (dx / dist) * step, gz + (dz / dist) * step};
    }

    public static double[] chooseWaypointXZ(Vec3 groupCenter, ServerLevel level, RandomSource random) {
        if (!enabled()) return null;
        List<Target> targets = collectTargets(level);
        if (targets.isEmpty()) return null;
        boolean evac = MissionPatrolSignals.isExtractionCalled(level.dimension());
        return chooseWaypointXZ(groupCenter.x, groupCenter.z, targets, evac,
                DEFAULT_ATTRACTION_CHANCE, DEFAULT_STANDOFF_RADIUS,
                random.nextDouble(), random.nextDouble(), random.nextDouble() * Math.PI * 2.0D);
    }
}
