package com.myhd2.hd2enemies.network;

import com.myhd2.hd2enemies.HD2Enemies;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

import java.util.function.Consumer;

/**
 * Versioned, bounded server -> client ricochet visual event payload.
 * Carries server-clipped impact geometry so the client draws a high-speed GLSL tracer ribbon,
 * carapace graze flash, 3D ballistic sparks, and selective bloom with zero wallhack leakage
 * and no 32-block particle cutoff.
 */
public record RicochetVfxPayload(
        byte version,
        double hitX, double hitY, double hitZ,
        float inX, float inY, float inZ,
        float normX, float normY, float normZ,
        float bounceX, float bounceY, float bounceZ,
        double endX, double endY, double endZ,
        byte flags,
        byte caliberTier,
        int seed
) implements CustomPacketPayload {

    public static final byte VERSION = 1;
    public static final byte FLAG_BOUNCED = 1;
    public static final byte FLAG_HIT_END = 2;

    private static final double MAX_BROADCAST_DIST_SQR = 256.0D * 256.0D;

    public static final Type<RicochetVfxPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(HD2Enemies.MOD_ID, "ricochet_vfx"));

    public static final StreamCodec<FriendlyByteBuf, RicochetVfxPayload> CODEC = StreamCodec.of(
            (buf, p) -> {
                buf.writeByte(p.version);
                buf.writeDouble(p.hitX);
                buf.writeDouble(p.hitY);
                buf.writeDouble(p.hitZ);
                buf.writeFloat(p.inX);
                buf.writeFloat(p.inY);
                buf.writeFloat(p.inZ);
                buf.writeFloat(p.normX);
                buf.writeFloat(p.normY);
                buf.writeFloat(p.normZ);
                buf.writeFloat(p.bounceX);
                buf.writeFloat(p.bounceY);
                buf.writeFloat(p.bounceZ);
                buf.writeDouble(p.endX);
                buf.writeDouble(p.endY);
                buf.writeDouble(p.endZ);
                buf.writeByte(p.flags);
                buf.writeByte(p.caliberTier);
                buf.writeInt(p.seed);
            },
            buf -> new RicochetVfxPayload(
                    buf.readByte(),
                    buf.readDouble(), buf.readDouble(), buf.readDouble(),
                    buf.readFloat(), buf.readFloat(), buf.readFloat(),
                    buf.readFloat(), buf.readFloat(), buf.readFloat(),
                    buf.readFloat(), buf.readFloat(), buf.readFloat(),
                    buf.readDouble(), buf.readDouble(), buf.readDouble(),
                    buf.readByte(),
                    buf.readByte(),
                    buf.readInt()));

    public boolean bounced() {
        return (flags & FLAG_BOUNCED) != 0;
    }

    public boolean hitEnd() {
        return (flags & FLAG_HIT_END) != 0;
    }

    @Override
    public Type<RicochetVfxPayload> type() {
        return TYPE;
    }

    private static volatile Consumer<RicochetVfxPayload> clientHandler = ignored -> {};

    @EventBusSubscriber(modid = HD2Enemies.MOD_ID, value = Dist.CLIENT)
    public static final class ClientRegistration {
        @SubscribeEvent
        public static void onClientSetup(FMLClientSetupEvent event) {
            clientHandler = com.myhd2.hd2enemies.client.ricochet.RicochetVfxClient::accept;
        }
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("hd2_ricochet_vfx_1").optional().playToClient(TYPE, CODEC, (payload, ctx) -> {
            if (payload.version != VERSION) {
                return;
            }
            if (!Double.isFinite(payload.hitX) || !Double.isFinite(payload.hitY) || !Double.isFinite(payload.hitZ)
                    || !Double.isFinite(payload.endX) || !Double.isFinite(payload.endY) || !Double.isFinite(payload.endZ)
                    || !Float.isFinite(payload.normX) || !Float.isFinite(payload.normY) || !Float.isFinite(payload.normZ)
                    || !Float.isFinite(payload.bounceX) || !Float.isFinite(payload.bounceY) || !Float.isFinite(payload.bounceZ)) {
                return;
            }
            ctx.enqueueWork(() -> clientHandler.accept(payload));
        });
    }

    /**
     * Broadcasts the ricochet visual event to all players within 256 blocks who support the
     * optional channel (no 32-block particle limiter).
     *
     * @return true if at least one player received the custom payload
     */
    public static boolean sendNear(ServerLevel level, Vec3 hitPos, Vec3 inDir, Vec3 normal,
                                   Vec3 bounceDir, Vec3 endPos, boolean bounced, boolean hitEnd,
                                   int caliberTier, int seed) {
        if (level == null || hitPos == null) {
            return false;
        }
        Vec3 inN = safeNorm(inDir, new Vec3(0.0D, -1.0D, 0.0D));
        Vec3 normN = safeNorm(normal, new Vec3(0.0D, 1.0D, 0.0D));
        Vec3 bounceN = safeNorm(bounceDir, normN);
        Vec3 end = endPos != null ? endPos : hitPos;
        byte flags = 0;
        if (bounced) flags |= FLAG_BOUNCED;
        if (hitEnd) flags |= FLAG_HIT_END;
        byte tier = (byte) Math.clamp(caliberTier, 0, 2);

        var payload = new RicochetVfxPayload(
                VERSION,
                hitPos.x, hitPos.y, hitPos.z,
                (float) inN.x, (float) inN.y, (float) inN.z,
                (float) normN.x, (float) normN.y, (float) normN.z,
                (float) bounceN.x, (float) bounceN.y, (float) bounceN.z,
                end.x, end.y, end.z,
                flags,
                tier,
                seed
        );
        var packet = new ClientboundCustomPayloadPacket(payload);
        boolean delivered = false;
        for (ServerPlayer player : level.players()) {
            if (player.connection == null || !player.connection.isAcceptingMessages()) {
                continue;
            }
            if (player.distanceToSqr(hitPos.x, hitPos.y, hitPos.z) > MAX_BROADCAST_DIST_SQR) {
                continue;
            }
            try {
                if (player.connection.hasChannel(TYPE)) {
                    player.connection.send(packet);
                    delivered = true;
                }
            } catch (Throwable ignored) {
                // Legacy/Bedrock client without optional channel degrades safely.
            }
        }
        return delivered;
    }

    private static Vec3 safeNorm(Vec3 v, Vec3 fallback) {
        if (v == null || v.lengthSqr() < 1.0E-8D) {
            return fallback;
        }
        return v.normalize();
    }
}
