package com.myhd2.hd2physicslab;

import com.myhd2.hd2physicslab.net.MeshClockPulse;
import com.myhd2.hd2physicslab.net.OrdinaryShotPayload;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

public final class NetworkPhysics {
    private NetworkPhysics() {}

    // Authored Titan leg lengths are in blocks at 1x. Preserve the existing actor at other scales.
    static boolean permits(com.myhd2.hd2enemies.entity.TerminidEntity actor) {
        return !(actor instanceof com.myhd2.hd2enemies.entity.terminid.BileTitanEntity)
                || Math.abs(MeshHit.renderScaleOf(actor) - 1.0) <= 1e-6;
    }

    public static void install(IEventBus modBus, net.neoforged.fml.ModContainer modContainer) {
        if (!Boolean.parseBoolean(System.getProperty("hd2enemies.combat", "true"))) return;
        System.getLogger("HD2Enemies").log(System.Logger.Level.INFO,
                "[combat] enabled, packaged gait and server-authoritative hits");
        PhysicsBackend.init(modContainer);
        if (FMLEnvironment.dist == Dist.DEDICATED_SERVER) {
            modBus.addListener((net.neoforged.fml.event.lifecycle.FMLLoadCompleteEvent event) ->
                    AnimClock.preloadGeometry());
        }
        NetworkChain.load();
        modBus.addListener((net.neoforged.fml.event.lifecycle.FMLLoadCompleteEvent event) ->
                TitanAttackRig.preload());
        LabReactions.init();
        if (CollapsePolicy.ENABLED) Collapse.init();
        Impulse.init();
        com.myhd2.hd2core.debug.CombatTrace.onCombatChanged(enabled -> {
            if (enabled) MeshTimings.start();
            else MeshTimings.clear();
        });
        if (FMLEnvironment.dist == Dist.CLIENT) {
            com.myhd2.hd2physicslab.net.AnimStateClient.register();
        }
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.tick.EntityTickEvent.Post event) -> {
            if (event.getEntity() instanceof com.myhd2.hd2enemies.entity.TerminidEntity t) {
                AnimClock.update(t);
                if (!t.level().isClientSide()) {
                    if (t.isDying()) {
                        MeshTargetHistory.forget(t);
                    } else {
                        LabReactions.tick(t);
                        MeshTargetHistory.record(t);
                    }
                }
            }
        });
        NeoForge.EVENT_BUS.addListener(AnimClock::onStartTracking);
        NeoForge.EVENT_BUS.addListener(AnimClock::onLeave);
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent event) -> {
            if (!event.getLevel().isClientSide()
                    && event.getEntity() instanceof com.myhd2.hd2enemies.entity.TerminidEntity t) {
                TitanHandoff.forget(t.getUUID());
                CombatGait.release(t);
                MeshTargetHistory.forget(t);
                TitanPoseHistory.forget(t.getUUID());
                LabReactions.forget(t.getUUID());
                Impulse.forget(t.getUUID());
                Collapse.forget(t.getUUID());
            }
        });
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.server.ServerStoppedEvent event) -> {
            OrdinaryMesh.configure(false);
            MeshTimings.clear();
            MeshTargetHistory.clear();
            TitanPoseHistory.clear();
            TitanHandoff.clear();
            LabReactions.clear();
            LegDamageWatch.clear();
            Impulse.clear();
            Collapse.clear();
            RenderTimeServer.clear();
            com.myhd2.hd2enemies.entity.TerminidEntity.clearCorpses(null);
        });
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedOutEvent event) ->
                RenderTimeServer.forget(event.getEntity().getUUID()));
        StaticMeshShots.register();
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.server.ServerAboutToStartEvent event) ->
                CombatGait.configure(PhysicsBackend.takeoverConfigured()));
        NeoForge.EVENT_BUS.addListener((ServerStartingEvent event) -> {
            OrdinaryMesh.configure(PhysicsBackend.ordinaryConfigured());
            MeshHit.setEnabled(PhysicsBackend.meshHitsConfigured());
            // MeshTimings is driven solely by the /hd2trace combat hot toggle (default OFF).
            if (com.myhd2.hd2core.debug.CombatTrace.combat()) MeshTimings.start();
            else MeshTimings.clear();
            System.getLogger("HD2Enemies").log(System.Logger.Level.INFO,
                    "[combat] ordinary=" + PhysicsBackend.ordinaryConfigured()
                            + " mesh=" + MeshHit.enabled()
                            + " gait=" + CombatGait.enabled()
                            + " gaitImpulse=" + CombatGait.GAIT_IMPULSE
                            + " gaitAnchor=" + CombatGait.GAIT_ANCHOR
                            + " gaitPitch=" + CombatGait.GAIT_PITCH
                            + " parity=" + CombatGait.PARITY_LOG
                            + " reactions=" + LabReactions.enabled
                            + " reactionClips=" + ReactionClips.loadedCount()
                            + " collapse=" + CollapsePolicy.ENABLED
                            + " autoRise=" + LabRecovery.autoRise
                            + " backend=" + PhysicsBackend.id());
        });
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedInEvent event) -> {
            if (event.getEntity() instanceof net.minecraft.server.level.ServerPlayer player) OrdinaryMesh.sync(player);
        });
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.tick.PlayerTickEvent.Post event) -> {
            if (event.getEntity() instanceof net.minecraft.server.level.ServerPlayer player) OrdinaryMesh.pulse(player);
        });
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.tick.ServerTickEvent.Post event) -> {
            if (CollapsePolicy.ENABLED) Collapse.tick(event.getServer());
            Impulse.tick(event.getServer());
            CombatGait.tick(event.getServer());
            TitanHandoff.finishTick(event.getServer());
            LabReactions.finishTick(event.getServer());
        });
        NeoForge.EVENT_BUS.addListener(LegDamageWatch::onJoin);
        NeoForge.EVENT_BUS.addListener(DownedState::onJoin);
        NeoForge.EVENT_BUS.addListener(CombatGait::join);
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.level.LevelEvent.Unload event) -> {
            if (event.getLevel() instanceof net.minecraft.server.level.ServerLevel level) {
                var dim = level.dimension();
                CombatGait.releaseAll(level.getServer(), dim);
                LabReactions.releaseDimension(dim);
                TitanPoseHistory.releaseDimension(dim);
                MeshTargetHistory.releaseDimension(dim);
                com.myhd2.hd2enemies.entity.TerminidEntity.clearCorpses(dim);
            }
        });
        NeoForge.EVENT_BUS.addListener(LegDamageWatch::onLeave);
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.server.ServerStoppingEvent event) -> {
            CombatGait.releaseAll(event.getServer(), null);
            MeshHit.setEnabled(false);
        });
        modBus.addListener((RegisterPayloadHandlersEvent event) -> {
            PayloadRegistrar registrar = event.registrar("1");
            registrar.playToClient(com.myhd2.hd2physicslab.net.AnimStatePayload.TYPE,
                    com.myhd2.hd2physicslab.net.AnimStatePayload.STREAM_CODEC,
                    (payload, context) -> context.enqueueWork(() -> {
                        if (FMLEnvironment.dist == Dist.CLIENT) {
                            com.myhd2.hd2physicslab.net.AnimStateClient.accept(payload);
                        }
                    }));
            registrar.playToServer(com.myhd2.hd2physicslab.net.RenderTimePayload.TYPE,
                    com.myhd2.hd2physicslab.net.RenderTimePayload.STREAM_CODEC,
                    (payload, context) -> context.enqueueWork(() -> {
                        if (context.player() instanceof net.minecraft.server.level.ServerPlayer sp) {
                            com.myhd2.hd2physicslab.RenderTimeServer.accept(sp, payload);
                        }
                    }));
            registrar.optional().playToClient(MeshClockPulse.TYPE, MeshClockPulse.CODEC,
                    (payload, context) -> context.enqueueWork(() -> {
                        if (FMLEnvironment.dist == Dist.CLIENT)
                            com.myhd2.hd2physicslab.net.OrdinaryRender.pulse(payload.tick());
                    }));
            registrar.optional().playToClient(OrdinaryShotPayload.Mode.TYPE, OrdinaryShotPayload.Mode.CODEC,
                    (payload, context) -> context.enqueueWork(() -> {
                        if (FMLEnvironment.dist == Dist.CLIENT)
                            com.myhd2.hd2physicslab.net.OrdinaryRender.configure(payload.enabled());
                    }));
            registrar.optional().playToServer(OrdinaryShotPayload.TYPE, OrdinaryShotPayload.CODEC,
                    (payload, context) -> context.enqueueWork(() -> {
                        if (context.player() instanceof net.minecraft.server.level.ServerPlayer player)
                            RenderTimeServer.acceptOrdinary(player, payload);
                    }));
        });
    }
}
