package com.myhd2.hd2enemies.client.bile;

import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.combat.bile.BileAcidStream;
import com.myhd2.hd2enemies.combat.bile.BileSpitPhase;
import com.myhd2.hd2enemies.network.BileAcidSyncPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;

import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Client-side mirror of every active Bile Titan's {@link BileAcidStream}.
 *
 * <p>Uses the exact same ballistic physics and {@link ClipContext.Block#COLLIDER} block CCD as
 * the dedicated server, while anchoring the live rendered stream nozzle directly to the
 * {@code jaw_upper} GeoBone world transform captured each frame by {@code BileTitanRenderer}.
 *
 * <p>Stores only integer entity IDs and pure math objects — zero {@code Entity} or {@code Level}
 * strong references ().
 */
@EventBusSubscriber(modid = HD2Enemies.MOD_ID, value = Dist.CLIENT)
public final class BileAcidClientTracker {

    public static final class TrackedTitan {
        public final int entityId;
        public final BileAcidStream stream = new BileAcidStream();
        public BileSpitPhase phase = BileSpitPhase.NONE;
        public int phaseTick;
        public int activeStreamId = -1;
        public float mouthIntensity;
        public int idleTicks;

        /** Live jaw_upper oral cavity world position and forward vector updated by BileTitanRenderer. */
        public Vec3 liveMouthPos;
        public Vec3 liveMouthForward = new Vec3(0.0D, -0.25D, 1.0D);
        public long liveMouthNanos;
        /** Fallback mouth world position from the latest authoritative server packet. */
        public Vec3 serverMouthPos;

        TrackedTitan(int entityId) {
            this.entityId = entityId;
        }

        /** Most accurate current oral-cavity anchor (live jaw_upper GeoBone if fresh, else server mouth). */
        public Vec3 mouthAnchor() {
            if (liveMouthPos != null && (System.nanoTime() - liveMouthNanos) < 250_000_000L) {
                if (serverMouthPos == null || liveMouthPos.distanceToSqr(serverMouthPos) <= 6.25D) {
                    return liveMouthPos;
                }
            }
            return serverMouthPos;
        }
    }

    private static final int MAX_TRACKED_TITANS = 32;
    private static final Map<Integer, TrackedTitan> TRACKED = new HashMap<>();
    private static int trackedLevelHash = 0;

    private BileAcidClientTracker() {
    }

    public static Collection<TrackedTitan> active() {
        return TRACKED.values();
    }

    public static boolean isEmpty() {
        return TRACKED.isEmpty();
    }

    public static boolean isTracking(int entityId) {
        TrackedTitan t = TRACKED.get(entityId);
        return t != null && t.phase.hasMouthGlow();
    }

    /** Called per frame from {@code BileTitanRenderer} when {@code jaw_upper} renders. */
    public static void updateMouthBone(int entityId, Vec3 mouthWorld, Vec3 jawForwardWorld) {
        TrackedTitan t = TRACKED.get(entityId);
        if (t == null) {
            return;
        }
        t.liveMouthPos = mouthWorld;
        if (jawForwardWorld != null && jawForwardWorld.lengthSqr() > 1.0E-6D) {
            t.liveMouthForward = jawForwardWorld.normalize();
        }
        t.liveMouthNanos = System.nanoTime();
    }

    /** Receives authoritative server acid packet / phase update on the client main thread. */
    public static void accept(BileAcidSyncPayload payload) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }
        checkLevelChange(mc.level);

        TrackedTitan t = TRACKED.get(payload.entityId());
        if (t == null) {
            if (payload.phase() == BileSpitPhase.NONE && !payload.emitStream() && !payload.emitDrip()) {
                return;
            }
            if (TRACKED.size() >= MAX_TRACKED_TITANS) {
                return;
            }
            t = new TrackedTitan(payload.entityId());
            TRACKED.put(payload.entityId(), t);
        }

        t.phase = payload.phase();
        t.phaseTick = payload.phaseTick();
        t.mouthIntensity = payload.intensity();
        t.idleTicks = 0;

        Vec3 origin = new Vec3(payload.originX(), payload.originY(), payload.originZ());
        Vec3 vel = new Vec3(payload.velX(), payload.velY(), payload.velZ());
        if (payload.phase() != BileSpitPhase.NONE) {
            t.serverMouthPos = origin;
        }

        if (payload.emitStream()) {
            t.activeStreamId = payload.streamId();
            t.stream.emitStreamNode(payload.streamId(), origin, vel, payload.intensity(), payload.radiusScale());
        } else if (payload.emitDrip()) {
            Vec3 dripOrigin = t.mouthAnchor() != null ? t.mouthAnchor() : origin;
            t.stream.emitResidualDrip(dripOrigin, vel, payload.intensity());
        }
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) {
            clearAll();
            return;
        }
        checkLevelChange(level);
        if (TRACKED.isEmpty()) {
            return;
        }

        Entity clipContextEntity = mc.player;
        BileAcidStream.BlockClipper clipper = (from, to) -> {
            if (clipContextEntity == null) {
                return null;
            }
            BlockHitResult hit = level.clip(new ClipContext(
                    from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, clipContextEntity));
            if (hit.getType() != HitResult.Type.BLOCK) {
                return null;
            }
            return new BileAcidStream.ClipHit(
                    hit.getLocation(),
                    Vec3.atLowerCornerOf(hit.getDirection().getNormal()));
        };

        Iterator<Map.Entry<Integer, TrackedTitan>> it = TRACKED.entrySet().iterator();
        while (it.hasNext()) {
            TrackedTitan t = it.next().getValue();
            t.stream.stepTick(clipper);
            Entity entity = level.getEntity(t.entityId);
            if (entity == null || !entity.isAlive()) {
                t.phase = BileSpitPhase.NONE;
                t.mouthIntensity = 0.0F;
            }
            if (t.phase == BileSpitPhase.NONE && t.stream.isEmpty()) {
                t.idleTicks++;
                if (t.idleTicks > 10) {
                    it.remove();
                }
            } else {
                t.idleTicks = 0;
            }
        }
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        clearAll();
    }

    private static void checkLevelChange(ClientLevel level) {
        int hash = System.identityHashCode(level);
        if (hash != trackedLevelHash) {
            clearAll();
            trackedLevelHash = hash;
        }
    }

    private static void clearAll() {
        for (TrackedTitan t : TRACKED.values()) {
            t.stream.clear();
        }
        TRACKED.clear();
        trackedLevelHash = 0;
        BileAcidBloom.release();
    }
}
