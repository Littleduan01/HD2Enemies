package com.myhd2.hd2enemies.client.model;

import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.entity.terminid.BehemothChargerEntity;
import net.minecraft.resources.ResourceLocation;
import software.bernie.geckolib.model.GeoModel;

/**
 * GeckoLib model for the Terminid Behemoth Charger.
 * <p>
 * <b>Thin on purpose.</b> A species owns exactly one thing here: which three files to load.
 * Nothing about rigs, bones or materials - the shared {@link com.myhd2.hd2enemies.client
 * .renderer.TerminidRenderer} reads the rest from the species JSON.
 * <p>
 * Unlike the first three species, <b>these are not placeholders.</b> The geo is decimated
 * from the real source mesh (18,149 tris, silhouette IoU 0.995 against it on all four
 * views), the texture is a direct reprojection of the HD2 art, and the animation file holds
 * all 143 of the unit's original clips. The rig has 46 bones, of which 42 carry geometry.
 */
public class BehemothChargerModel extends GeoModel<BehemothChargerEntity> {

    @Override
    public ResourceLocation getModelResource(BehemothChargerEntity animatable) {
        return ResourceLocation.fromNamespaceAndPath(HD2Enemies.MOD_ID,
                "geo/behemoth_charger.geo.json");
    }

    @Override
    public ResourceLocation getTextureResource(BehemothChargerEntity animatable) {
        return ResourceLocation.fromNamespaceAndPath(HD2Enemies.MOD_ID,
                "textures/entity/behemoth_charger.png");
    }

    @Override
    public ResourceLocation getAnimationResource(BehemothChargerEntity animatable) {
        return ResourceLocation.fromNamespaceAndPath(HD2Enemies.MOD_ID,
                "animations/behemoth_charger.animation.json");
    }
}
