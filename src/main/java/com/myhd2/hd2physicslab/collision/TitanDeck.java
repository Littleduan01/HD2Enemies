package com.myhd2.hd2physicslab.collision;

import com.myhd2.hd2enemies.entity.terminid.BileTitanEntity;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Collision and contact queries share the same entity-local pose on both sides. */
public final class TitanDeck {
    private TitanDeck() {}
    public interface Source {
        DeckFrame hd2deck$frame();
        void hd2deck$update();
    }

    public static boolean eligible(Player player) {
        return player.isAlive() && !player.isSpectator() && !player.isPassenger()
                && !player.noPhysics && !player.getAbilities().flying && !player.isFallFlying();
    }

    private static List<BileTitanEntity> nearby(Player player, AABB sweep) {
        // Bounded section query in this dimension, also covering the feet of a double-size Titan.
        return player.level().getEntitiesOfClass(BileTitanEntity.class, sweep.inflate(6, 14, 6));
    }

    public static List<VoxelShape> collide(List<VoxelShape> original, Entity actor, Vec3 delta, AABB box) {
        if (!(actor instanceof Player player) || delta.y >= 0 || !eligible(player)
                || delta.lengthSqr() > 64 * 64) return original;
        AABB sweep = box.expandTowards(delta);
        List<BileTitanEntity> titans = nearby(player, sweep);
        if (titans.isEmpty()) return ChargerDeck.collide(original, player, box, sweep);
        List<VoxelShape> result = new ArrayList<>(original);
        for (BileTitanEntity titan : titans) {
            DeckFrame f = ((Source) titan).hd2deck$frame();
            // One-way support. No wall below the carapace, no ceiling when jumping up.
            if (f == null || !over(f, box)) continue;
            double y = height(f, box);
            if (box.minY < y - 1e-7 || sweep.minY >= y) continue;
            f.overlap(sweep.minX, sweep.minZ, sweep.maxX, sweep.maxZ,
                    (a, b, c, d) -> result.add(Shapes.box(a, y - .5 * f.scale(), b, c, y, d)));
        }
        return ChargerDeck.collide(result, player, box, sweep);
    }

    public static boolean over(DeckFrame f, AABB b) {
        return f.insideRim((b.minX+b.maxX)*.5, (b.minZ+b.maxZ)*.5)
                && f.overlap(b.minX, b.minZ, b.maxX, b.maxZ, null);
    }

    private static double height(DeckFrame f, AABB b) {
        return f.heightAt((b.minX+b.maxX)*.5, (b.minZ+b.maxZ)*.5);
    }

    public record Contact(int id, UUID uuid, ResourceKey<Level> dimension, int tick, DeckFrame frame) {}

    /** Invoked only by the server's stomp sweep. Fall through to vanilla damage with combat disabled. */
    public static boolean standingOn(BileTitanEntity owner, Player player) {
        if (!(owner instanceof Source) || owner.level() != player.level() || owner.level().isClientSide()
                || !eligible(player) || !player.onGround()) return false;
        Contact hit = contact(player);
        return hit != null && hit.id() == owner.getId() && hit.uuid().equals(owner.getUUID());
    }

    public static Contact contact(Player player) {
        return contact(player, player.getBoundingBox());
    }

    private static Contact contact(Player player, AABB box) {
        double best = .08;
        Contact hit = null;
        for (BileTitanEntity titan : nearby(player, box)) {
            DeckFrame f = ((Source) titan).hd2deck$frame();
            if (f == null) continue;
            double distance = Math.abs(height(f, box) - box.minY);
            if (distance > best || (distance == best && hit != null && hit.id() <= titan.getId())
                    || !over(f, box)) continue;
            hit = new Contact(titan.getId(), titan.getUUID(), player.level().dimension(), player.tickCount, f);
            best = distance;
        }
        return hit;
    }

    /** Before local movement, apply just the displacement between two samples of the same deck. */
    public static void carry(Player player, Contact last) {
        if (last == null || !eligible(player) || player.getDeltaMovement().y > .05
                || last.dimension() != player.level().dimension() || player.tickCount - last.tick() != 1) return;
        AABB feet = player.getBoundingBox();
        if (!(player.level().getEntity(last.id()) instanceof BileTitanEntity titan)
                || !last.uuid().equals(titan.getUUID()) || Math.abs(feet.minY - height(last.frame(), feet)) > .08
                || !over(last.frame(), feet)) return;
        DeckFrame now = ((Source) titan).hd2deck$frame();
        if (now == null) return;
        var shift = last.frame().carryTo(now, player.getX(), player.getZ());
        if (shift == null) return;
        Vec3 offset = new Vec3(shift.x(), 0, shift.z());
        if (player.isShiftKeyDown() && !over(now, feet.move(offset))) {
            // A crouching rider at the rim can grip through a turn without slipping past the edge.
            double angle = now.yaw() - last.frame().yaw();
            double x = player.getX() - last.frame().x(), z = player.getZ() - last.frame().z();
            offset = new Vec3(now.x() + Math.cos(angle)*x - Math.sin(angle)*z - player.getX(), 0,
                    now.z() + Math.sin(angle)*x + Math.cos(angle)*z - player.getZ());
        }
        // Tangential slip can change height on the tail. Resolve XZ before sampling the new Y.
        moveClipped(player, offset);
        AABB moved = player.getBoundingBox();
        if (over(now, moved)) {
            double dy = height(now, moved) - moved.minY + (shift.y() > 0 ? .03 : 0);
            moveClipped(player, new Vec3(0, dy, 0));
        }
    }

    /** Vanilla resolves Y before walking in XZ. Only a grounded foot can follow a small change
     * of support under its own step. Never magnetize a jumper or bridge an open edge. */
    public static Contact afterWalk(Player player, Vec3 start) {
        if (!player.onGround() || !eligible(player) || player.getDeltaMovement().y > .05) return null;
        AABB feet = player.getBoundingBox();
        double dx = start.x - player.getX(), dz = start.z - player.getZ();
        if (dx*dx + dz*dz > 1e-12 && dx*dx + dz*dz < 1) {
            AABB before = feet.move(dx, 0, dz);
            Contact old = contact(player, before);
            if (old != null && over(old.frame(), feet)) {
                step(player, height(old.frame(), feet));
            } else if (old == null) {
                ChargerDeck.stepAcross(player, before, feet);
            }
        }
        return contact(player);
    }

    static void step(Player player, double y) {
        double dy = y - player.getBoundingBox().minY;
        if (Math.abs(dy) <= player.maxUpStep()) moveClipped(player, new Vec3(0, dy, 0));
    }

    public static void moveClipped(Player player, Vec3 offset) {
        if (offset.lengthSqr() < 1e-12) return;
        AABB feet = player.getBoundingBox();
        var level = player.level();
        Vec3 safe = Entity.collideBoundingBox(player, offset, feet, level,
                level.getEntityCollisions(player, feet.expandTowards(offset)));
        player.setPos(player.position().add(safe));
    }
}
