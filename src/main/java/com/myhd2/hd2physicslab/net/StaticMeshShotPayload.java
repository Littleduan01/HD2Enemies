package com.myhd2.hd2physicslab.net;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
public record StaticMeshShotPayload(long timestamp, Frame frame) implements CustomPacketPayload {
    public record Frame(int targetId, long tick, float partial, long startTick, float yaw,
                        double x, double y, double z, double scale) {
    }
    public static final ResourceLocation ID =
            ResourceLocation.fromNamespaceAndPath("hd2enemies", "static_mesh_shot");
    public static final CustomPacketPayload.Type<StaticMeshShotPayload> TYPE =
            new CustomPacketPayload.Type<>(ID);
    public static final StreamCodec<FriendlyByteBuf, StaticMeshShotPayload> STREAM_CODEC =
            StreamCodec.of((buffer, payload) -> {
                Frame frame = payload.frame();
                buffer.writeLong(payload.timestamp());
                buffer.writeVarInt(frame.targetId());
                buffer.writeVarLong(frame.tick());
                buffer.writeFloat(frame.partial());
                buffer.writeVarLong(frame.startTick());
                buffer.writeFloat(frame.yaw());
                buffer.writeDouble(frame.x());
                buffer.writeDouble(frame.y());
                buffer.writeDouble(frame.z());
                buffer.writeDouble(frame.scale());
            }, buffer -> new StaticMeshShotPayload(buffer.readLong(), new Frame(
                    buffer.readVarInt(), buffer.readVarLong(), buffer.readFloat(), buffer.readVarLong(),
                    buffer.readFloat(), buffer.readDouble(), buffer.readDouble(), buffer.readDouble(),
                    buffer.readDouble())));
    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
