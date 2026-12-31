package com.myhd2.hd2enemies.client.model;

import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.entity.terminid.WarriorEntity;
import net.minecraft.resources.ResourceLocation;
import software.bernie.geckolib.model.GeoModel;

/**
 * GeckoLib model for the Terminid Warrior.
 * <p>
 * The geometry uses {@code poly_mesh} (42 bones, 35 meshes, 2213 triangles).
 * GeckoLib 4.9.2 parses this natively - verified in
 * {@code software.bernie.geckolib.loading.json.raw.PolyMesh} - so no PolyMesh
 * extension mod is required.
 * <p>
 * Client only.
 */
public class WarriorModel extends GeoModel<WarriorEntity> {

    @Override
    public ResourceLocation getModelResource(WarriorEntity animatable) {
        return ResourceLocation.fromNamespaceAndPath(HD2Enemies.MOD_ID, "geo/warrior.geo.json");
    }

    @Override
    public ResourceLocation getTextureResource(WarriorEntity animatable) {
        return ResourceLocation.fromNamespaceAndPath(HD2Enemies.MOD_ID, "textures/entity/warrior.png");
    }

    @Override
    public ResourceLocation getAnimationResource(WarriorEntity animatable) {
        return ResourceLocation.fromNamespaceAndPath(HD2Enemies.MOD_ID, "animations/warrior.animation.json");
    }
}
