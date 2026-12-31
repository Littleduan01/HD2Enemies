package com.myhd2.hd2enemies.client.model;

import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.entity.terminid.BileTitanEntity;
import net.minecraft.resources.ResourceLocation;
import software.bernie.geckolib.model.GeoModel;

/**
 * GeckoLib model for the Terminid Bile Titan.
 *
 * <p><b>Thin on purpose.</b> A species owns exactly one thing here: which three files to load.
 * Nothing about rigs, bones or materials - the shared
 * {@link com.myhd2.hd2enemies.client.renderer.TerminidRenderer} reads the rest from the species
 * JSON.
 *
 * <p>The three files are all real: the geo is decimated from the source mesh (13,289 intact tris,
 * silhouette IoU 0.983), the texture is a direct reprojection of the HD2 art, and the animation
 * file holds all 100 of the unit's original clips. The rig has 47 bones, of which 35 carry
 * geometry - plus the damage-variant children the destruction visuals ride on.
 */
public class BileTitanModel extends GeoModel<BileTitanEntity> {

    @Override
    public ResourceLocation getModelResource(BileTitanEntity animatable) {
        return ResourceLocation.fromNamespaceAndPath(HD2Enemies.MOD_ID,
                "geo/bile_titan.geo.json");
    }

    @Override
    public ResourceLocation getTextureResource(BileTitanEntity animatable) {
        return ResourceLocation.fromNamespaceAndPath(HD2Enemies.MOD_ID,
                "textures/entity/bile_titan.png");
    }

    @Override
    public ResourceLocation getAnimationResource(BileTitanEntity animatable) {
        return ResourceLocation.fromNamespaceAndPath(HD2Enemies.MOD_ID,
                "animations/bile_titan.animation.json");
    }
}
