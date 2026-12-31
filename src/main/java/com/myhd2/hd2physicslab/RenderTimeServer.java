package com.myhd2.hd2physicslab;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2physicslab.net.OrdinaryShotPayload;
import com.myhd2.hd2physicslab.net.RenderTimePayload;
import com.myhd2.hd2physicslab.net.RenderTimePayload.TargetFrame;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
public final class RenderTimeServer {
    public static final double YAW_WINDOW_DEGREES = 35.0;
    private record ObservedTarget(UUID uuid, TargetFrame frame, OrdinaryShotPayload.Root root) {
    }
    public record Entry(long timestamp, double renderTime, long recvTick, ResourceKey<Level> dimension,
                        Map<Integer, ObservedTarget> targets) {
        Set<Integer> targetIds() {
            return targets.keySet();
        }
        OrdinaryShotPayload.Root root(TerminidEntity entity) {
            ObservedTarget observed = targets.get(entity.getId());
            return observed != null && observed.uuid().equals(entity.getUUID()) ? observed.root() : null;
        }
        TargetFrame target(TerminidEntity entity) {
            ObservedTarget observed = targets.get(entity.getId());
            return observed != null && observed.uuid().equals(entity.getUUID()) ? observed.frame() : null;
        }
    }
    private static final Map<UUID, Entry> LAST = new HashMap<>();
    private static int accepted;
    private static int rejected;
    private RenderTimeServer() {
    }
    public static void accept(ServerPlayer player, RenderTimePayload payload) {
        accept(player, payload, Map.of());
    }
    public static void acceptOrdinary(ServerPlayer player, OrdinaryShotPayload payload) {
        if (!OrdinaryMesh.enabled() || !OrdinaryMesh.compatible(player)) {
            accept(player, payload.shot());
            return;
        }
        Map<Integer, OrdinaryShotPayload.Root> roots = new HashMap<>();
        for (var root : payload.roots()) roots.put(root.id(), root);
        accept(player, payload.shot(), roots);
    }
    private static void accept(ServerPlayer player, RenderTimePayload payload,
                               Map<Integer, OrdinaryShotPayload.Root> roots) {
        Map<Integer, ObservedTarget> targets = new HashMap<>();
        for (TargetFrame frame : payload.targets()) {
            int id = frame.entityId();
            if (player.serverLevel().getEntity(id) instanceof TerminidEntity entity
                    && Double.isFinite(frame.renderTime()) && Float.isFinite(frame.yaw())
                    && wrapDelta(frame.yaw(), 180.0 - entity.yBodyRot) <= YAW_WINDOW_DEGREES) {
                var root = roots.get(id);
                if (root != null && MeshTimings.recording()) {
                    org.slf4j.LoggerFactory.getLogger("hd2physicslab/ordinary").info(
                            "[hd2sync] server timestamp={} id={} visual={} recvTick={}",
                            payload.timestamp(), id, frame.renderTime(), player.serverLevel().getGameTime());
                }
                if (root != null && (!root.uuid().equals(entity.getUUID())
                        || entity.distanceToSqr(player) > 64.0 * 64.0
                        || Math.abs(frame.renderTime() - player.serverLevel().getGameTime()) > 1.0)) {
                    if (MeshTimings.recording()) {
                        org.slf4j.LoggerFactory.getLogger("hd2physicslab/ordinary").info(
                                "[hd2ordinary] rejected root timestamp={} id={} delta={} reason={}",
                                payload.timestamp(), id, frame.renderTime() - player.serverLevel().getGameTime(),
                                !root.uuid().equals(entity.getUUID()) ? "uuid"
                                        : entity.distanceToSqr(player) > 64.0 * 64.0 ? "range" : "time");
                    }
                    if (frame.statePose() != null && frame.statePose().kind()
                            == com.myhd2.hd2physicslab.net.M55PoseFrame.Kind.COLLAPSE) {
                        rejected++;
                        continue;
                    }
                    root = null;
                }
                targets.put(id, new ObservedTarget(entity.getUUID(), frame, root));
                accepted++;
            } else {
                if (MeshTimings.recording() && roots.containsKey(id)) {
                    var target = player.serverLevel().getEntity(id);
                    org.slf4j.LoggerFactory.getLogger("hd2physicslab/ordinary").info(
                            "[hd2ordinary] rejected frame timestamp={} id={} reason={}", payload.timestamp(), id,
                            !(target instanceof TerminidEntity) ? "missing-entity"
                                    : !Double.isFinite(frame.renderTime()) ? "time" : "yaw");
                }
                rejected++;
            }
        }
        LAST.put(player.getUUID(), new Entry(payload.timestamp(), payload.renderTime(),
                player.serverLevel().getGameTime(), player.serverLevel().dimension(), Map.copyOf(targets)));
    }
    public static double clamped(UUID player, double serverTick) {
        Entry entry = LAST.get(player);
        if (entry == null) {
            return serverTick;
        }
        return clampTime(entry.renderTime(), serverTick);
    }
    static double clampTime(double renderTime, double serverTick) {
        return Math.max(serverTick - 1.0, Math.min(serverTick + 1.0, renderTime));
    }
    public static double wrapDelta(double a, double b) {
        return Math.abs(((a - b) % 360.0 + 540.0) % 360.0 - 180.0);
    }
    public static double clientYaw(UUID player, int entityId) {
        Entry entry = LAST.get(player);
        if (entry == null) {
            return Double.NaN;
        }
        ObservedTarget observed = entry.targets().get(entityId);
        return observed == null ? Double.NaN : observed.frame().yaw();
    }
    static Entry matchShot(ServerPlayer player, long timestamp) {
        Entry entry = LAST.get(player.getUUID());
        long now = player.serverLevel().getGameTime();
        return entry != null && !entry.targets().isEmpty() && entry.timestamp() == timestamp
                && entry.dimension().equals(player.serverLevel().dimension())
                && entry.recvTick() <= now && now - entry.recvTick() <= 1L ? entry : null;
    }
    static void forget(UUID player) {
        LAST.remove(player);
    }
    static void clear() {
        LAST.clear();
    }
    public static long receivedTick(UUID player) {
        Entry entry = LAST.get(player);
        return entry == null ? Long.MIN_VALUE : entry.recvTick();
    }
    public static int accepted() {
        return accepted;
    }
    public static int rejected() {
        return rejected;
    }
    public static int print(CommandSourceStack source) {
        try {
            StringBuilder sb = new StringBuilder("[NetworkPhysics] rendertime");
            int n = 0;
            double now = source.getServer().overworld() == null
                    ? 0.0 : source.getServer().overworld().getGameTime();
            for (ServerPlayer p : source.getServer().getPlayerList().getPlayers()) {
                Entry entry = LAST.get(p.getUUID());
                if (entry == null) {
                    continue;
                }
                double deltaAtRecv = entry.renderTime() - entry.recvTick();
                sb.append(String.format(Locale.ROOT,
                        "%n  %s raw=%.3f recvTick=%d deltaAtRecv=%+.3f now=%.0f clampedAtRecv=%.3f"
                                + " targets=%d",
                        p.getGameProfile().getName(), entry.renderTime(), entry.recvTick(),
                        deltaAtRecv, now, clamped(p.getUUID(), entry.recvTick()),
                        entry.targets().size()));
                n++;
            }
            sb.append(String.format(Locale.ROOT, "%n  yaw accepted=%d rejected=%d window=%.0f deg",
                    accepted, rejected, YAW_WINDOW_DEGREES));
            if (n == 0) {
                source.sendFailure(Component.literal(
                        "[NetworkPhysics] rendertime: no shot render time recorded yet"));
                return 0;
            }
            String msg = sb.toString();
            source.sendSuccess(() -> Component.literal(msg), false);
            return 1;
        } catch (Throwable t) {
            source.sendFailure(Component.literal("[NetworkPhysics] rendertime failed: " + t));
            return 0;
        }
    }
}
