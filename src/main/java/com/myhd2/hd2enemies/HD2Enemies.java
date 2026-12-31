package com.myhd2.hd2enemies;

import com.myhd2.hd2enemies.command.HD2EnemyCommand;
import com.myhd2.hd2enemies.registry.HD2Entities;
import com.mojang.logging.LogUtils;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import org.slf4j.Logger;

/**
 * HD2Enemies - MyHD2 Terminid runtime (integrated +  bile acid overhaul).
 */
@Mod(HD2Enemies.MOD_ID)
public final class HD2Enemies {

    public static final String MOD_ID = "hd2enemies";
    public static final String FALLBACK_VERSION = "0.6.5";
    private static final Logger LOGGER = LogUtils.getLogger();

    public static String version() {
        try {
            return net.neoforged.fml.ModList.get().getModContainerById(MOD_ID)
                    .map(container -> String.valueOf(container.getModInfo().getVersion()))
                    .orElse(FALLBACK_VERSION);
        } catch (Throwable ignored) {
            return FALLBACK_VERSION;
        }
    }

    public HD2Enemies(IEventBus modBus, net.neoforged.fml.ModContainer container) {
        com.myhd2.hd2physicslab.NetworkPhysics.install(modBus, container);
        HD2Entities.register(modBus);
        com.myhd2.hd2enemies.registry.HD2EnemyItems.register(modBus);
        modBus.addListener(HD2Entities::registerAttributes);
        modBus.addListener(com.myhd2.hd2enemies.network.BileAcidSyncPayload::register);
        modBus.addListener(com.myhd2.hd2enemies.network.RicochetVfxPayload::register);
        modBus.addListener(com.myhd2.hd2enemies.network.PenetrationVfxPayload::register);
        modBus.addListener(com.myhd2.hd2enemies.network.DebugStickActionPayload::register);
        com.myhd2.hd2enemies.registry.HD2EnemyParticles.register(modBus);
        com.myhd2.hd2enemies.surface.SurfaceAttachments.register(modBus);

        NeoForge.EVENT_BUS.addListener(
                com.myhd2.hd2enemies.data.TerminidDefinitionRegistry::onAddReloadListener);
        NeoForge.EVENT_BUS.addListener(
                com.myhd2.hd2enemies.combat.director.CombatConfigLoader::onAddReloadListener);
        com.myhd2.hd2enemies.item.DebugDuelStickEvents.register(NeoForge.EVENT_BUS);
        NeoForge.EVENT_BUS.addListener((RegisterCommandsEvent event) ->
                HD2EnemyCommand.register(event.getDispatcher()));

        LOGGER.info("[HD2Enemies] {} initialised - Terminid common runtime ready",
                version());
    }

    public static Logger logger() {
        return LOGGER;
    }
}
