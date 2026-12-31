package com.myhd2.hd2enemies.client.renderer;

import com.myhd2.hd2enemies.client.model.HiveGuardModel;
import com.myhd2.hd2enemies.entity.terminid.HiveGuardEntity;
import net.minecraft.client.renderer.entity.EntityRendererProvider;

/**
 * Renderer for the Terminid Hive Guard.
 * <p>
 * Identical in shape to {@link ScavengerRenderer} - the only species-specific fact a renderer
 * holds is which model to draw. Its extra size comes from {@code hitTransform.scale} in the
 * JSON, not from code.
 */
public class HiveGuardRenderer extends TerminidRenderer<HiveGuardEntity> {

    public HiveGuardRenderer(EntityRendererProvider.Context context) {
        super(context, new HiveGuardModel());
    }
}
