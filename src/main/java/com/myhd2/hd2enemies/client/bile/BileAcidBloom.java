package com.myhd2.hd2enemies.client.bile;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.myhd2.hd2core.client.vfx.HD2VfxPipeline;
import com.myhd2.hd2enemies.HD2Enemies;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterShadersEvent;

import java.io.IOException;

/**
 * Registers the Bile Titan acid GLSL core shader ({@code bile_acid}) and routes its emissive
 * glow layer into the unified {@link HD2VfxPipeline} in HD2Core (batched into a single
 * per-frame Selective Bloom pass alongside ricochets and explosions).
 */
@EventBusSubscriber(modid = HD2Enemies.MOD_ID, value = Dist.CLIENT)
public final class BileAcidBloom {
    private static ShaderInstance acidShader;

    private BileAcidBloom() {
    }

    @SubscribeEvent
    public static void onRegisterShaders(RegisterShadersEvent event) {
        BileAcidRenderer.releaseBuffers();
        acidShader = null;
        try {
            event.registerShader(new ShaderInstance(
                    event.getResourceProvider(),
                    ResourceLocation.fromNamespaceAndPath(HD2Enemies.MOD_ID, "bile_acid"),
                    DefaultVertexFormat.POSITION_TEX_COLOR), shader -> acidShader = shader);
        } catch (IOException | RuntimeException ex) {
            HD2Enemies.logger().warn("[HD2Enemies] bile_acid shader failed to load; using fallback", ex);
        }
    }

    public static ShaderInstance acidShader() {
        return acidShader;
    }

    public static void release() {
        BileAcidRenderer.releaseBuffers();
        // Off-screen bloom FBO lifecycle is managed centrally by HD2Core's HD2SelectiveBloom.
    }

    /** Submits the emissive acid core pass to the frame's shared Selective Bloom batch. */
    public static void apply(Runnable emissiveEmitter, float strength) {
        HD2VfxPipeline.submitEmissive(emissiveEmitter, strength);
    }
}
