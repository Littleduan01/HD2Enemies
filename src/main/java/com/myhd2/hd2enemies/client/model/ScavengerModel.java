package com.myhd2.hd2enemies.client.model;

import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.entity.terminid.ScavengerEntity;
import net.minecraft.resources.ResourceLocation;
import software.bernie.geckolib.model.GeoModel;

/**
 * GeckoLib model for the Terminid Scavenger.
 * <p>
 * <b>Thin on purpose.</b> The only thing a species owns here is <i>which three files</i> to
 * load. Nothing about rigs, bones or materials - that is all in the assets, and the shared
 * {@code TerminidRenderer} reads the rest from the species JSON.
 * <p>
 * ⚠️ <b>The assets this points at are PLACEHOLDERS</b> derived from the Warrior rig, so a
 * Scavenger currently renders as a Warrior. They exist so the whole chain - registration,
 * spawn, AI, damage pipeline, part destruction, death and bursting - can be verified before
 * any art exists. Replacing them is a file overwrite; no code changes.
 * <p>
 * Client only.
 */
public class ScavengerModel extends GeoModel<ScavengerEntity> {

    @Override
    public ResourceLocation getModelResource(ScavengerEntity animatable) {
        return ResourceLocation.fromNamespaceAndPath(HD2Enemies.MOD_ID, "geo/scavenger.geo.json");
    }

    @Override
    public ResourceLocation getTextureResource(ScavengerEntity animatable) {
        return ResourceLocation.fromNamespaceAndPath(HD2Enemies.MOD_ID,
                "textures/entity/scavenger.png");
    }

    @Override
    public ResourceLocation getAnimationResource(ScavengerEntity animatable) {
        return ResourceLocation.fromNamespaceAndPath(HD2Enemies.MOD_ID,
                "animations/scavenger.animation.json");
    }
}
