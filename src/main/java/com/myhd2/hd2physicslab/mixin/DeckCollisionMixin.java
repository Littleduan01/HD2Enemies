package com.myhd2.hd2physicslab.mixin;

import com.myhd2.hd2physicslab.collision.TitanDeck;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import java.util.List;

@Mixin(value = Entity.class, remap = false)
public abstract class DeckCollisionMixin {
    @ModifyVariable(method = "collideBoundingBox", at = @At("HEAD"), argsOnly = true, index = 4, remap = false)
    private static List<VoxelShape> hd2deck$add(List<VoxelShape> collisions, Entity entity, Vec3 movement, AABB box) {
        return TitanDeck.collide(collisions, entity, movement, box);
    }
}
