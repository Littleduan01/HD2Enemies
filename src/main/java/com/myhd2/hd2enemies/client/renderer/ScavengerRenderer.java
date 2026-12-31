package com.myhd2.hd2enemies.client.renderer;

import com.myhd2.hd2enemies.client.model.ScavengerModel;
import com.myhd2.hd2enemies.entity.terminid.ScavengerEntity;
import net.minecraft.client.renderer.entity.EntityRendererProvider;

/**
 * Renderer for the Terminid Scavenger.
 * <p>
 * Nine lines of body - which is the number that matters for F's central
 * question. Everything a renderer normally does (severed-bone skipping, red-flash
 * suppression, the death tip-over, the render scale, the model diagnostic) is in
 * {@link TerminidRenderer} because none of it was ever Warrior-specific.
 * <p>
 * Compare with {@code WarriorRenderer}: 218 lines before 0005E, 24 after. This class is the
 * evidence that the refactor holds for a creature that did not exist when it was written.
 */
public class ScavengerRenderer extends TerminidRenderer<ScavengerEntity> {

    public ScavengerRenderer(EntityRendererProvider.Context context) {
        super(context, new ScavengerModel());
    }
}
