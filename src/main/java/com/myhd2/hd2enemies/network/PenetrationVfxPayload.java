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
 * Versioned, bounded server -> client armor-penetration & hit impact visual event payload.
 *
 * <p>Distinguishes full overmatch penetration ({@code AP > AV}, 100%) from matched-armor partial
 * penetration ({@code AP == AV}, 65%), armored chitin punch-through ({@code AV >= 2}) from soft
 * flesh / weakpoint hits ({@code AV <= 1}), and armor-plate / limb shatter moments.
 * Broadcast up to 256 blocks (eliminating vanilla's 32-block particle cutoff).
 */
public record PenetrationVfxPayload(
        byte version,
        double hitX, double hitY, double hitZ,
        float inX, float inY, float inZ,
        float normX, float normY, float normZ,
        byte flags,
        byte caliberTier,
        byte armorLevel,
        int seed
) implements CustomPacketPayload {

    public static final byte VERSION = 1;
    /** AP > AV (100% full penetration; unset = AP == AV 65% matched-armor penetration). */
    public static final byte FLAG_FULL_PEN = 1;
    /** Target part has hard carapace armor (AV >= 2; unset = soft flesh / weakpoint AV <= 1). */
    public static final byte FLAG_ARMORED = 2;
    /** This very shot shattered the armor plate or severed the limb. */
    public static final byte FLAG_PART_BROKE = 4;
    /** This shot gibbed / ruptured the creature. */
    public static final byte FLAG_GIBBED = 8;

    private static final double MAX_BROADCAST_DIST_SQR = 256.0D * 256.0D;

    public static final Type<PenetrationVfxPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(HD2Enemies.MOD_ID, "penetration_vfx"));

    public static final StreamCodec<FriendlyByteBuf, PenetrationVfxPayload> CODEC = StreamCodec.of(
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
                buf.writeByte(p.flags);
                buf.writeByte(p.caliberTier);
                buf.writeByte(p.armorLevel);
                buf.writeInt(p.seed);
            },
            buf -> new PenetrationVfxPayload(
                    buf.readByte(),
                    buf.readDouble(), buf.readDouble(), buf.readDouble(),
                    buf.readFloat(), buf.readFloat(), buf.readFloat(),
                    buf.readFloat(), buf.readFloat(), buf.readFloat(),
                    buf.readByte(),
                    buf.readByte(),
                    buf.readByte(),
                    buf.readInt()));

    public boolean fullPen() {
        return (flags & FLAG_FULL_PEN) != 0;
    }

    public boolean armored() {
        return (flags & FLAG_ARMORED) != 0;
    }

    public boolean partBroke() {
        return (flags & FLAG_PART_BROKE) != 0;
    }

    public boolean gibbed() {
        return (flags & FLAG_GIBBED) != 0;
    }

    @Override
    public Type<PenetrationVfxPayload> type() {
        return TYPE;
    }

    private static volatile Consumer<PenetrationVfxPayload> clientHandler = ignored -> {};

    @EventBusSubscriber(modid = HD2Enemies.MOD_ID, value = Dist.CLIENT)
    public static final class ClientRegistration {
        @SubscribeEvent
        public static void onClientSetup(FMLClientSetupEvent event) {
            clientHandler = com.myhd2.hd2enemies.client.impact.PenetrationVfxClient::accept;
        }
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("hd2_penetration_vfx_1").optional().playToClient(TYPE, CODEC, (payload, ctx) -> {
            if (payload.version != VERSION) {
                return;
            }
            if (!Double.isFinite(payload.hitX) || !Double.isFinite(payload.hitY) || !Double.isFinite(payload.hitZ)
                    || !Float.isFinite(payload.inX) || !Float.isFinite(payload.inY) || !Float.isFinite(payload.inZ)
                    || !Float.isFinite(payload.normX) || !Float.isFinite(payload.normY) || !Float.isFinite(payload.normZ)) {
                return;
            }
            ctx.enqueueWork(() -> clientHandler.accept(payload));
        });
    }

    /**
     * Broadcasts the penetration impact visual event to all players within 256 blocks who support
     * the optional channel.
     *
     * @return true if at least one player received the custom payload
     */
    public static boolean sendNear(ServerLevel level, Vec3 hitPos, Vec3 inDir, Vec3 normal,
                                   boolean fullPen, boolean armored, boolean partBroke, boolean gibbed,
                                   int penetration, int armorLevel, int seed) {
        if (level == null || hitPos == null) {
            return false;
        }
        Vec3 inN = safeNorm(inDir, new Vec3(0.0D, -1.0D, 0.0D));
        Vec3 normN = safeNorm(normal, inN.scale(-1.0D));
        byte flags = 0;
        if (fullPen) flags |= FLAG_FULL_PEN;
        if (armored) flags |= FLAG_ARMORED;
        if (partBroke) flags |= FLAG_PART_BROKE;
        if (gibbed) flags |= FLAG_GIBBED;

        int tier = penetration >= 5 ? 2 : (penetration >= 3 ? 1 : 0);
        byte av = (byte) Math.clamp(armorLevel, 0, 10);

        var payload = new PenetrationVfxPayload(
                VERSION,
                hitPos.x, hitPos.y, hitPos.z,
                (float) inN.x, (float) inN.y, (float) inN.z,
                (float) normN.x, (float) normN.y, (float) normN.z,
                flags,
                (byte) tier,
                av,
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
                // Older or Bedrock client without optional channel falls back cleanly.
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
