package com.myhd2.hd2physicslab;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.entity.terminid.BileTitanEntity;
import hd2lab.math.Quat;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
public final class TitanHandoff {
    static final int TICKS = GaitWindow.RELEASE;
    private static final int MAX_ACTORS = 32;
    private static final Map<UUID, Last> recent = new HashMap<>();
    private record Last(int id, ResourceKey<Level> dimension, long tick, Vec3 position,
                        long mask, CompoundTag pose) {}
    private TitanHandoff() {}
    static boolean remember(TerminidEntity actor, CompoundTag pose) {
        UUID id = actor.getUUID();
        Last last = recent.get(id);
        if (last == null && recent.size() >= MAX_ACTORS) return false;
        long now = actor.level().getGameTime();
        int age = 0;
        boolean afterLean = false;
        if (last == null) {
            var clock = AnimClock.entry(actor.getId());
            if (actor.tickCount > TICKS && clock != null && clock.startTick() == now
                    && !clock.forced() && clock.action() == null && actor.onGround()) age = 1;
        } else if (matches(actor, last)) {
            if (!last.pose().getBoolean("autoGait") && now - last.tick() == GaitWindow.DELAY + 1) {
                afterLean = true;
                age = 1;
            } else if (last.tick() == now - 1) {
                int prior = last.pose().getInt("handoff");
                if (prior > 0 && prior < TICKS) age = prior + 1;
                afterLean = last.pose().getBoolean("afterLean");
            }
        }
        if (age > 0) {
            pose = pose.copy();
            pose.putInt("handoff", age);
            if (afterLean) pose.putBoolean("afterLean", true);
            actor.getEntityData().set(LabPose.POSE, pose);
        }
        recent.put(id, new Last(actor.getId(), actor.level().dimension(), now,
                actor.position(), actor.brokenMask(), pose));
        return age > 0;
    }
    private static boolean matches(TerminidEntity actor, Last last) {
        return actor.getId() == last.id() && actor.level().dimension().equals(last.dimension())
                && last.mask() == actor.brokenMask() && actor.position().distanceToSqr(last.position()) <= 1.0;
    }
    static boolean lean(TerminidEntity actor, CompoundTag tilt) {
        UUID id = actor.getUUID();
        Last last = recent.get(id);
        if (last == null) return false;
        if (!Impulse.transientLean(id) || !CombatGait.bound(actor) || !matches(actor, last)
                || actor.isNoAi() || actor.isNoGravity() || actor.isPassenger() || Collapse.isCollapsed(id)) {
            forget(id);
            return false;
        }
        long now = actor.level().getGameTime();
        var transition = leanPose(last.pose(), tilt, now);
        if (transition != null) {
            actor.getEntityData().set(LabPose.POSE, transition);
            return true;
        }
        recent.put(id, new Last(actor.getId(), actor.level().dimension(), now, actor.position(),
                actor.brokenMask(), tilt));
        return false;
    }
    static CompoundTag leanPose(CompoundTag previous, CompoundTag tilt, long now) {
        if (tilt.getLong("tick") != now || !previous.getString("cut").equals(tilt.getString("cut")))
            return null;
        var tail = tailPose(previous, now);
        if (tail == null) return null;
        tail.remove("visibilityOnly");
        tail.put("impactLean", tilt.copy());
        return tail;
    }
    static void forget(UUID id) { recent.remove(id); }
    static void clear() { recent.clear(); }
    public static float weight(CompoundTag pose, long tick, float partial) {
        int age = pose.getInt("handoff");
        if (age < 1 || age > TICKS || !Float.isFinite(partial)) return 0;
        double elapsed = Math.clamp(tick - pose.getLong("tick") + (double) partial, 0, GaitWindow.DELAY);
        double phase = age - 1 + elapsed;
        if (pose.getBoolean("autoGait")) {
            double lift = Math.min(TICKS, pose.getBoolean("afterLean") ? age : age - 1 + GaitWindow.DELAY);
            return (float) Math.min(1, phase / lift);
        }
        double t = Math.min(1, phase / TICKS);
        return (float) (1 - t*t*(3 - 2*t));
    }
    static CompoundTag tailPose(CompoundTag previous, long now) {
        long from = previous.getLong("tick");
        long age = now - from;
        if (age <= 0 || age >= TICKS || !previous.getBoolean("autoGait") || previous.contains("handoff")
                || !previous.contains("sampleTick") || from - previous.getLong("sampleTick") != GaitWindow.DELAY)
            return null;
        var tail = previous.copy();
        tail.remove("autoGait");
        tail.remove("slopeFeet");
        tail.remove("slopeLand");
        tail.remove("slopeSolved");
        tail.putBoolean("visibilityOnly", true);
        tail.putLong("fromSample", tail.getLong("sampleTick"));
        tail.remove("sampleTick");
        tail.putLong("tick", now);
        tail.putInt("handoff", (int) age);
        return tail;
    }
    static void finishTick(MinecraftServer server) {
        var it = recent.entrySet().iterator();
        while (it.hasNext()) {
            var item = it.next();
            Last last = item.getValue();
            var level = server.getLevel(last.dimension());
            if (level == null || !(level.getEntity(item.getKey()) instanceof BileTitanEntity actor)
                    || actor.getId() != last.id()) {
                it.remove();
                continue;
            }
            long now = level.getGameTime();
            if (now == last.tick()) continue;
            var current = actor.getEntityData().get(LabPose.POSE);
            if (current.contains("impactLean") && current.getLong("tick") == now) continue;
            if (!current.isEmpty() && !current.getBoolean("visibilityOnly")) {
                it.remove();
                continue;
            }
            var clock = AnimClock.entry(last.id());
            boolean action = clock != null && !clock.forced() && clock.action() != null;
            boolean eligible = matches(actor, last) && CombatGait.bound(actor)
                    && actor.isAlive() && !actor.isNoAi() && !actor.isNoGravity() && !actor.isPassenger()
                    && !actor.isEmerging() && !actor.isSleeping() && Math.abs(MeshHit.renderScaleOf(actor)-1) <= 1e-6
                    && !Collapse.isCollapsed(item.getKey()) && !Impulse.active(item.getKey());
            boolean nativeAction = action || actor.isStaggered() || actor.isSpittingBile();
            CompoundTag tail = null;
            if (eligible && nativeAction) {
                tail = tailPose(last.pose(), now);
            } else if (eligible && !last.pose().getBoolean("autoGait") && actor.onGround()
                    && clock != null && !clock.forced() && OrdinaryLoops.supports("bile_titan", clock.clip())
                    && now > last.tick() && now - last.tick() <= GaitWindow.DELAY) {
                tail = last.pose().copy();
                tail.putLong("tick", now);
                tail.putInt("handoff", 0);
                tail.putBoolean("visibilityOnly", true);
                tail.putBoolean("afterLean", true);
            }
            if (tail != null) {
                actor.getEntityData().set(LabPose.POSE, tail);
            } else {
                if (current.contains("handoff")) {
                    CompoundTag marker = new CompoundTag();
                    String cut = CombatGait.cut(actor);
                    if (!cut.isEmpty()) {
                        marker.putBoolean("visibilityOnly", true);
                        marker.putString("cut", cut);
                    }
                    actor.getEntityData().set(LabPose.POSE, marker);
                }
                it.remove();
            }
        }
    }
    public static M55Pose.Channels leanRoot(M55Pose.Channels gait, M55Pose.Channels tilt, double weight) {
        if (weight <= 0) return tilt;
        var base = mix(M55Pose.FROZEN, gait, weight);
        Quat rotation = Quat.fromZyxRadians(tilt.rx(), tilt.ry(), tilt.rz());
        double[] a = rotation.mul(Quat.fromZyxRadians(base.rx(), base.ry(), base.rz())).toEulerZyxRadians();
        var delta = rotation.rotate(new hd2lab.math.Vec3(-base.px(), base.py(), base.pz()));
        return new M55Pose.Channels((float) a[0], (float) a[1], (float) a[2],
                (float) (tilt.px() - delta.x()), (float) (tilt.py() + delta.y()), (float) (tilt.pz() + delta.z()));
    }
    public static M55Pose.Channels mix(M55Pose.Channels a, M55Pose.Channels b, double t) {
        if (t <= 0) return a;
        if (t >= 1) return b;
        Quat x = Quat.fromZyxRadians(a.rx(), a.ry(), a.rz());
        Quat y = Quat.fromZyxRadians(b.rx(), b.ry(), b.rz());
        double p = 1-t;
        double q = x.x()*y.x()+x.y()*y.y()+x.z()*y.z()+x.w()*y.w() < 0 ? -t : t;
        double[] r = new Quat(p*x.x()+q*y.x(), p*x.y()+q*y.y(), p*x.z()+q*y.z(),
                p*x.w()+q*y.w()).normalized().toEulerZyxRadians();
        return new M55Pose.Channels((float)r[0], (float)r[1], (float)r[2],
                (float)(p*a.px()+t*b.px()), (float)(p*a.py()+t*b.py()), (float)(p*a.pz()+t*b.pz()));
    }
}
