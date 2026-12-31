package com.myhd2.hd2physicslab.net;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
public record AnimStatePayload(int entityId, String clip, long startTick, long serverTick, boolean forced)
        implements CustomPacketPayload {
    public static final ResourceLocation ID =
            ResourceLocation.fromNamespaceAndPath("hd2enemies", "anim_state_v2");
    public static final CustomPacketPayload.Type<AnimStatePayload> TYPE =
            new CustomPacketPayload.Type<>(ID);
    public static final StreamCodec<FriendlyByteBuf, AnimStatePayload> STREAM_CODEC =
            StreamCodec.of(
                    (buffer, payload) -> {
                        buffer.writeVarInt(payload.entityId());
                        buffer.writeUtf(payload.clip(), 256);
                        buffer.writeVarLong(payload.startTick());
                        buffer.writeVarLong(payload.serverTick());
                        buffer.writeBoolean(payload.forced());
                    },
                    buffer -> new AnimStatePayload(
                            buffer.readVarInt(), buffer.readUtf(256),
                            buffer.readVarLong(), buffer.readVarLong(), buffer.readBoolean()));
    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
