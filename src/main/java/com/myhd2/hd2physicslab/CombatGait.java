package com.myhd2.hd2physicslab;

import com.myhd2.hd2enemies.data.TerminidDefinition;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.entity.terminid.BileTitanEntity;
import hd2lab.creature.SnapshotLegOrder;
import hd2lab.math.Vec3;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Integrated mainline gait runtime. No session owns entity position, target selection,
 * navigation, or an entity strong reference.
 * adds independently switchable A01 (walking blast impulse), A02 (AnchorRoot),
 * A03 (slope pitch), and A04 (opt-in snapshot parity telemetry).
 */
public final class CombatGait {
    private static final org.slf4j.Logger LOG = com.mojang.logging.LogUtils.getLogger();
    private static final int CAP = 32;
    private static final Map<UUID, Session> SESSIONS = new LinkedHashMap<>();
    private static boolean enabled;

    public static final boolean GAIT_IMPULSE = !Boolean.getBoolean("hd2enemies.disableGaitImpulse");
    public static final boolean GAIT_ANCHOR = !Boolean.getBoolean("hd2enemies.disableGaitAnchor");
    public static final boolean GAIT_PITCH = !Boolean.getBoolean("hd2enemies.disableGaitPitch");
    public static final boolean PARITY_LOG = Boolean.getBoolean("hd2enemies.combat.parity");

    private CombatGait() {}

    static final class Session {
        final ResourceKey<Level> dimension;
        final int actorId;
        final GaitWindow window = new GaitWindow();
        final CombatParity parity = PARITY_LOG ? new CombatParity() : null;
        String reason = "join";
        CombatStride stride;
        String state = "joining";
        String leg = "";
        long ticks, sent, transitions, moving, navigating, lastTick = -1, faults;
        double distance;
        Vec3 lastPosition;
        boolean bound, failed;
        CompoundTag lastPublishedPose;
        long lastPublishedTick = Long.MIN_VALUE;

        Session(BileTitanEntity actor) {
            dimension = actor.level().dimension();
            actorId = actor.getId();
        }

        void transition(String next, BileTitanEntity actor) {
            if (next.equals(state)) return;
            if (next.equals("down") || next.equals("lean") || next.equals("native") || next.equals("failed"))
                flush(actor);
            else if (next.equals("air")) stride.clearFeet();
            state = next;
            transitions++;
            if (transitions <= 12 || next.equals("down") || next.equals("limp")) {
                LOG.info("[combat-gait] id={} tick={} state={} cut={} mask={}",
                        actorId, actor.level().getGameTime(), state, leg, actor.visualMask());
            }
        }

        void flush(BileTitanEntity actor) {
            window.clear();
            if (stride != null) {
                stride.clearFeet();
                stride.clearImpulse();
            }
            if (parity != null) parity.clear();
            lastPublishedPose = null;
            lastPublishedTick = Long.MIN_VALUE;
            clearOwnPose(actor);
        }

        boolean walking() {
            return bound && !failed && ("stride".equals(state) || "limp".equals(state) || "warm".equals(state));
        }

        void update(BileTitanEntity actor) {
            long tick = actor.level().getGameTime();
            if (tick == lastTick) return;
            if (lastTick >= 0 && tick != lastTick + 1) flush(actor);
            lastTick = tick;
            ticks++;
            Vec3 pos = new Vec3(actor.getX(), actor.getY(), actor.getZ());
            if (lastPosition != null) {
                double dx = pos.distanceTo(lastPosition);
                if (dx > 1.0) {
                    stride.discontinuities++;
                    flush(actor);
                    MeshTargetHistory.forget(actor);
                }
                if (dx > 1e-5 && dx <= 1.0) {
                    distance += dx;
                    moving++;
                }
            }
            lastPosition = pos;
            if (!actor.getNavigation().isDone()) navigating++;
            String cut = lostLeg(actor);
            if (!leg.equals(cut)) {
                stride.clearFeet();
                if (actor.getEntityData().get(LabPose.POSE).getBoolean("visibilityOnly")) clearOwnPose(actor);
                TitanPoseHistory.forget(actor.getUUID());
                MeshTargetHistory.forget(actor);
                leg = cut;
            }
            if (Collapse.isCollapsed(actor.getUUID())) {
                reason = "collapse";
                transition("down", actor);
                return;
            }
            if (Impulse.active(actor.getUUID())) {
                reason = "impulse";
                transition("lean", actor);
                return;
            }
            var current = actor.getEntityData().get(LabPose.POSE);
            var clock = AnimClock.entry(actorId);
            boolean warming = clock == null && AnimClock.pendingTitanLoop(actorId);
            reason = !current.isEmpty() && !current.getBoolean("autoGait") && !current.getBoolean("visibilityOnly") ? "other_driver"
                    : actor.isSpittingBile() ? "spray" : actor.isStaggered() ? "stagger"
                    : actor.isNoAi() || actor.isNoGravity() || actor.isPassenger() || actor.isEmerging()
                            || actor.isSleeping() ? "actor_state"
                    : Math.abs(MeshHit.renderScaleOf(actor) - 1.0) > 1e-6 ? "scale"
                    : warming ? "warming" : clock == null ? "no_clock" : clock.forced() ? "forced"
                    : clock.action() != null ? clock.action().name()
                    : OrdinaryLoops.supports("bile_titan", clock.clip()) ? "ordinary" : "unsupported_clip";
            if (!reason.equals("warming") && !reason.equals("ordinary")) {
                transition("native", actor);
                return;
            }
            CompoundTag sample = null;
            if (actor.onGround()) {
                sample = stride.step(tick, pos, 180.0 - actor.yBodyRot, leg,
                        (x, z, y) -> support((ServerLevel) actor.level(), x, z, y), window.lift());
                if (sample == null) reason = "no_support";
                transition(sample == null ? "search" : warming ? "warm" : leg.isEmpty() ? "stride" : "limp", actor);
            } else {
                stride.airTicks++;
                reason = "air";
                transition("air", actor);
            }
            var drawn = window.push(tick, leg, sample, !warming);
            if (drawn == null) {
                lastPublishedPose = null;
                lastPublishedTick = Long.MIN_VALUE;
                clearOwnPose(actor);
                return;
            }
            // Skip redundant NBT dirty-syncs when a standing Titan's pose
            // has not changed since the last tick (keep a 20-tick keepalive sync).
            if (lastPublishedPose == null || tick - lastPublishedTick >= 20L
                    || !samePoseContent(lastPublishedPose, drawn)) {
                actor.getEntityData().set(LabPose.POSE, drawn);
                lastPublishedPose = drawn;
                lastPublishedTick = tick;
            }
            TitanPoseHistory.published(actor, drawn, TitanPoseHistory.Driver.GAIT);
            var landing = stride.takeLanding(drawn);
            if (landing != null && actor.onGround() && sample != null) {
                com.myhd2.hd2enemies.combat.TitanFootfall.play((ServerLevel) actor.level(),
                        world(landing.first()), world(landing.second()), false, actor.isSilent());
            }
            if (parity != null && sent % 20 == 0) {
                double err = parity.observe(NetworkChain.chain(), actorId, tick,
                        pos.x(), pos.y(), pos.z(), 180.0 - actor.yBodyRot, drawn);
                if (Double.isFinite(err) && sent % 200 == 0) {
                    LOG.info("[combat-parity] id={} tick={} alignedMax={} worst={} B/s={}",
                            actorId, tick,
                            String.format(Locale.ROOT, "%.4f", err),
                            String.format(Locale.ROOT, "%.4f", parity.worstError()),
                            String.format(Locale.ROOT, "%.1f", parity.bytesPerSecond()));
                }
            }
            sent++;
        }

        private static net.minecraft.world.phys.Vec3 world(Vec3 foot) {
            return foot == null ? null : new net.minecraft.world.phys.Vec3(foot.x(), foot.y(), foot.z());
        }

        String report() {
            String counters = stride == null ? "" : String.format(Locale.ROOT,
                    " steps=%d probes=%d misses=%d clamp=%d waits=%d air=%d reset=%d imp=%d dedup=%d pitch=%.2f",
                    stride.steps, stride.probes, stride.misses, stride.clamps,
                    stride.waits, stride.airTicks, stride.discontinuities,
                    stride.impulsesApplied, stride.impulsesDeduped, stride.currentPitchDeg());
            return String.format(Locale.ROOT,
                    "id=%d state=%s cut=%s ticks=%d sent=%d transitions=%d moving=%d distance=%.3f faults=%d%s",
                    actorId, state, leg.isEmpty() ? "-" : leg, ticks, sent, transitions, moving, distance, faults, counters);
        }
    }

    private static boolean samePoseContent(CompoundTag a, CompoundTag b) {
        if (a == b) return true;
        if (a == null || b == null || a.size() != b.size()) return false;
        for (String key : a.getAllKeys()) {
            if ("tick".equals(key)) continue;
            var ta = a.get(key);
            var tb = b.get(key);
            if (ta == null || tb == null || !ta.equals(tb)) return false;
        }
        return true;
    }

    // Per-tick direct-mapped column cache for full-footprint blocks (clears automatically on tick/dim change).
    private static final int SUPPORT_CACHE_SIZE = 64;
    private static final int SUPPORT_CACHE_MASK = SUPPORT_CACHE_SIZE - 1;
    private static long supportCacheTick = Long.MIN_VALUE;
    private static ResourceKey<Level> supportCacheDim;
    private static final int[] supportCacheX = new int[SUPPORT_CACHE_SIZE];
    private static final int[] supportCacheZ = new int[SUPPORT_CACHE_SIZE];
    private static final int[] supportCacheFloorY = new int[SUPPORT_CACHE_SIZE];
    private static final double[] supportCacheVal = new double[SUPPORT_CACHE_SIZE];
    private static final boolean[] supportCacheValid = new boolean[SUPPORT_CACHE_SIZE];

    // Expanded probe depth (-3.0..+1.5) to cleanly cover 9.46 deg slab slopes and stairs with 0 misses.
    public static double support(ServerLevel level, double x, double z, double y) {
        long now = level.getGameTime();
        ResourceKey<Level> dim = level.dimension();
        if (now != supportCacheTick || dim != supportCacheDim) {
            supportCacheTick = now;
            supportCacheDim = dim;
            java.util.Arrays.fill(supportCacheValid, false);
        }
        int bx = (int) Math.floor(x);
        int bz = (int) Math.floor(z);
        int fy = (int) Math.floor(y);
        int slot = ((bx * 31) ^ (bz * 17) ^ fy) & SUPPORT_CACHE_MASK;
        if (supportCacheValid[slot] && supportCacheX[slot] == bx
                && supportCacheZ[slot] == bz && supportCacheFloorY[slot] == fy) {
            double cached = supportCacheVal[slot];
            if (Double.isNaN(cached) || (cached <= y + 1.5 && cached >= y - 3.0)) {
                return cached;
            }
        }
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        cursor.set(bx, fy, bz);
        if (!level.hasChunkAt(cursor)) return Double.NaN;
        boolean cacheable = true;
        for (int h = (int) Math.floor(y + 1.5); h >= Math.floor(y - 3.0); h--) {
            cursor.setY(h);
            var block = level.getBlockState(cursor);
            if (block.isAir()) continue;
            var shape = block.getCollisionShape(level, cursor);
            if (shape.isEmpty()) continue;
            double height = Double.NEGATIVE_INFINITY;
            boolean fullFootprint = true;
            for (var box : shape.toAabbs()) {
                if (box.minX > 0.0 || box.maxX < 1.0 || box.minZ > 0.0 || box.maxZ < 1.0) {
                    fullFootprint = false;
                }
                if (x - bx >= box.minX && x - bx <= box.maxX
                        && z - bz >= box.minZ && z - bz <= box.maxZ) {
                    height = Math.max(height, h + box.maxY);
                }
            }
            if (!fullFootprint) cacheable = false;
            if (Double.isFinite(height)) {
                double result = height <= y + 1.5 && height >= y - 3.0 ? height : Double.NaN;
                if (cacheable) {
                    supportCacheX[slot] = bx;
                    supportCacheZ[slot] = bz;
                    supportCacheFloorY[slot] = fy;
                    supportCacheVal[slot] = result;
                    supportCacheValid[slot] = true;
                }
                return result;
            }
        }
        if (cacheable) {
            supportCacheX[slot] = bx;
            supportCacheZ[slot] = bz;
            supportCacheFloorY[slot] = fy;
            supportCacheVal[slot] = Double.NaN;
            supportCacheValid[slot] = true;
        }
        return Double.NaN;
    }

    public static boolean enabled() { return enabled; }
    static int sessionCount() { return SESSIONS.size(); }

    static void configure(boolean start) {
        enabled = start && NetworkChain.chain() != null;
        LOG.info("[combat-gait] autoTakeover={} cap={} impulse={} anchor={} pitch={} parity={}",
                enabled, CAP, GAIT_IMPULSE, GAIT_ANCHOR, GAIT_PITCH, PARITY_LOG);
    }

    static void join(EntityJoinLevelEvent event) {
        if (enabled && !event.isCanceled() && event.getEntity() instanceof BileTitanEntity actor
                && actor.level() instanceof ServerLevel) bind(actor);
    }

    private static boolean bind(BileTitanEntity actor) {
        var id = actor.getUUID();
        if (!NetworkPhysics.permits(actor) || !enabled || SESSIONS.size() >= CAP
                || SESSIONS.containsKey(id) || actor.isRemoved()) return false;
        SESSIONS.put(id, new Session(actor));
        return true;
    }

    private static boolean excluded(BileTitanEntity actor) {
        return actor.isRemoved() || !actor.isAlive() || actor.isDying() || actor.isInvulnerable();
    }

    public static boolean bound(TerminidEntity actor) {
        if (!enabled || actor.level().isClientSide() || !(actor instanceof BileTitanEntity titan)) return false;
        Session s = SESSIONS.get(actor.getUUID());
        return NetworkPhysics.permits(titan) && s != null && s.bound && !s.failed && s.actorId == actor.getId()
                && s.dimension.equals(actor.level().dimension()) && !excluded(titan);
    }

    /** A01: Route blast impulse into the active walking gait without flushing into lean or double-staggering. */
    public static boolean applyBlastImpulse(TerminidEntity actor, double dv, double worldDx, double worldDz,
                                            String sourceKey) {
        if (!GAIT_IMPULSE || !(actor instanceof BileTitanEntity titan) || !bound(actor)) return false;
        Session s = SESSIONS.get(actor.getUUID());
        if (s == null || s.stride == null || !s.walking()) return false;
        boolean accepted = s.stride.applyWalkingImpulse(worldDx, worldDz, dv, actor.level().getGameTime(), sourceKey);
        if (accepted) {
            LOG.info("[combat-gait] blast id={} tick={} dv={} offset={} pitch={} src={}",
                    s.actorId, actor.level().getGameTime(),
                    String.format(Locale.ROOT, "%.3f", dv),
                    String.format(Locale.ROOT, "%.3f", s.stride.currentImpulseOffset()),
                    String.format(Locale.ROOT, "%.2f", s.stride.currentPitchDeg()),
                    sourceKey);
        }
        return accepted;
    }

    /** Used by TerminidBlastStagger to avoid resetting deltaMovement / forcing native stagger on a walking Titan. */
    public static boolean suppressesBlastStagger(TerminidEntity actor) {
        if (!GAIT_IMPULSE || !(actor instanceof BileTitanEntity) || !bound(actor)) return false;
        Session s = SESSIONS.get(actor.getUUID());
        return s != null && s.walking() && !Collapse.isCollapsed(actor.getUUID());
    }

    private static String lostLeg(TerminidEntity actor) {
        String missing = "";
        for (String key : SnapshotLegOrder.BONE_KEYS) {
            if (actor.isPartBroken("leg_" + key + "_3_flesh")) {
                if (!missing.isEmpty()) return "";
                missing = key;
            }
        }
        return missing;
    }

    public static boolean firstLoss(TerminidEntity actor) {
        return bound(actor) && !lostLeg(actor).isEmpty();
    }

    static String cut(TerminidEntity actor) {
        return bound(actor) ? lostLeg(actor) : "";
    }

    static ExactMesh.Hit exposed(TerminidDefinition definition, long mask, ExactMesh.Hit hit) {
        if (hit == null || hit.part() == null || !hit.part().startsWith("leg_") || !hit.bone().endsWith("__gib")) return hit;
        var plate = definition.part(hit.part());
        if (plate == null || (mask & plate.bit()) == 0) return hit;
        var flesh = definition.part(plate.id() + "_flesh");
        String bone = hit.bone().substring(0, hit.bone().length() - 5);
        if (flesh == null || !plate.id().equals(flesh.armorPenaltyFrom()) || (mask & flesh.bit()) != 0
                || !plate.bones().contains(bone) || !flesh.bones().contains(bone)) return hit;
        return new ExactMesh.Hit(flesh.id(), hit.bone(), hit.t(), hit.x(), hit.y(), hit.z(), hit.graze());
    }

    private static void clearOwnPose(BileTitanEntity actor) {
        var pose = actor.getEntityData().get(LabPose.POSE);
        if (pose.getBoolean("autoGait") || pose.getBoolean("visibilityOnly")) {
            actor.getEntityData().set(LabPose.POSE, new CompoundTag());
            TitanPoseHistory.forget(actor.getUUID());
            MeshTargetHistory.forget(actor);
        }
    }

    static void release(Entity actor) {
        if (!(actor instanceof BileTitanEntity titan) || actor.level().isClientSide()) return;
        var s = SESSIONS.get(actor.getUUID());
        if (s == null || s.actorId != actor.getId() || !s.dimension.equals(actor.level().dimension())) return;
        SESSIONS.remove(actor.getUUID());
        s.flush(titan);
        LOG.info("[combat-gait] release {}", s.report());
    }

    static int releaseAll(MinecraftServer server, ResourceKey<Level> dimension) {
        int n = 0;
        for (var id : java.util.List.copyOf(SESSIONS.keySet())) {
            Session s = SESSIONS.get(id);
            if (dimension != null && !s.dimension.equals(dimension)) continue;
            ServerLevel level = server.getLevel(s.dimension);
            Entity actor = level == null ? null : level.getEntity(id);
            if (actor != null) release(actor);
            SESSIONS.remove(id);
            n++;
        }
        return n;
    }

    static void tick(MinecraftServer server) {
        if (!enabled || SESSIONS.isEmpty()) return;
        var it = SESSIONS.entrySet().iterator();
        while (it.hasNext()) {
            var pair = it.next();
            var s = pair.getValue();
            var level = server.getLevel(s.dimension);
            if (level == null || !(level.getEntity(pair.getKey()) instanceof BileTitanEntity titan)
                    || titan.getId() != s.actorId) {
                it.remove();
                continue;
            }
            if (excluded(titan) || (!s.bound && titan.isNoAi() && !titan.isEmerging()
                    && !Collapse.isCollapsed(titan.getUUID()))) {
                s.flush(titan);
                it.remove();
                continue;
            }
            if (!s.bound && titan.isEmerging()) continue;
            if (!titan.isAddedToLevel() || s.failed || !level.isPositionEntityTicking(titan.blockPosition())) continue;
            if (!s.bound) {
                s.stride = new CombatStride(NetworkChain.chain());
                s.bound = true;
            }
            try {
                s.update(titan);
                if (!s.leg.isEmpty() && titan.getEntityData().get(LabPose.POSE).isEmpty()) {
                    CompoundTag marker = new CompoundTag();
                    marker.putBoolean("visibilityOnly", true);
                    marker.putString("cut", s.leg);
                    titan.getEntityData().set(LabPose.POSE, marker);
                }
            } catch (RuntimeException problem) {
                s.faults++;
                s.failed = true;
                s.transition("failed", titan);
                LOG.error("[combat-gait] disabled session {}", pair.getKey(), problem);
            }
        }
    }
}
