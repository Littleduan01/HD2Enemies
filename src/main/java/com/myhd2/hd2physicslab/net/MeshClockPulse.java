package com.myhd2.hd2physicslab.net;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
public record MeshClockPulse(long tick) implements CustomPacketPayload {
    public static final Type<MeshClockPulse> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("hd2enemies", "mesh_clock_v1"));
    public static final StreamCodec<FriendlyByteBuf, MeshClockPulse> CODEC = StreamCodec.of(
            (buffer, pulse) -> buffer.writeVarLong(pulse.tick()),
            buffer -> new MeshClockPulse(buffer.readVarLong()));
    @Override public Type<MeshClockPulse> type() { return TYPE; }
}
