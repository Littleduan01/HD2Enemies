package com.myhd2.hd2enemies.client.model;

import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.entity.terminid.HiveGuardEntity;
import net.minecraft.resources.ResourceLocation;
import software.bernie.geckolib.model.GeoModel;

/**
 * GeckoLib model for the Terminid Hive Guard.
 * <p>
 * Same shape as every other species model: which three files, nothing else.
 * <p>
 * ⚠️ <b>The assets this points at are PLACEHOLDERS</b> derived from the Warrior rig.
 * See {@link ScavengerModel} for why they exist and what replaces them.
 * <p>
 * Client only.
 */
public class HiveGuardModel extends GeoModel<HiveGuardEntity> {

    @Override
    public ResourceLocation getModelResource(HiveGuardEntity animatable) {
        return ResourceLocation.fromNamespaceAndPath(HD2Enemies.MOD_ID, "geo/hive_guard.geo.json");
    }

    @Override
    public ResourceLocation getTextureResource(HiveGuardEntity animatable) {
        return ResourceLocation.fromNamespaceAndPath(HD2Enemies.MOD_ID,
                "textures/entity/hive_guard.png");
    }

    @Override
    public ResourceLocation getAnimationResource(HiveGuardEntity animatable) {
        return ResourceLocation.fromNamespaceAndPath(HD2Enemies.MOD_ID,
                "animations/hive_guard.animation.json");
    }
}
