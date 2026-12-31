package com.myhd2.hd2enemies.client;

import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.client.renderer.BehemothChargerRenderer;
import com.myhd2.hd2enemies.client.renderer.BileTitanRenderer;
import com.myhd2.hd2enemies.client.renderer.HiveGuardRenderer;
import com.myhd2.hd2enemies.client.renderer.ScavengerRenderer;
import com.myhd2.hd2enemies.client.renderer.WarriorRenderer;
import com.myhd2.hd2enemies.registry.HD2Entities;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;

/**
 * Client-only wiring.
 * <p>
 * {@code value = Dist.CLIENT} is what keeps this class - and everything it
 * references (renderer, model, PoseStack, ...) - out of the dedicated server.
 * The dedicated server must never load these classes.
 */
@EventBusSubscriber(modid = HD2Enemies.MOD_ID, bus = EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class HD2EnemiesClient {

    private HD2EnemiesClient() {
    }

    @SubscribeEvent
    public static void registerRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerEntityRenderer(HD2Entities.WARRIOR.get(), WarriorRenderer::new);
        event.registerEntityRenderer(HD2Entities.SCAVENGER.get(), ScavengerRenderer::new);
        event.registerEntityRenderer(HD2Entities.HIVE_GUARD.get(), HiveGuardRenderer::new);
        event.registerEntityRenderer(HD2Entities.BEHEMOTH_CHARGER.get(),
                BehemothChargerRenderer::new);
        event.registerEntityRenderer(HD2Entities.BILE_TITAN.get(), BileTitanRenderer::new);
        HD2Enemies.logger().info("[HD2Enemies] client renderers registered: warrior, "
                + "scavenger, hive_guard, behemoth_charger");
    }

    /**
     * Acid & impact visuals now use the unified HD2Core / HD2Weapons VFX pipelines directly;
     * legacy custom Terminid particle providers (BILE_GLOW, BLOOD_SPLASH) were retired in .
     */
    /**
     * Loads the species definitions on the <b>client</b>.
     * <p>
     * <b>Why this is not redundant with the server-side listener.</b>
     * {@code AddReloadListenerEvent} only fires when server resources are built - i.e. on a
     * dedicated server or an integrated one. A client joining a remote server never builds
     * them, so {@code TerminidDefinitionRegistry} stayed empty there and the renderer fell
     * back to an empty definition. The symptoms were exactly what a missing definition would
     * predict: the rig drew at scale 1.0 instead of 1.5, and destroyed limbs did not
     * disappear because {@code brokenVisual.hideBones} was nowhere to be read from.
     * <p>
     * The old hardcoded {@code Map<bone, BodyPart>} in the renderer hid this: it meant the
     * client needed no definition at all, so moving that mapping into the JSON - which is
     * the right place for it - silently introduced a client-only dependency on data the
     * client was not loading. This listener is the fix.
     * <p>
     * The client reads the same {@code data/hd2enemies/enemies/*.json} from its own mod jar,
     * so both sides agree without any network sync.
     */
    @SubscribeEvent
    public static void registerClientReloadListeners(
            net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent event) {
        event.registerReloadListener(
                com.myhd2.hd2enemies.data.TerminidDefinitionRegistry.RELOAD_LISTENER);
    }
}
