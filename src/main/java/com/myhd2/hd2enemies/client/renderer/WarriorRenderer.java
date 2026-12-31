package com.myhd2.hd2enemies.client.renderer;

import com.myhd2.hd2enemies.client.model.WarriorModel;
import com.myhd2.hd2enemies.entity.terminid.WarriorEntity;
import net.minecraft.client.renderer.entity.EntityRendererProvider;

/**
 * Renderer for the Terminid Warrior.
 * <p>
 * Deliberately thin. Everything it used to do - severed-bone skipping, the red-flash
 * suppression, the death tip-over, the model diagnostic, the render scale - moved into
 * {@link TerminidRenderer}, because none of it was ever Warrior-specific. What remains is the
 * only Warrior-specific fact: which model to draw.
 * <p>
 * That thinness is the point of E. A second creature should produce a class
 * shaped like this one, not a 218-line copy with the bone map swapped out.
 */
public class WarriorRenderer extends TerminidRenderer<WarriorEntity> {

    public WarriorRenderer(EntityRendererProvider.Context context) {
        super(context, new WarriorModel());
        // Scale, shadow and the per-entity bone skipping all come from the base; the JSON's
        // hitTransform.scale is applied per frame there.
    }
}
