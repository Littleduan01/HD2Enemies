package com.myhd2.hd2physicslab;

import com.myhd2.hd2enemies.combat.bile.BileAcidMath;
import com.myhd2.hd2enemies.combat.bile.BileAcidStream;
import com.myhd2.hd2enemies.combat.bile.BileMouthKinematics;
import com.myhd2.hd2enemies.entity.terminid.TitanStomp;
import hd2lab.body.TitanPoseDriver;
import hd2lab.gait.LegChain;
import hd2lab.gait.LegIk;
import hd2lab.math.Quat;
import hd2lab.math.Vec3;
import hd2lab.rig.LegKinematics;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** Finite tables from the packaged refined rig. No per-tick clip decoding or world references. */
public final class TitanAttackRig {
    private static final String SPECIES = "bile_titan";
    private static final Vec3 NECK = new Vec3(0, 71.51 / 16, -16.50 / 16);
    private static final Vec3 LIPS = vector(BileMouthKinematics.BIND_LOCAL);
    private static final Vec3 FORWARD = new Vec3(0, -.15, -1).normalize();
    private static volatile TitanAttackRig instance;
    private final LegChain.Leg left, right;
    private final EnumMap<NativeAction, Frame[]> frames = new EnumMap<>(NativeAction.class);
    private record Frame(double[] root, Quat parent, Quat head, Vec3 pivot, Vec3 mouth, Vec3 forward,
                         M55Pose.Channels[] front) {}
    public record Jet(net.minecraft.world.phys.Vec3 mouth, net.minecraft.world.phys.Vec3 velocity,
                      M55Pose.Channels head) {}

    public static TitanAttackRig get() { return instance; }

    static void preload() {
        if (NetworkChain.chain() != null) instance = new TitanAttackRig(NetworkChain.chain());
    }

    TitanAttackRig(LegChain chain) {
        // GeckoMesh mirrors X. "l_front" is baked from physical index 2, "r_front" from 0.
        left = TitanPoseDriver.bakedLeg(chain, 2);
        right = TitanPoseDriver.bakedLeg(chain, 0);
        List<String> bones = Arrays.asList(ServerPose.boneNames(SPECIES));
        int boss = bones.indexOf("boss"), spine = bones.indexOf("spine_upper_1");
        int head = bones.indexOf("head"), jaw = bones.indexOf("jaw_upper");
        int[] indices = {bones.indexOf(left.hipBone()), bones.indexOf(left.midBone()), bones.indexOf(left.tibiaBone()),
                bones.indexOf(right.hipBone()), bones.indexOf(right.midBone()), bones.indexOf(right.tibiaBone())};
        double[][] local = new double[bones.size()][6];
        for (NativeAction action : List.of(NativeAction.STOMP, NativeAction.RAPID, NativeAction.WINDUP,
                NativeAction.SNAP, NativeAction.SPRAY)) {
            int count = (int) Math.floor(ServerPose.clipLength(SPECIES, action.clip)) + 1;
            Frame[] samples = new Frame[count];
            for (int i = 0; i < count; ++i) {
                var m = ServerPose.oneShotTransforms(SPECIES, action.clip, i, local);
                var channels = new M55Pose.Channels[6];
                for (int j = 0; j < 6; ++j) {
                    var a = local[indices[j]];
                    channels[j] = new M55Pose.Channels((float)a[0], (float)a[1], (float)a[2], 0, 0, 0);
                }
                samples[i] = new Frame(m[boss], Quat.fromMatrix3(m[spine]), Quat.fromMatrix3(m[head]),
                        transform(m[head], NECK), transform(m[jaw], LIPS),
                        Quat.fromMatrix3(m[jaw]).rotate(FORWARD), channels);
            }
            frames.put(action, samples);
        }
    }

    private Frame frame(NativeAction action, int tick) {
        Frame[] track = frames.get(action);
        return track[Math.clamp(tick, 0, track.length - 1)];
    }

    private static Vec3 vector(net.minecraft.world.phys.Vec3 v) { return new Vec3(v.x, v.y, v.z); }
    private static net.minecraft.world.phys.Vec3 mc(Vec3 v) {
        return new net.minecraft.world.phys.Vec3(v.x(), v.y(), v.z());
    }
    private static Vec3 transform(double[] m, Vec3 p) {
        return Quat.fromMatrix3(m).rotate(p).add(m[9], m[10], m[11]);
    }

    private static double smooth(double x) {
        double t = Math.clamp(x, 0, 1);
        return t * t * (3 - 2 * t);
    }

    /** Heading of the first integrated acid segment, in rendered model space. */
    private static Vec3 constrain(Vec3 direction) {
        double yaw = Math.clamp(Math.atan2(direction.x(), -direction.z()), -Math.toRadians(55), Math.toRadians(55));
        double pitch = Math.clamp(Math.atan2(direction.y(), Math.hypot(direction.x(), direction.z())),
                Math.toRadians(-72), Math.toRadians(38));
        return new Vec3(Math.sin(yaw) * Math.cos(pitch), Math.sin(pitch), -Math.cos(yaw) * Math.cos(pitch));
    }

    /**
     * Rotating the head moves the muzzle. Re-solve the existing ballistic launch from that
     * rotated point, then use exactly the resulting jaw axis for the first flight segment.
     * During preparation the same correction is eased in before the target freezes.
     */
    public Jet aim(NativeAction action, int tick, double weight, net.minecraft.world.phys.Vec3 origin,
                   float bodyYaw, double scale, net.minecraft.world.phys.Vec3 target, double speed,
                   net.minecraft.world.phys.Vec3 inherited) {
        Frame f = frame(action, tick);
        Quat body = Quat.fromYawDegrees(bodyYaw - 180);
        Vec3 local = f.mouth;
        Vec3 direction = f.forward;
        Quat adjust = Quat.IDENTITY;
        double magnitude = 0;
        for (int pass = 0; pass < 4; pass++) {
            var start = origin.add(mc(body.rotate(local.add(0, .01, 0)).scale(scale)));
            var initial = BileAcidMath.solveLaunchVelocity(start, target, speed, BileAcidStream.GRAVITY,
                    BileAcidStream.AIR_DRAG).add(inherited).add(0, -BileAcidStream.GRAVITY, 0);
            Vec3 desired = constrain(body.rotateInverse(vector(initial)));
            magnitude = initial.length();
            direction = f.forward.lerp(desired, smooth(weight)).normalize();
            adjust = LegIk.rotationBetween(f.forward, direction);
            local = f.pivot.add(adjust.rotate(f.mouth.sub(f.pivot)));
        }
        var head = TitanAttackPose.rotation(f.parent.conjugate().mul(adjust).mul(f.head));
        var start = origin.add(mc(body.rotate(local.add(0, .01, 0)).scale(scale)));
        var velocity = mc(body.rotate(direction).scale(magnitude)).add(0, BileAcidStream.GRAVITY, 0);
        return new Jet(start, velocity, head);
    }

    /** The authored discharge still has five ticks left after the last damaging packet. */
    public Jet settle(M55Pose.Channels last, int elapsed, net.minecraft.world.phys.Vec3 origin,
                      float bodyYaw, double scale) {
        Frame f = frame(NativeAction.SPRAY, 78 + elapsed);
        var nativeHead = TitanAttackPose.rotation(f.parent.conjugate().mul(f.head));
        var head = TitanHandoff.mix(last, nativeHead, smooth(elapsed / 5.0));
        var correction = f.parent.mul(Quat.fromZyxRadians(head.rx(), head.ry(), head.rz())).mul(f.head.conjugate());
        Vec3 local = f.pivot.add(correction.rotate(f.mouth.sub(f.pivot)));
        var body = Quat.fromYawDegrees(bodyYaw - 180);
        return new Jet(origin.add(mc(body.rotate(local.add(0, .01, 0)).scale(scale))),
                net.minecraft.world.phys.Vec3.ZERO, head);
    }

    /** Move the sole along a lifted arc, then solve all three joints under the animated root.
     * The target is fixed in world space. The caller converts it back to local every tick. */
    public boolean stomp(Map<String, M55Pose.Channels> out, TitanStomp kind, int age,
                         boolean rightFirst, Vec3 localTarget) {
        NativeAction action = kind == TitanStomp.RAPID ? NativeAction.RAPID : NativeAction.STOMP;
        Frame f = frame(action, age - 5);
        boolean second = kind == TitanStomp.RAPID && age >= kind.lockTick(2);
        boolean useRight = rightFirst != second;
        int hit = kind.contactTick(second ? 2 : 1);
        int lock = kind.lockTick(second ? 2 : 1);
        int reset = kind == TitanStomp.SINGLE ? 48 : second ? 41 : kind.lockTick(2);
        if (rightFirst) {
            mirror(out, left, f, 3);
            mirror(out, right, f, 0);
        }
        if (localTarget == null || age < lock || age >= reset) return false;
        LegChain.Leg leg = useRight ? right : left;
        boolean withdrawing = age > hit;
        double progress = withdrawing ? (reset - age) / (double) (reset - hit)
                : (age - lock) / (double) (hit - lock);
        Frame edge = frame(action, (withdrawing ? reset : lock) - 5);
        Vec3 surface = nativeSole(leg, edge, rightFirst);
        return arc(out, leg, f, surface, localTarget, progress, withdrawing,
                Math.min(age - lock, reset - age));
    }

    private static Vec3 nativeSole(LegChain.Leg leg, Frame f, boolean mirrored) {
        boolean right = leg.key().equals("fr");
        int src = (mirrored != right) ? 3 : 0;
        double sign = mirrored ? -1 : 1;
        Quat[] rotations = new Quat[3];
        for (int i = 0; i < 3; i++) {
            var a = f.front[src + i];
            rotations[i] = Quat.fromZyxRadians(a.rx(), sign * a.ry(), sign * a.rz());
        }
        Vec3 point = LegKinematics.sole(leg, rotations[0], rotations[1], rotations[2]);
        return transform(f.root, point).add(0, .01, 0);
    }

    // progress=0 at the authored pose and 1 on the locked point. XZ arrives first,
    // so the final part of the strike is a downward drive, not a sideways sweep.
    private static boolean arc(Map<String, M55Pose.Channels> out, LegChain.Leg leg, Frame f, Vec3 home,
                               Vec3 target, double progress, boolean withdrawing, int edgeTicks) {
        double across = smooth((progress - .08) / .80);
        Vec3 point = home.lerp(target, across);
        double arc = Math.sin(Math.PI * progress) * (withdrawing ? 1.06 : 1.92);
        var m = f.root;
        Vec3 hip = transform(m, leg.hip()).add(0, .01, 0);
        double dx = point.x() - hip.x(), dz = point.z() - hip.z();
        double inner = leg.contact().distanceTo(leg.knee()) - leg.l1Max() + .12;
        double clearance = Math.sqrt(Math.max(0, inner * inner - dx * dx - dz * dz));
        double y = Math.min(point.y() + arc, hip.y() - clearance);
        if (progress >= 1 && Math.abs(y - target.y()) > .001) return false;
        Vec3 goal = Quat.fromMatrix3(m).rotateInverse(new Vec3(point.x() - m[9], y - .01 - m[10], point.z() - m[11]));
        if (!CombatStride.reachable(leg, goal)) return false;
        var rotations = strikeRotations(leg, goal);
        int src = leg.key().equals("fr") ? 3 : 0;
        double weight = smooth(edgeTicks / 2.0);
        for (int i = 0; i < 3; i++) {
            String bone = leg.bonePrefix() + "_leg" + (i + 1);
            var nativePose = out.getOrDefault(bone, f.front[src + i]);
            out.put(bone, TitanHandoff.mix(nativePose, TitanAttackPose.rotation(rotations[i]), weight));
        }
        return true;
    }

    /** A strike under the body folds much tighter than a walking step. Keep both
     * triangles away from full extension so the elbow does not flip at the apex. */
    private static Quat[] strikeRotations(LegChain.Leg leg, Vec3 sole) {
        double a = leg.femurA(), b = leg.femurB();
        double distal = leg.contact().distanceTo(leg.knee());
        double reach = sole.distanceTo(leg.hip());
        double lower = Math.max(Math.abs(a - b), Math.abs(reach - distal));
        double upper = Math.min(a + b, reach + distal);
        double margin = Math.min(.60, .5 * (upper - lower));
        double fold = Math.clamp(leg.l1(), lower + margin, upper - Math.min(.025, .5 * margin));
        Vec3 knee = LegIk.solve(leg.hip(), sole, leg.poleReference(), fold, distal).knee();
        Vec3 mid = LegIk.solve(leg.hip(), knee, leg.mid().sub(leg.hip()), a, b).knee();
        Quat hip = LegIk.rotationBetween(leg.mid().sub(leg.hip()), mid.sub(leg.hip()));
        Quat femur = LegIk.rotationBetween(leg.knee().sub(leg.mid()), knee.sub(mid));
        Quat shin = LegIk.rotationBetween(leg.contact().sub(leg.knee()), sole.sub(knee));
        return new Quat[]{hip, hip.conjugate().mul(femur), femur.conjugate().mul(shin)};
    }

    private static void mirror(Map<String, M55Pose.Channels> out, LegChain.Leg leg, Frame f, int src) {
        for (int i = 0; i < 3; i++) {
            var a = f.front[src + i];
            out.put(leg.bonePrefix() + "_leg" + (i + 1),
                    new M55Pose.Channels(a.rx(), -a.ry(), -a.rz(), 0, 0, 0));
        }
    }

    /** Smoothly return the striking leg while the fast bile windup is already playing. */
    public void retract(Map<String, M55Pose.Channels> out, Vec3 lastTarget, boolean useRight, int age) {
        if (lastTarget == null || age >= TitanStomp.SNAP_TICKS) return;
        Frame f = frame(NativeAction.SNAP, age - 2);
        var leg = useRight ? right : left;
        int remaining = TitanStomp.SNAP_TICKS - age;
        Vec3 home = nativeSole(leg, frame(NativeAction.SNAP, TitanStomp.SNAP_TICKS - 2), false);
        arc(out, leg, f, home, lastTarget, remaining / (double)(TitanStomp.SNAP_TICKS + 1), true, remaining);
    }
}
