package com.myhd2.hd2physicslab;

import com.myhd2.hd2enemies.combat.TerminidDamageContext;
import com.myhd2.hd2enemies.combat.director.SpawnSource;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2physicslab.net.M55PoseFrame;
import com.myhd2.hd2physicslab.net.OrdinaryShotPayload;
import com.myhd2.hd2physicslab.net.RenderTimePayload;
import hd2lab.creature.SnapshotLegOrder;
import hd2lab.gait.LegChain;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * B03: Animation only. Damage, push, protection and the native AI holds remain with their owners.
 * Integrated mainline version: uses visualMask() for SwarmVisuals consistency, cleans up per
 * dimension on LevelEvent.Unload, and respects -Dhd2enemies.disableReactions=true.
 */
public final class LabReactions {
    private static final org.slf4j.Logger LOG = com.mojang.logging.LogUtils.getLogger();
    private static final String EMERGE = "breach_emerge";
    public static boolean enabled = !Boolean.getBoolean("hd2enemies.disableReactions");
    private record Track(ResourceKey<Level> dimension, int id, long start, ArrayDeque<TitanPoseHistory.Frame> frames) {}
    private static final Map<UUID, Track> TRACKS = new HashMap<>();

    private LabReactions() {}

    static void init() { ReactionClips.load(); }
    static void forget(UUID id) { TRACKS.remove(id); }
    static void clear() { TRACKS.clear(); }
    static int size() { return TRACKS.size(); }

    static void releaseDimension(ResourceKey<Level> dim) {
        TRACKS.values().removeIf(t -> t.dimension().equals(dim));
    }

    static void finishTick(MinecraftServer server) {
        var it = TRACKS.entrySet().iterator();
        while (it.hasNext()) {
            var item = it.next();
            var t = item.getValue();
            var level = server.getLevel(t.dimension());
            if (level == null || !(level.getEntity(item.getKey()) instanceof TerminidEntity e)
                    || e.getId() != t.id() || e.isRemoved() || clip(e).isEmpty()
                    || level.getGameTime() - t.start() > 40) {
                it.remove();
                continue;
            }
            var pose = e.getEntityData().get(LabPose.POSE);
            long tick = pose.contains("tick") ? pose.getLong("tick") : t.start();
            var prev = t.frames().peekLast();
            long mask = e.visualMask();
            if (prev != null && prev.tick() == tick && pose.equals(prev.tag()) && prev.mask() == mask) continue;
            TitanPoseHistory.push(t.frames(), new TitanPoseHistory.Frame(tick, TitanPoseHistory.Driver.LEAN,
                    mask, pose.copy()));
        }
    }

    public static void hit(TerminidEntity e, TerminidDamageContext context) {
        if (context.kind() == TerminidDamageContext.Kind.EXPLOSION) return;
        Vec3 from = context.attacker() != null ? context.attacker().position() : context.worldHit();
        if (from != null) directional(e, "stagger_", e.getX() - from.x, e.getZ() - from.z);
    }

    public static void emerge(TerminidEntity e) {
        if (e.spawnSource() == SpawnSource.REINFORCEMENT) start(e, EMERGE);
    }

    static void blast(TerminidEntity e, double x, double z) { directional(e, "blast_", x, z); }

    public static String direction(float yaw, double dx, double dz) {
        if (!Float.isFinite(yaw) || !Double.isFinite(dx) || !Double.isFinite(dz)
                || dx * dx + dz * dz < 1e-12) return "";
        double a = Math.toRadians(yaw), c = Math.cos(a), s = Math.sin(a);
        double forward = -s * dx + c * dz, left = c * dx + s * dz;
        return Math.abs(forward) >= Math.abs(left) ? (forward >= 0 ? "forward" : "backward")
                : (left >= 0 ? "left" : "right");
    }

    static void directional(TerminidEntity e, String type, double x, double z) {
        String d = direction(e.yBodyRot, x, z);
        if (!d.isEmpty()) start(e, type + d);
    }

    private static void start(TerminidEntity e, String action) {
        if (!enabled || e.level().isClientSide() || e.isRemoved() || e.isDying() || !e.isAlive()
                || Collapse.isCollapsed(e.getUUID()) || !e.debugClip().isEmpty()) return;
        String species = e.speciesId().getPath();
        if (!ReactionClips.SPECIES.contains(species)) return;
        long now = e.level().getGameTime();
        CompoundTag old = e.getEntityData().get(LabPose.REACTION);
        if (!old.isEmpty()) {
            String previous = old.getString("clip");
            if (previous.endsWith(EMERGE) || (now == old.getLong("start")
                    && (!action.startsWith("blast_") || previous.contains(".blast_")))) return;
        }
        CompoundTag tag = new CompoundTag();
        tag.putString("clip", "animation." + species + "." + action);
        tag.putLong("start", now);
        e.getEntityData().set(LabPose.REACTION, tag);
        if (TRACKS.size() < 128 || TRACKS.containsKey(e.getUUID()))
            TRACKS.put(e.getUUID(), new Track(e.level().dimension(), e.getId(), now, new ArrayDeque<>(6)));
        if (MeshTimings.recording()) LOG.info("[exp8-action] dim={} id={} uuid={} tick={} yaw={} clip={} mask={}",
                e.level().dimension().location(), e.getId(), e.getUUID(), now, e.yBodyRot,
                tag.getString("clip"), e.visualMask());
    }

    public static void tick(TerminidEntity e) {
        if (e.level().isClientSide()) return;
        var tag = e.getEntityData().get(LabPose.REACTION);
        if (tag.isEmpty()) return;
        if (!enabled || e.isDying() || !e.isAlive() || Collapse.isCollapsed(e.getUUID())
                || e.level().getGameTime() - tag.getLong("start") >= ReactionClips.duration(tag.getString("clip"))) {
            e.getEntityData().set(LabPose.REACTION, new CompoundTag());
        }
    }

    public static String clip(TerminidEntity e) {
        if (e.isDying() || !e.isAlive()) return "";
        // A cosmetic hit reaction replaces the entire animated skeleton. Keep a committed
        // strike visible. Actual stagger/interruption clears the attack joints on the server.
        if (e instanceof com.myhd2.hd2enemies.entity.terminid.BileTitanEntity titan && titan.hasAttackPose()) return "";
        CompoundTag pose = e.getEntityData().get(LabPose.POSE);
        if (pose.getBoolean("charger")) return "lab.charger";
        if (pose.getBoolean("manualGait") || pose.getBoolean("titanTripod")
                || pose.getBoolean("corpsePhysics") || pose.getBoolean("down8")) return "";
        return e.getEntityData().get(LabPose.REACTION).getString("clip");
    }

    public static Map<String, M55Pose.Channels> channels(String key, double phase, CompoundTag pose) {
        return channels(key, phase, pose, 0);
    }

    /** Single bone writer: when autoGait / impulse owns boss or legs, reaction yields those bones. */
    public static Map<String, M55Pose.Channels> channels(String key, double phase, CompoundTag pose, double time) {
        if (key.equals("lab.charger")) return Map.of("boss", new M55Pose.Channels(0, 0,
                pose.getFloat("rz"), 0, pose.getFloat("py"), 0));
        Map<String, M55Pose.Channels> local = ReactionClips.sample(key, phase);
        if (local.isEmpty() || pose == null || !pose.contains("tick")) return local;
        boolean transition = pose.contains("handoff");
        long tick = (long) Math.floor(time);
        float w = transition ? TitanHandoff.weight(pose, tick, (float) (time - tick)) : 1f;
        if (transition) {
            var gait = M55Pose.root(pose, pose.getFloat("pitch"), true);
            var lean = pose.getCompound("impactLean");
            var other = local.getOrDefault("boss", M55Pose.FROZEN);
            local.put("boss", lean.isEmpty() ? TitanHandoff.mix(other, gait, w)
                    : TitanHandoff.leanRoot(gait, M55Pose.root(lean, lean.getFloat("pitch"), true), w));
        } else if (pose.contains("roll") || pose.getBoolean("autoGait")) {
            local.put("boss", M55Pose.root(pose, pose.getFloat("pitch"), true));
        }
        if (pose.contains("flhx")) {
            for (String leg : SnapshotLegOrder.BONE_KEYS) {
                String prefix = LegChain.bonePrefixFor(leg);
                int n = 0;
                for (String suffix : new String[]{"h", "m", "t", "a"}) {
                    String name = prefix + "_leg" + ++n;
                    var joint = n == 4 ? M55Pose.FROZEN : M55Pose.joint(pose, leg + suffix);
                    local.put(name, transition ? TitanHandoff.mix(local.getOrDefault(name, M55Pose.FROZEN), joint, w) : joint);
                }
            }
        }
        return local;
    }

    static OrdinaryMesh.Pose resolve(TerminidEntity e, RenderTimePayload.TargetFrame frame,
                                     OrdinaryShotPayload.Root root, long recv) {
        M55PoseFrame rendered = frame.statePose();
        String key = clip(e);
        if (key.isEmpty() || !key.equals(rendered.actionClip()) || !OrdinaryMesh.enabled()
                || e.isPassenger() || !e.debugClip().isEmpty()) return OrdinaryMesh.Pose.reject("lab-owner");
        boolean charger = key.equals("lab.charger");
        long start = e.getEntityData().get(LabPose.REACTION).getLong("start");
        double phase = charger ? 0 : Math.clamp(frame.renderTime() - start, 0, ReactionClips.duration(key));
        if ((!charger && frame.animationStart() != start) || Math.abs(rendered.actionPhase() - phase) > 0.001)
            return OrdinaryMesh.Pose.reject("lab-epoch");
        long mask = e.visualMask();
        CompoundTag tag = e.getEntityData().get(LabPose.POSE);
        if (charger) {
            var saved = TitanPoseHistory.select(e, rendered.poseTick(), frame.renderTime(), recv);
            if (saved == null) return OrdinaryMesh.Pose.reject("lab-publication");
            tag = saved.tag();
        } else {
            Track track = TRACKS.get(e.getUUID());
            if (track == null || track.start() != start || !track.dimension().equals(e.level().dimension())
                    || track.id() != e.getId()) return OrdinaryMesh.Pose.reject("lab-untracked");
            var saved = TitanPoseHistory.sample(track.frames(), rendered.poseTick(), frame.renderTime(), recv, mask);
            if (saved == null || saved.tag() == null || saved.mask() != mask)
                return OrdinaryMesh.Pose.reject("lab-changed");
            tag = saved.tag();
        }
        Vec3 origin = new Vec3(root.x(), root.y(), root.z());
        Vec3 delta = e.position().subtract(e.xOld, e.yOld, e.zOld);
        Vec3 relative = origin.subtract(e.position());
        double t = delta.lengthSqr() < 1e-10 ? 0 : Math.clamp(relative.dot(delta) / delta.lengthSqr(), -1, 0);
        if (!(delta.lengthSqr() < 1.0 && relative.subtract(delta.scale(t)).lengthSqr() <= 0.0001))
            return OrdinaryMesh.Pose.reject("lab-origin");
        var local = channels(key, phase, tag, frame.renderTime());
        if (local.isEmpty()) return OrdinaryMesh.Pose.reject("lab-clip");
        var matrices = ServerPose.transformsWithOverrides(e.speciesId().getPath(), "bind", 0, local);
        var state = new M55ShotPose(M55PoseFrame.Kind.LAB, key, phase, matrices, origin,
                M55Pose.cutRoot(tag.getString("cut")), "reaction");
        return new OrdinaryMesh.Pose(origin, frame.yaw(), phase, state, null, null);
    }
}
