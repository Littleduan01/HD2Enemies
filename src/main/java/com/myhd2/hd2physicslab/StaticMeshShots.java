package com.myhd2.hd2physicslab;
import com.myhd2.hd2physicslab.net.StaticMeshShotPayload;
import com.myhd2.hd2physicslab.net.StaticMeshShotPayload.Frame;
import com.tacz.guns.api.entity.IGunOperator;
import com.tacz.guns.api.entity.ShootResult;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
public final class StaticMeshShots {
    private static final Logger LOGGER = LoggerFactory.getLogger("hd2physicslab/staticshot");
    private static final long MAX_PENDING_TICKS = 2;
    private static final long MAX_PROJECTILE_TICKS = 2;
    private static final int MAX_PENDING_SHOTS = 8;
    private record Pending(Frame frame, long receivedTick, ResourceKey<Level> dimension) {}
    private record Active(UUID shooter, long timestamp, ResourceKey<Level> dimension,
                          Pending pending, RenderTimeServer.Entry renderFrame) {}
    public record BoundFrame(Frame frame, long timestamp, long spawnTick, ResourceKey<Level> dimension) {}
    public interface ProjectileFrame {
        boolean hd2lab$contacted(UUID parent);
        void hd2lab$clearContacts();
        void hd2lab$ordinarySweep(Vec3 start, Vec3 end, java.util.Map<UUID, Vec3> hits);
        Vec3 hd2lab$takeOrdinaryPoint(UUID id, Vec3 start, Vec3 end);
        void hd2lab$bindStaticFrame(BoundFrame frame);
        BoundFrame hd2lab$staticFrame();
        void hd2lab$bindRenderFrame(RenderTimeServer.Entry frame);
        RenderTimeServer.Entry hd2lab$renderFrame();
        void hd2lab$recordMeshImpact(MovingMeshImpact impact);
        MovingMeshImpact hd2lab$takeMeshImpact(UUID target, long tick, Vec3 point);
    }
    private static final class PlayerShots {
        private final long baseTimestamp;
        private final Map<Long, Pending> pending = new LinkedHashMap<>();
        private long lastShot = Long.MIN_VALUE;
        private PlayerShots(long baseTimestamp) {
            this.baseTimestamp = baseTimestamp;
        }
    }
    private static final Map<UUID, PlayerShots> PLAYERS = new HashMap<>();
    private static final ThreadLocal<Active> ACTIVE = new ThreadLocal<>();
    private StaticMeshShots() {}
    public static void register() {
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent event) -> {
            if (event.getEntity() instanceof ProjectileFrame frame) frame.hd2lab$clearContacts();
        });
        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedOutEvent event) ->
                PLAYERS.remove(event.getEntity().getUUID()));
        NeoForge.EVENT_BUS.addListener((ServerStoppedEvent event) -> PLAYERS.clear());
    }
    public static void accept(ServerPlayer player, StaticMeshShotPayload payload) {
        Frame frame = payload.frame();
        long timestamp = payload.timestamp();
        long now = player.serverLevel().getGameTime();
        if (frame == null || frame.targetId() <= 0 || frame.startTick() < 0
                || frame.tick() < frame.startTick() || !Float.isFinite(frame.partial())
                || frame.partial() < 0.0F || frame.partial() > 1.0F
                || !Float.isFinite(frame.yaw())
                || !Double.isFinite(frame.x()) || !Double.isFinite(frame.y()) || !Double.isFinite(frame.z())
                || !Double.isFinite(frame.scale()) || frame.scale() <= 0.0) {
            LOGGER.info("[hd2staticshot] server invalid-frame timestamp={} receiveTick={}", timestamp, now);
            return;
        }
        double delta = (frame.tick() - (double) now) + frame.partial();
        if (Math.abs(delta) > 1.0) {
            LOGGER.info("[hd2staticshot] server clock-window timestamp={} target={} frameTick={} partial={} receiveTick={} delta={}",
                    timestamp, frame.targetId(), frame.tick(), frame.partial(), now, delta);
            return;
        }
        ResourceKey<Level> dimension = player.serverLevel().dimension();
        PlayerShots shots = state(player, IGunOperator.fromLivingEntity(player).getDataHolder().baseTimestamp);
        discardExpired(shots, now, dimension);
        if (timestamp <= shots.lastShot || shots.pending.containsKey(timestamp)) {
            LOGGER.info("[hd2staticshot] server duplicate-or-late timestamp={} target={} receiveTick={}",
                    timestamp, frame.targetId(), now);
            return;
        }
        if (shots.pending.size() == MAX_PENDING_SHOTS) {
            shots.pending.remove(shots.pending.keySet().iterator().next());
        }
        shots.pending.put(timestamp, new Pending(frame, now, dimension));
        LOGGER.info("[hd2staticshot] server accepted timestamp={} target={} receiveTick={} delta={}",
                timestamp, frame.targetId(), now, delta);
    }
    public static ShootResult shoot(ServerPlayer player, IGunOperator operator, long timestamp,
                                    Supplier<ShootResult> fire) {
        PlayerShots shots = state(player, operator.getDataHolder().baseTimestamp);
        discardExpired(shots, player.serverLevel().getGameTime(), player.serverLevel().dimension());
        boolean newShot = timestamp > shots.lastShot;
        Pending pending = newShot ? shots.pending.remove(timestamp) : null;
        RenderTimeServer.Entry renderFrame = newShot ? RenderTimeServer.matchShot(player, timestamp) : null;
        if (newShot) {
            shots.lastShot = timestamp;
            shots.pending.keySet().removeIf(older -> older <= timestamp);
        }
        Active previous = ACTIVE.get();
        if (pending == null && renderFrame == null && !(newShot && MeshTimings.recording())) {
            ACTIVE.remove();
        } else {
            ACTIVE.set(new Active(player.getUUID(), timestamp, player.serverLevel().dimension(), pending, renderFrame));
            if (pending != null) {
                LOGGER.info("[hd2staticshot] server paired timestamp={} target={} shotTick={}",
                        timestamp, pending.frame().targetId(), player.serverLevel().getGameTime());
            }
        }
        try {
            return fire.get();
        } finally {
            if (previous == null) {
                ACTIVE.remove();
            } else {
                ACTIVE.set(previous);
            }
        }
    }
    public static Entity bind(Entity entity) {
        Active active = ACTIVE.get();
        if (active != null && entity instanceof Projectile projectile
                && projectile instanceof ProjectileFrame carrier
                && projectile.getOwner() instanceof ServerPlayer owner
                && active.shooter().equals(owner.getUUID())
                && active.dimension().equals(projectile.level().dimension())
                && IGunOperator.fromLivingEntity(owner).getDataHolder().shootTimestamp == active.timestamp()) {
            if (active.pending() == null && MeshTimings.recording()) {
                LOGGER.info("[hd2staticshot] server unframed timestamp={} bullet={} spawnTick={} hasRender={}",
                        active.timestamp(), projectile.getId(), projectile.level().getGameTime(),
                        active.renderFrame() != null);
            }
            if (active.pending() == null && active.renderFrame() == null) return entity;
            carrier.hd2lab$bindRenderFrame(active.renderFrame());
            if (active.pending() != null) {
                long spawnTick = projectile.level().getGameTime();
                carrier.hd2lab$bindStaticFrame(new BoundFrame(active.pending().frame(), active.timestamp(),
                        spawnTick, projectile.level().dimension()));
                LOGGER.info("[hd2staticshot] server bound timestamp={} target={} bullet={} spawnTick={}",
                        active.timestamp(), active.pending().frame().targetId(), projectile.getId(), spawnTick);
            }
        }
        return entity;
    }
    static RenderTimeServer.Entry renderFrame(Projectile projectile) {
        if (!(projectile instanceof ProjectileFrame carrier)) {
            return null;
        }
        var frame = carrier.hd2lab$renderFrame();
        if (frame != null) {
            long now = projectile.level().getGameTime();
            if (frame.dimension().equals(projectile.level().dimension())
                    && frame.recvTick() <= now && now - frame.recvTick() <= 1L) {
                return frame;
            }
            carrier.hd2lab$bindRenderFrame(null);
        }
        return null;
    }
    public static Frame frame(Projectile projectile) {
        BoundFrame bound = boundFrame(projectile);
        return bound == null ? null : bound.frame();
    }
    static BoundFrame boundFrame(Projectile projectile) {
        if (!(projectile instanceof ProjectileFrame carrier)) {
            return null;
        }
        BoundFrame bound = carrier.hd2lab$staticFrame();
        if (bound == null) {
            return null;
        }
        long age = projectile.level().getGameTime() - bound.spawnTick();
        if (age >= 0 && age <= MAX_PROJECTILE_TICKS && bound.dimension().equals(projectile.level().dimension())) {
            return bound;
        }
        carrier.hd2lab$bindStaticFrame(null);
        LOGGER.info("[hd2staticshot] server expired timestamp={} target={} bullet={} age={}",
                bound.timestamp(), bound.frame().targetId(), projectile.getId(), age);
        return null;
    }
    private static PlayerShots state(ServerPlayer player, long baseTimestamp) {
        return PLAYERS.compute(player.getUUID(), (id, previous) ->
                previous == null || previous.baseTimestamp != baseTimestamp
                        ? new PlayerShots(baseTimestamp) : previous);
    }
    private static void discardExpired(PlayerShots shots, long now, ResourceKey<Level> dimension) {
        shots.pending.values().removeIf(pending -> !pending.dimension().equals(dimension)
                || pending.receivedTick() > now || now - pending.receivedTick() > MAX_PENDING_TICKS);
    }
}
