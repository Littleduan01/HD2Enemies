package com.myhd2.hd2physicslab.net;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import java.util.ArrayList;
import java.util.List;
public record RenderTimePayload(long timestamp, double renderTime, List<TargetFrame> targets)
        implements CustomPacketPayload {
    public record TargetFrame(int entityId, float yaw, double renderTime, long brokenMask,
                              long animationStart, boolean poseSupported, M55PoseFrame statePose) {
        public TargetFrame(int entityId, float yaw, double renderTime, long brokenMask,
                           long animationStart, boolean poseSupported) {
            this(entityId, yaw, renderTime, brokenMask, animationStart, poseSupported, null);
        }
    }
    public static final ResourceLocation ID =
            ResourceLocation.fromNamespaceAndPath("hd2enemies", "render_time_v4");
    public static final CustomPacketPayload.Type<RenderTimePayload> TYPE =
            new CustomPacketPayload.Type<>(ID);
    public static final int MAX_TARGETS = 16;
    public static double atTick(long tick, float partial) {
        return tick + (double) partial;
    }
    public RenderTimePayload {
        if (targets.size() > MAX_TARGETS) {
            throw new IllegalArgumentException("target frame count out of range: " + targets.size());
        }
        targets = List.copyOf(targets);
    }
    public static final StreamCodec<FriendlyByteBuf, RenderTimePayload> STREAM_CODEC =
            StreamCodec.of(
                    (buffer, payload) -> {
                        buffer.writeLong(payload.timestamp());
                        buffer.writeDouble(payload.renderTime());
                        buffer.writeVarInt(payload.targets().size());
                        for (TargetFrame target : payload.targets()) {
                            buffer.writeVarInt(target.entityId());
                            buffer.writeFloat(target.yaw());
                            buffer.writeDouble(target.renderTime());
                            buffer.writeLong(target.brokenMask());
                            buffer.writeLong(target.animationStart());
                            buffer.writeBoolean(target.poseSupported());
                            writeStatePose(buffer, target.statePose());
                        }
                    },
                    buffer -> {
                        long timestamp = buffer.readLong();
                        double renderTime = buffer.readDouble();
                        int n = buffer.readVarInt();
                        if (n < 0 || n > MAX_TARGETS) {
                            throw new IllegalArgumentException("target frame count out of range: " + n);
                        }
                        List<TargetFrame> targets = new ArrayList<>(n);
                        for (int i = 0; i < n; i++) {
                            targets.add(new TargetFrame(buffer.readVarInt(), buffer.readFloat(),
                                    buffer.readDouble(), buffer.readLong(), buffer.readLong(), buffer.readBoolean(),
                                    readStatePose(buffer)));
                        }
                        return new RenderTimePayload(timestamp, renderTime, targets);
                    });
    private static void writeStatePose(FriendlyByteBuf buffer, M55PoseFrame pose) {
        buffer.writeBoolean(pose != null);
        if (pose != null) {
            buffer.writeByte(pose.kind().ordinal());
            buffer.writeUtf(pose.baseClip(), M55PoseFrame.MAX_CLIP_LENGTH);
            buffer.writeDouble(pose.basePhase());
            buffer.writeUtf(pose.actionClip(), M55PoseFrame.MAX_CLIP_LENGTH);
            buffer.writeDouble(pose.actionPhase());
            buffer.writeLong(pose.poseTick());
            buffer.writeBoolean(pose.pitchEnabled());
        }
    }
    private static M55PoseFrame readStatePose(FriendlyByteBuf buffer) {
        if (!buffer.readBoolean()) {
            return null;
        }
        int index = buffer.readUnsignedByte();
        M55PoseFrame.Kind[] kinds = M55PoseFrame.Kind.values();
        if (index >= kinds.length) {
            throw new IllegalArgumentException("state pose kind out of range: " + index);
        }
        return new M55PoseFrame(kinds[index], buffer.readUtf(M55PoseFrame.MAX_CLIP_LENGTH),
                buffer.readDouble(), buffer.readUtf(M55PoseFrame.MAX_CLIP_LENGTH),
                buffer.readDouble(), buffer.readLong(), buffer.readBoolean());
    }
    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
