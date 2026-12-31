package com.myhd2.hd2physicslab.net;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
public record OrdinaryShotPayload(RenderTimePayload shot, List<Root> roots) implements CustomPacketPayload {
    public record Root(int id, UUID uuid, double x, double y, double z, double scale) {
        public Root {
            if (id < 0 || uuid == null || !(Math.abs(x) <= 3.1e7 && Math.abs(y) <= 3.1e7
                    && Math.abs(z) <= 3.1e7 && scale > 0 && scale <= 256.0)) {
                throw new IllegalArgumentException("Invalid mesh root");
            }
        }
    }
    public OrdinaryShotPayload {
        if (shot == null || !Double.isFinite(shot.renderTime()) || roots.isEmpty()
                || roots.size() > shot.targets().size()) throw new IllegalArgumentException("Invalid mesh frame count");
        var ids = new HashSet<Integer>();
        for (var target : shot.targets()) {
            if (!ids.add(target.entityId()) || !Float.isFinite(target.yaw()) || !Double.isFinite(target.renderTime()))
                throw new IllegalArgumentException("Invalid mesh target");
        }
        roots = List.copyOf(roots);
        for (Root root : roots) {
            if (!ids.remove(root.id())) throw new IllegalArgumentException("Unmatched mesh root");
        }
    }
    public static final Type<OrdinaryShotPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("hd2enemies", "ordinary_shot_v1"));
    public static final StreamCodec<FriendlyByteBuf, OrdinaryShotPayload> CODEC = StreamCodec.of(
            (buf, value) -> {
                RenderTimePayload.STREAM_CODEC.encode(buf, value.shot());
                buf.writeVarInt(value.roots().size());
                for (Root r : value.roots()) {
                    buf.writeVarInt(r.id());
                    buf.writeUUID(r.uuid());
                    buf.writeDouble(r.x());
                    buf.writeDouble(r.y());
                    buf.writeDouble(r.z());
                    buf.writeDouble(r.scale());
                }
            }, buf -> {
                var shot = RenderTimePayload.STREAM_CODEC.decode(buf);
                int n = buf.readVarInt();
                if (n < 1 || n > shot.targets().size()) throw new IllegalArgumentException("Invalid root count");
                var roots = new ArrayList<Root>(n);
                for (int i = 0; i < n; i++) {
                    roots.add(new Root(buf.readVarInt(), buf.readUUID(), buf.readDouble(), buf.readDouble(),
                            buf.readDouble(), buf.readDouble()));
                }
                return new OrdinaryShotPayload(shot, roots);
            });
    @Override public Type<OrdinaryShotPayload> type() { return TYPE; }
    public record Mode(boolean enabled) implements CustomPacketPayload {
        public static final Type<Mode> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath("hd2enemies", "ordinary_mode_v1"));
        public static final StreamCodec<FriendlyByteBuf, Mode> CODEC = StreamCodec.of(
                (b, value) -> b.writeBoolean(value.enabled()), b -> new Mode(b.readBoolean()));
        @Override public Type<Mode> type() { return TYPE; }
    }
}
