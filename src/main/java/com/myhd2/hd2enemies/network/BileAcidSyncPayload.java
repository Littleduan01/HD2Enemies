package com.myhd2.hd2enemies.network;

import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.combat.bile.BileSpitPhase;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

import java.util.function.Consumer;

/**
 * Authoritative server -> client synchronization of Bile Titan acid spit phases and
 * emitted ballistic acid packets so client rendering and server CCD damage share the exact
 * same stream trajectory and volume parameters.
 */
public record BileAcidSyncPayload(
        int entityId,
        byte phaseId,
        int phaseTick,
        int streamId,
        byte flags,
        double originX, double originY, double originZ,
        float velX, float velY, float velZ,
        float intensity,
        float radiusScale
) implements CustomPacketPayload {

    public static final byte FLAG_EMIT_STREAM = 1;
    public static final byte FLAG_EMIT_DRIP = 2;

    private static final Type<BileAcidSyncPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(HD2Enemies.MOD_ID, "bile_acid_sync"));

    static final StreamCodec<FriendlyByteBuf, BileAcidSyncPayload> CODEC = StreamCodec.of(
            (buf, p) -> {
                buf.writeVarInt(p.entityId);
                buf.writeByte(p.phaseId);
                buf.writeVarInt(p.phaseTick);
                buf.writeVarInt(p.streamId);
                buf.writeByte(p.flags);
                buf.writeDouble(p.originX);
                buf.writeDouble(p.originY);
                buf.writeDouble(p.originZ);
                buf.writeFloat(p.velX);
                buf.writeFloat(p.velY);
                buf.writeFloat(p.velZ);
                buf.writeFloat(p.intensity);
                buf.writeFloat(p.radiusScale);
            },
            buf -> new BileAcidSyncPayload(
                    buf.readVarInt(),
                    buf.readByte(),
                    buf.readVarInt(),
                    buf.readVarInt(),
                    buf.readByte(),
                    buf.readDouble(),
                    buf.readDouble(),
                    buf.readDouble(),
                    buf.readFloat(),
                    buf.readFloat(),
                    buf.readFloat(),
                    buf.readFloat(),
                    buf.readFloat()));

    public BileSpitPhase phase() {
        return BileSpitPhase.byId(phaseId);
    }

    public boolean emitStream() {
        return (flags & FLAG_EMIT_STREAM) != 0;
    }

    public boolean emitDrip() {
        return (flags & FLAG_EMIT_DRIP) != 0;
    }

    @Override
    public Type<BileAcidSyncPayload> type() {
        return TYPE;
    }

    private static volatile Consumer<BileAcidSyncPayload> clientHandler = ignored -> {};

    @EventBusSubscriber(modid = HD2Enemies.MOD_ID, value = Dist.CLIENT)
    public static final class ClientRegistration {
        @SubscribeEvent
        public static void onClientSetup(FMLClientSetupEvent event) {
            clientHandler = com.myhd2.hd2enemies.client.bile.BileAcidClientTracker::accept;
        }
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("1").playToClient(TYPE, CODEC, (payload, ctx) -> {
            if (!Double.isFinite(payload.originX) || !Double.isFinite(payload.originY)
                    || !Double.isFinite(payload.originZ) || !Float.isFinite(payload.velX)
                    || !Float.isFinite(payload.velY) || !Float.isFinite(payload.velZ)) {
                return;
            }
            ctx.enqueueWork(() -> clientHandler.accept(payload));
        });
    }
}
