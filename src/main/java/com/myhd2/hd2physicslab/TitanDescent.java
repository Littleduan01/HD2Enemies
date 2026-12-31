package com.myhd2.hd2physicslab;
import com.myhd2.hd2enemies.entity.terminid.BileTitanEntity;
import hd2lab.body.TitanPoseDriver;
import hd2lab.creature.SnapshotLegOrder;
import hd2lab.gait.LegChain;
import hd2lab.math.Quat;
import hd2lab.math.Vec3;
import hd2lab.rig.LegKinematics;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.shapes.Shapes;
final class TitanDescent {
    private static final int DELAY = GaitWindow.DELAY;
    private static final int SWING = 6;
    private static final double SOLE_BIAS = .01;
    private static final double MAX_SWING_TRAVEL = .85;
    private static final double[] WIDTH = {1, .84, .68, .52, .36, .22};
    private static final double[] SIDE = {0, .55, -.55};
    private final Sample[] history = new Sample[DELAY];
    private final LegChain.Leg[] legs = new LegChain.Leg[4];
    private final Foot[] feet = new Foot[4];
    private int cursor, age, recovery;
    private Sample latest;
    private record Sample(long tick, Vec3 origin, double yaw, long mask) {}
    private static final class Foot {
        Vec3 point, start, goal;
        int elapsed;
        boolean planted;
    }
    private record Body(Vec3 origin, Quat facing, Quat tilt, Vec3 offset) {
        Vec3 world(Vec3 local) {
            return origin.add(facing.rotate(tilt.rotate(local).add(offset))).add(0, SOLE_BIAS, 0);
        }
        Vec3 local(Vec3 world) {
            return tilt.rotateInverse(facing.rotateInverse(world.sub(origin)).sub(offset).add(0, -SOLE_BIAS, 0));
        }
    }
    static CompoundTag publish(BileTitanEntity actor, CompoundTag tag, TitanDescent state) {
        if (!(actor.level() instanceof ServerLevel level)) return tag;
        String nav = actor.terrainNavigationStatus();
        boolean descending = "DESCENDING".equals(nav);
        if (!descending && (state.latest == null || !"LANDED".equals(nav))) {
            state.reset();
            return tag;
        }
        CompoundTag result = state.sample(NetworkChain.chain(), tag, level.getGameTime(),
                new Vec3(actor.getX(), actor.getY(), actor.getZ()), 180.0 - actor.yBodyRot, actor.brokenMask(),
                descending, (x, z, y) -> top(level, x, z, y));
        if (result != tag) actor.getEntityData().set(LabPose.POSE, result);
        return result;
    }
    void reset() {
        if (latest == null) return;
        latest = null;
        recovery = age = cursor = 0;
        java.util.Arrays.fill(history, null);
        java.util.Arrays.fill(feet, null);
    }
    CompoundTag sample(LegChain chain, CompoundTag tag, long now, Vec3 origin, double yaw,
                       long mask, boolean descending, CombatStride.Floor floor) {
        if (chain == null || !tag.getBoolean("autoGait") || tag.contains("handoff")
                || tag.getLong("tick") != now || !tag.contains("sampleTick")
                || now - tag.getLong("sampleTick") != DELAY || !origin.isFinite() || !Double.isFinite(yaw)) {
            reset();
            return tag;
        }
        if (latest != null && (latest.tick + 1 != now || latest.mask != mask ||
                latest.origin.distanceTo(origin) > 1 || Math.abs(Math.IEEEremainder(yaw - latest.yaw, 360)) > 35)) {
            reset();
        }
        if (latest == null && !descending) return tag;
        if (descending) recovery = 0;
        else if (++recovery >= DELAY + GaitWindow.RELEASE) {
            reset();
            return tag;
        }
        Sample delayed = history[cursor];
        latest = new Sample(now, origin, yaw, mask);
        history[cursor] = latest;
        cursor = (cursor + 1) % DELAY;
        if (delayed == null) return tag;
        if (delayed.tick != tag.getLong("sampleTick")) {
            reset();
            return tag;
        }
        Vec3 lead = origin.sub(delayed.origin);
        lead = new Vec3(lead.x(), 0, lead.z()).scale(1.0 / DELAY);
        if (lead.length() > .25) lead = lead.normalize().scale(.25);
        var body = new Body(delayed.origin, Quat.fromAxisAngle(Vec3.UNIT_Y, Math.toRadians(delayed.yaw)),
                rotation(tag, "r"), new Vec3(tag.getFloat("ox"), tag.getFloat("oy"), tag.getFloat("oz")));
        String cut = tag.getString("cut");
        int planted = 0, landed = 0, solved = 0;
        var out = tag.copy();
        for (int i = 0; i < 4; i++) {
            if (legs[i] == null) legs[i] = TitanPoseDriver.bakedLeg(chain, i);
            var leg = legs[i];
            String k = leg.key();
            if (k.equals(cut)) continue;
            Foot foot = feet[i];
            if (foot == null) {
                feet[i] = foot = new Foot();
                Vec3 sole = LegKinematics.sole(leg, rotation(tag, k+"h"), rotation(tag, k+"m"), rotation(tag, k+"t"));
                foot.point = body.world(sole);
                foot.planted = valid(foot.point, body, leg, floor);
            }
            int phase = switch (i) { case 0 -> 0; case 2 -> 3; case 1 -> 6; default -> 9; };
            boolean step = age % 12 == phase;
            boolean touchdown = advance(foot, leg, body, floor, lead, step);
            if (foot.point == null || !reachable(leg, body.local(foot.point))) {
                feet[i] = null;
                continue;
            }
            Vec3 local = body.local(foot.point);
            var pose = TitanPoseDriver.solve(leg, local);
            if (LegKinematics.sole(leg, pose.hip(), pose.mid(), pose.tibia()).distanceTo(local) > .001) {
                feet[i] = null;
                continue;
            }
            double resume = Math.max(0, recovery - DELAY) / (double) GaitWindow.RELEASE;
            put(out, k + "h", pose.hip(), resume);
            put(out, k + "m", pose.mid(), resume);
            put(out, k + "t", pose.tibia(), resume);
            int bit = 1 << SnapshotLegOrder.slotOf(k);
            solved |= bit;
            if (resume == 0 && foot.planted) planted |= bit;
            if (resume == 0 && touchdown) landed |= bit;
        }
        age++;
        if (solved == 0) return tag;
        out.putInt("slopeFeet", planted);
        out.putInt("slopeLand", landed);
        out.putInt("slopeSolved", solved);
        return out;
    }
    private static boolean advance(Foot f, LegChain.Leg leg, Body body, CombatStride.Floor floor,
                                   Vec3 velocity, boolean step) {
        if (f.planted && !valid(f.point, body, leg, floor)) f.planted = false;
        if (f.goal != null && !valid(f.goal, body, leg, floor)) f.goal = null;
        if (f.goal == null && (step || !f.planted)) {
            Vec3 next = landing(leg, body, floor, velocity, f.point);
            if (next != null && (!f.planted || f.point.distanceTo(next) > .35)) {
                f.goal = next;
                f.start = f.point;
                f.elapsed = 0;
                f.planted = false;
            }
        }
        if (f.goal == null) {
            if (!f.planted) f.point = null;
            return false;
        }
        if (++f.elapsed >= SWING && f.point.distanceTo(f.goal) <= MAX_SWING_TRAVEL) {
            f.point = f.goal;
            f.goal = null;
            f.planted = true;
            return true;
        }
        double t = Math.min(1, f.elapsed / (double) SWING);
        double a = t*t*(3 - 2*t);
        Vec3 p = f.start.lerp(f.goal, a);
        double y = floor.height(p.x(), p.z(), body.origin.y());
        double clearance = .45 * Math.sin(Math.PI * t);
        if (Double.isFinite(y)) p = new Vec3(p.x(), Math.max(y, p.y()), p.z());
        p = p.add(0, clearance, 0);
        double travel = f.point.distanceTo(p);
        if (travel > MAX_SWING_TRAVEL) {
            p = f.point.lerp(p, MAX_SWING_TRAVEL / travel);
            double edge = floor.height(p.x(), p.z(), body.origin.y());
            if (Double.isFinite(edge) && p.y() < edge) p = new Vec3(p.x(), edge, p.z());
        }
        f.point = p;
        return false;
    }
    private static boolean valid(Vec3 point, Body body, LegChain.Leg leg, CombatStride.Floor floor) {
        return reachable(leg, body.local(point)) &&
                Math.abs(floor.height(point.x(), point.z(), body.origin.y()) - point.y()) < 1e-5;
    }
    private static Vec3 landing(LegChain.Leg leg, Body body, CombatStride.Floor floor,
                                Vec3 velocity, Vec3 previous) {
        Vec3 rest = leg.contact();
        Vec3 reach = body.facing.rotate(new Vec3(rest.x(), 0, rest.z()));
        Vec3 lead = velocity.scale(SWING);
        Vec3 desired = body.origin.add(reach).add(lead);
        Vec3 side = Vec3.UNIT_Y.cross(reach).normalize();
        Vec3 best = null;
        double score = Double.POSITIVE_INFINITY;
        for (double width : WIDTH) {
            for (double shift : SIDE) {
                Vec3 p = body.origin.add(reach.scale(width)).add(lead).add(side.scale(shift));
                double y = floor.height(p.x(), p.z(), body.origin.y());
                if (!Double.isFinite(y)) continue;
                p = new Vec3(p.x(), y, p.z());
                Vec3 local = body.local(p);
                if (local.x()*rest.x() <= 0 || local.z()*rest.z() <= 0 || !reachable(leg, local)) continue;
                double dx = desired.x() - p.x(), dz = desired.z() - p.z();
                double cost = dx*dx + dz*dz + .18*p.sub(previous).lengthSqr();
                if (cost < score) {
                    score = cost;
                    best = p;
                }
            }
        }
        return best;
    }
    private static boolean reachable(LegChain.Leg leg, Vec3 point) {
        double d = point.distanceTo(leg.hip());
        double end = leg.contact().distanceTo(leg.knee());
        return Math.max(Math.abs(leg.femurA()-leg.femurB()), Math.abs(d-end)) + 1e-5
                <= Math.min(leg.femurA()+leg.femurB(), d+end);
    }
    static double top(ServerLevel level, double x, double z, double y) {
        var p = new BlockPos.MutableBlockPos();
        p.set(x, y, z);
        if (!level.hasChunkAt(p)) return Double.NaN;
        for (int h = (int) Math.floor(y+3); h >= Math.floor(y-6); h--) {
            p.setY(h);
            var state = level.getBlockState(p);
            if (state.isAir()) continue;
            var shape = state.getCollisionShape(level, p);
            double top = Double.NEGATIVE_INFINITY;
            if (shape == Shapes.block()) top = h+1;
            else for (var box : shape.toAabbs()) {
                double fx = x-p.getX(), fz = z-p.getZ();
                if (fx >= box.minX && fx < box.maxX && fz >= box.minZ && fz < box.maxZ)
                    top = Math.max(top, h+box.maxY);
            }
            if (Double.isFinite(top)) return top <= y+2.25 && top >= y-6 ? top : Double.NaN;
        }
        return Double.NaN;
    }
    private static Quat rotation(CompoundTag tag, String key) {
        return Quat.fromZyxRadians(tag.getFloat(key+"x"), tag.getFloat(key+"y"), tag.getFloat(key+"z"));
    }
    private static void put(CompoundTag tag, String key, Quat q, double resume) {
        var angles = q.toEulerZyxRadians();
        if (resume > 0) {
            var solved = new M55Pose.Channels((float) angles[0], (float) angles[1], (float) angles[2], 0, 0, 0);
            var pose = TitanHandoff.mix(solved, M55Pose.joint(tag, key), resume);
            angles = new double[] {pose.rx(), pose.ry(), pose.rz()};
        }
        tag.putFloat(key+"x", (float)angles[0]);
        tag.putFloat(key+"y", (float)angles[1]);
        tag.putFloat(key+"z", (float)angles[2]);
    }
}
