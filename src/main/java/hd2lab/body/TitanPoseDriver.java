package hd2lab.body;

import hd2lab.creature.SnapshotLegOrder;
import hd2lab.gait.LegChain;
import hd2lab.gait.LegIk;
import hd2lab.math.Quat;
import hd2lab.math.Vec3;
import hd2lab.rig.LegKinematics;

import java.util.ArrayList;
import java.util.List;

/** Applies measured torso and foot travel to the four actual folded Titan chains, in blocks. */
public final class TitanPoseDriver {
    private static final List<String> PHYSICAL_KEYS = List.of("fl", "bl", "fr", "br");

    public record Limb(String boneKey, Quat hip, Quat mid, Quat tibia) {}
    public record Frame(Vec3 origin, Quat rotation, List<Limb> legs) {}

    private final TripodRig rig = new TripodRig();
    private final TripodStance stance = new TripodStance(rig);
    private final Vec3 initialTorso = rig.torso.position();
    private final Vec3[] initialSoles = new Vec3[4];
    private final Quat[] initialUpper = new Quat[4];
    private final LegChain.Leg[] binds = new LegChain.Leg[4];
    private final double groundLift;

    public TitanPoseDriver(LegChain chain) {
        if (chain.size() != PHYSICAL_KEYS.size()) {
            throw new IllegalArgumentException("Titan needs exactly four distinct leg chains");
        }
        groundLift = -chain.legs().stream().mapToDouble(l -> l.contact().y()).average().orElseThrow();
        for (int i = 0; i < binds.length; i++) {
            // Gecko bakes the X pivot mirrored. Use the geometry belonging to the actual
            // named mesh on that side; the left and right authored meshes differ slightly.
            binds[i] = bakedLeg(chain, i);
            initialSoles[i] = sourceSole(i);
            initialUpper[i] = upper(i).orientation();
        }
    }

    /** Gecko translates a bone by (-posX,+posY,+posZ) before rotating about its pivot. */
    public static Vec3 rootBonePosition(Quat rotation, Vec3 pivot) {
        return mirror(rotation.rotate(pivot).sub(pivot));
    }

    /** Shared baked geometry for a navigation-driven actor and the standalone trial. */
    public static LegChain.Leg bakedLeg(LegChain chain, int i) {
        String key = SnapshotLegOrder.boneKeyForLeg(PHYSICAL_KEYS.get(i), true);
        LegChain.Leg raw = chain.leg(key);
        return new LegChain.Leg(key, mirror(raw.hip()), mirror(raw.mid()), mirror(raw.knee()),
                mirror(raw.tip()), mirror(raw.contact()), raw.footDrop(), raw.l1(), raw.l2(),
                raw.meshMinY(), raw.tris());
    }

    private static Vec3 mirror(Vec3 p) {
        return new Vec3(-p.x(), p.y(), p.z());
    }

    private RigidBody upper(int i) {
        return rig.legs.get(i).knee.bodyA();
    }

    private Vec3 sourceSole(int i) {
        return rig.legs.get(i).solePosition();
    }

    public void step() {
        stance.step();
        if (rig.solver.nonFiniteEvents() != 0) {
            throw new IllegalStateException("Non-finite Titan gait state");
        }
    }
    public void destroy(int index) { stance.destroy(index); }
    public boolean startWalk() { return stance.startWalk(); }
    public boolean startFiveBlockWalk() { return stance.startFiveBlockWalk(); }
    public TripodStance stance() { return stance; }

    /** Sole in the ground-plane coordinate system used to spawn this actor at Minecraft yaw 180. */
    public Vec3 drawnSole(Frame frame, int leg) {
        Limb pose = frame.legs().get(leg);
        Vec3 sole = LegKinematics.sole(binds[leg], pose.hip(), pose.mid(), pose.tibia());
        return frame.origin().add(frame.rotation().rotate(sole));
    }

    public Frame frame() {
        Quat rotation = rig.torso.orientation();
        Vec3 pivot = LegKinematics.ROOT_PIVOT_BLOCKS;
        Vec3 origin = rig.torso.position().sub(initialTorso).add(0, groundLift, 0)
                .add(pivot.sub(rotation.rotate(pivot)));
        List<Limb> result = new ArrayList<>(4);
        for (int i = 0; i < binds.length; i++) {
            LegChain.Leg bind = binds[i];
            if (rig.legs.get(i).destroyed()) {
                // The remaining upper stump inherits the actual passive hip and its attempted swing.
                // The removed distal segment has no standing target or contact.
                Quat hip = rotation.conjugate().mul(upper(i).orientation()).mul(initialUpper[i].conjugate());
                result.add(new Limb(bind.key(), hip, Quat.IDENTITY, Quat.IDENTITY));
                continue;
            }
            Vec3 displacement = sourceSole(i).sub(initialSoles[i]);
            Vec3 target = new Vec3(bind.contact().x(), 0, bind.contact().z()).add(displacement);
            result.add(solve(bind, rotation.rotateInverse(target.sub(origin))));
        }
        return new Frame(origin, rotation, List.copyOf(result));
    }

    public static Limb solve(LegChain.Leg leg, Vec3 sole) {
        // The terminal mesh includes the toe. Solving to its measured material contact
        // directly avoids treating the ankle pivot as a point on the floor.
        double distal = leg.contact().distanceTo(leg.knee());
        double reach = sole.distanceTo(leg.hip());
        double a = leg.femurA();
        double b = leg.femurB();
        double min = Math.max(Math.abs(a - b), Math.abs(reach - distal)) + 1e-7;
        double max = Math.min(a + b, reach + distal) - 1e-7;
        if (!(min <= max)) {
            throw new IllegalStateException("Unreachable Titan sole " + leg.key() + " at " + sole);
        }
        double fold = Math.clamp(leg.l1() * reach / leg.restReach(), min, max);
        Vec3 knee = LegIk.solve(leg.hip(), sole, leg.poleReference(), fold, distal).knee();
        Vec3 mid = LegIk.solve(leg.hip(), knee, leg.mid().sub(leg.hip()), a, b).knee();
        Quat hip = LegIk.rotationBetween(leg.mid().sub(leg.hip()), mid.sub(leg.hip()));
        Quat midAbs = LegIk.rotationBetween(leg.knee().sub(leg.mid()), knee.sub(mid));
        Quat tibiaAbs = LegIk.rotationBetween(leg.contact().sub(leg.knee()), sole.sub(knee));
        return new Limb(leg.key(), hip, hip.conjugate().mul(midAbs), midAbs.conjugate().mul(tibiaAbs));
    }
}
