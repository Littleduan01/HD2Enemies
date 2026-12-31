package com.myhd2.hd2physicslab.collision;

import com.myhd2.hd2enemies.entity.terminid.BehemothChargerEntity;
import com.myhd2.hd2enemies.surface.RideSurfacePatch;
import com.myhd2.hd2enemies.surface.SurfaceTransform;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayList;
import java.util.List;

/** Collision for the existing ride patches. Attachment and ejection remain with the carrier. */
public final class ChargerDeck {
    private ChargerDeck() {}

    public static final boolean ENABLED = Boolean.parseBoolean(System.getProperty("hd2enemies.combat", "true"));

    public static boolean live(BehemothChargerEntity actor) {
        return actor.isAlive() && !actor.isRemoved() && !actor.isDying()
                && !actor.isEmerging() && !actor.isPassenger();
    }

    public static List<BehemothChargerEntity> nearby(Player p, AABB box) {
        return p.level().getEntitiesOfClass(BehemothChargerEntity.class, box.inflate(4, 5, 4), ChargerDeck::live);
    }

    public static RideSurfacePatch patchAt(BehemothChargerEntity actor, Vec3 at) {
        for (var patch : actor.rideableSurface().patches()) {
            if (patch.containsHorizontal(at)) return patch;
        }
        return null;
    }

    private static double floor(BehemothChargerEntity actor, AABB feet) {
        SurfaceTransform frame = actor.getSurfaceTransform();
        Vec3 local = frame.worldToLocal(feet.getCenter());
        RideSurfacePatch patch = patchAt(actor, local);
        return patch == null ? Double.NaN : frame.position().y + patch.getHeight(local.x, local.z);
    }

    /** Match the centre-of-foot test used by the server attachment. Since vanilla clips Y
     * before XZ, the temporary slab only has to cover the foot that made this query. */
    static List<VoxelShape> collide(List<VoxelShape> original, Player p, AABB feet, AABB sweep) {
        List<VoxelShape> result = original;
        for (var actor : nearby(p, sweep)) {
            double top = floor(actor, feet);
            if (!Double.isFinite(top) || feet.minY < top - 1e-7 || sweep.minY >= top) continue;
            if (result == original) result = new ArrayList<>(original);
            result.add(Shapes.box(feet.minX, top - .25, feet.minZ, feet.maxX, top, feet.maxZ));
        }
        return result;
    }

    static void stepAcross(Player player, AABB before, AABB after) {
        for (var actor : nearby(player, before)) {
            if (!(Math.abs(floor(actor, before) - before.minY) <= .08)) continue;
            double y = floor(actor, after);
            if (Double.isFinite(y)) TitanDeck.step(player, y);
            return;
        }
    }

    public static BehemothChargerEntity support(Player player) {
        AABB box = player.getBoundingBox();
        BehemothChargerEntity closest = null;
        double best = .08;
        for (var actor : nearby(player, box)) {
            double err = Math.abs(floor(actor, box) - box.minY);
            if (err < best || (err == best && (closest == null || actor.getId() < closest.getId()))) {
                closest = actor;
                best = err;
            }
        }
        return closest;
    }

    public static boolean canStep(BehemothChargerEntity actor, AABB feet, double maxStep) {
        return Math.abs(floor(actor, feet) - feet.minY) <= maxStep;
    }

    /** Run from the existing ride prediction event. The ride component remains the only
     * source of Charger displacement. Avoid accumulating it as player velocity. */
    public static void predict(Player player) {
        if (!TitanDeck.eligible(player)) return;
        Vec3 motion = null;
        double best = .09;
        int id = Integer.MAX_VALUE;
        for (var actor : nearby(player, player.getBoundingBox())) {
            var surface = actor.rideableSurface();
            Vec3 shift = surface.clientTick(actor, player);
            SurfaceTransform old = surface.previousTransform();
            Vec3 foot = old.worldToLocal(player.position());
            RideSurfacePatch patch = patchAt(actor, foot);
            if (patch == null) continue;
            double err = Math.abs(foot.y - patch.getHeight(foot.x, foot.z));
            if (err > best || (err == best && actor.getId() >= id)) continue;
            motion = shift;
            best = err;
            id = actor.getId();
        }
        if (motion == null || motion.lengthSqr() < 1e-12 || player.getDeltaMovement().y > .05
                || player.getDeltaMovement().y < -.17 || TitanDeck.contact(player) != null) return;
        TitanDeck.moveClipped(player, motion);
    }
}
