package com.myhd2.hd2physicslab.net;
import com.myhd2.hd2physicslab.NativeAction;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.HashMap;
import java.util.Map;
@OnlyIn(Dist.CLIENT)
public final class AnimStateClient {
    private static final Logger LOGGER = LoggerFactory.getLogger("hd2physicslab/animstate");
    private static final Map<Integer, AnimStatePayload> LATEST = new HashMap<>();
    private static final Map<Integer, AnimStatePayload> NATIVE_START = new HashMap<>();
    static long nativeStart(int id) {
        var state = NATIVE_START.get(id);
        return state == null ? -1L : state.startTick();
    }
    static NativeAction windup(int id) {
        var state = NATIVE_START.get(id);
        return state != null && NativeAction.SNAP.clip.equals(state.clip()) ? NativeAction.SNAP : NativeAction.WINDUP;
    }
    private AnimStateClient() {
    }
    public static void register() {
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.client.event.RenderFrameEvent.Pre event) ->
                OrdinaryRender.beginFrame());
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.level.LevelEvent.Unload event) -> {
            if (event.getLevel().isClientSide()) {
                NATIVE_START.clear();
                OrdinaryRender.clearClock();
            }
        });
        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post event) -> tick());
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent.LoggingOut event) -> {
            OrdinaryRender.configure(false);
            LATEST.clear();
            NATIVE_START.clear();
            FORCED_LOG.clear();
            ClientFrameCache.clear();
        });
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent event) -> {
            if (event.getLevel().isClientSide()) {
                int id = event.getEntity().getId();
                LATEST.remove(id);
                NATIVE_START.remove(id);
                FORCED_LOG.remove(id);
                ClientFrameCache.forget(id);
            }
        });
    }
    public static AnimStatePayload clockFor(int entityId) {
        return LATEST.get(entityId);
    }
    public static String clipFor(int entityId) {
        AnimStatePayload p = LATEST.get(entityId);
        return p == null ? null : p.clip();
    }
    private static final Map<Integer, String> FORCED_LOG = new HashMap<>();
    public static void noteForced(int entityId, String clip) {
        if (!clip.equals(FORCED_LOG.put(entityId, clip))) {
            LOGGER.info("[hd2animstate] force id={} clip={}", entityId, clip);
        }
    }
    public static void accept(AnimStatePayload payload) {
        GuardRender.clock(payload);
        boolean snap = !payload.forced() && NativeAction.SNAP.clip.equals(payload.clip());
        if (!payload.forced() && (payload.clip().isEmpty() || snap) && payload.startTick() >= 0) {
            NATIVE_START.put(payload.entityId(), payload);
        } else NATIVE_START.remove(payload.entityId());
        if (payload.clip().isEmpty() || snap) {
            LATEST.remove(payload.entityId());
            FORCED_LOG.remove(payload.entityId());
            return;
        }
        LATEST.put(payload.entityId(), payload);
    }
    private static void tick() {
        var level = Minecraft.getInstance().level;
        if (level == null || level.getGameTime() % 20 != 0 || LATEST.isEmpty()) {
            return;
        }
        long now = level.getGameTime();
        for (AnimStatePayload p : LATEST.values()) {
            if (level.getEntity(p.entityId()) == null) {
                continue;
            }
            LOGGER.info("[hd2animstate] tick id={} clip={} start={} clientTick={} clipAge={} sincePacketServerTick={}",
                    p.entityId(), p.clip(), p.startTick(), now, now - p.startTick(),
                    (now - p.startTick()) - (p.serverTick() - p.startTick()));
        }
    }
}
