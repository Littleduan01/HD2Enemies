package com.myhd2.hd2enemies.client.renderer;

import com.myhd2.hd2enemies.client.model.BehemothChargerModel;
import com.myhd2.hd2enemies.entity.terminid.BehemothChargerEntity;
import net.minecraft.client.renderer.entity.EntityRendererProvider;

/**
 * Renderer for the Terminid Behemoth Charger.
 * <p>
 * Nine lines of body, same as the Scavenger's. Everything a renderer normally does
 * (severed-bone skipping, red-flash suppression, the death tip-over, the render scale, the
 * model diagnostic) lives in {@link TerminidRenderer} because none of it was ever
 * Warrior-specific - and the Charger is the first species with a genuinely different rig
 * (46 bones, six legs, four dismemberment stumps) to prove that claim.
 */
public class BehemothChargerRenderer extends TerminidRenderer<BehemothChargerEntity> {

    public BehemothChargerRenderer(EntityRendererProvider.Context context) {
        super(context, new BehemothChargerModel());
    }
}
