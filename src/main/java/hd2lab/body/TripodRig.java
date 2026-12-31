package hd2lab.body;

import hd2lab.math.Quat;
import hd2lab.math.Vec3;

import java.util.ArrayList;
import java.util.List;

/** The V3B free torso and four spatially articulated legs on a flat test surface. */
public final class TripodRig {
    private static final double FEMUR = 4.0;
    private static final double TIBIA = 3.5;
    private static final double FOOT = 0.6;
    private static final double STAND_ANKLE = 0.600;
    private static final double STAND_HIP = Math.asin(TIBIA * Math.sin(STAND_ANKLE) / FEMUR);
    private static final double STAND_KNEE = -STAND_ANKLE - STAND_HIP;
    static final double STAND_Y = FEMUR * Math.cos(STAND_HIP)
            + TIBIA * Math.cos(STAND_ANKLE) + FOOT + 0.8;

    private static final double HIP_STIFFNESS = 3600.0;
    private static final double KNEE_STIFFNESS = 3600.0;
    private static final double ANKLE_STIFFNESS = 2400.0;
    private static final double MAX_TORQUE = 300.0;

    public final RigidBody torso;
    public final List<Leg> legs;
    public final XpbdSolver solver;

    public TripodRig() {
        torso = RigidBody.box(new Vec3(2.0, 1.6, 4.0), 1000.0,
                new Vec3(0.0, STAND_Y, 0.0), Quat.IDENTITY);
        solver = new XpbdSolver();
        solver.add(torso);
        List<Leg> assembled = new ArrayList<>(4);
        assembled.add(addLeg("front_left", -0.7, -1.3));
        assembled.add(addLeg("rear_left", -0.7, 1.3));
        assembled.add(addLeg("front_right", 0.7, -1.3));
        assembled.add(addLeg("rear_right", 0.7, 1.3));
        legs = List.copyOf(assembled);
    }

    private Leg addLeg(String name, double x, double z) {
        Vec3 hipLocal = new Vec3(x, -0.8, z);
        Vec3 hipPoint = torso.worldPoint(hipLocal);
        Quat femurRotation = Quat.fromAxisAngle(Vec3.UNIT_X, STAND_HIP);
        Quat tibiaRotation = Quat.fromAxisAngle(Vec3.UNIT_X, -STAND_ANKLE);
        Vec3 kneePoint = hipPoint.sub(femurRotation.rotate(new Vec3(0.0, FEMUR, 0.0)));
        Vec3 anklePoint = kneePoint.sub(tibiaRotation.rotate(new Vec3(0.0, TIBIA, 0.0)));
        RigidBody femur = RigidBody.box(new Vec3(0.5, FEMUR, 0.5), 60.0,
                hipPoint.sub(femurRotation.rotate(new Vec3(0.0, FEMUR * 0.5, 0.0))), femurRotation);
        RigidBody tibia = RigidBody.box(new Vec3(0.45, TIBIA, 0.45), 50.0,
                kneePoint.sub(tibiaRotation.rotate(new Vec3(0.0, TIBIA * 0.5, 0.0))), tibiaRotation);
        RigidBody foot = RigidBody.box(new Vec3(0.6, FOOT, 1.0), 20.0,
                anklePoint.sub(new Vec3(0.0, FOOT * 0.5, 0.0)), Quat.IDENTITY);

        UniversalJoint hip = UniversalJoint.of(torso, hipLocal, femur,
                new Vec3(0.0, FEMUR * 0.5, 0.0), Vec3.UNIT_Z, Vec3.UNIT_X)
                .drive(0.0, STAND_HIP, HIP_STIFFNESS, MAX_TORQUE);
        HingeJoint knee = HingeJoint.of(femur, new Vec3(0.0, -FEMUR * 0.5, 0.0), tibia,
                new Vec3(0.0, TIBIA * 0.5, 0.0), Vec3.UNIT_X, 0.45)
                .limits(-2.0, 0.2).drive(STAND_KNEE, KNEE_STIFFNESS, MAX_TORQUE);
        UniversalJoint ankle = UniversalJoint.of(tibia, new Vec3(0.0, -TIBIA * 0.5, 0.0), foot,
                new Vec3(0.0, FOOT * 0.5, 0.0), Vec3.UNIT_X, Vec3.UNIT_Z)
                .drive(STAND_ANKLE, 0.0, ANKLE_STIFFNESS, MAX_TORQUE);
        List<FrictionContact> contacts = List.of(
                contact(foot, 0.2, 0.4), contact(foot, 0.2, -0.4),
                contact(foot, -0.2, -0.4), contact(foot, -0.2, 0.4));
        solver.add(femur);
        solver.add(tibia);
        solver.add(foot);
        solver.add(hip);
        solver.add(knee);
        solver.add(ankle);
        for (FrictionContact contact : contacts) {
            solver.add(contact);
        }
        return new Leg(name, hipLocal, hip, knee, ankle, contacts);
    }

    private static FrictionContact contact(RigidBody foot, double x, double z) {
        return new FrictionContact(foot, new Vec3(x, -FOOT * 0.5, z), 0.0, 1.0);
    }

    public static final class Leg {
        public final String name;
        public final UniversalJoint hip;
        public final HingeJoint knee;
        public final UniversalJoint ankle;
        public final List<FrictionContact> contacts;
        final Vec3 hipLocal;
        private boolean destroyed;

        private Leg(String name, Vec3 hipLocal, UniversalJoint hip, HingeJoint knee,
                UniversalJoint ankle, List<FrictionContact> contacts) {
            this.name = name;
            this.hipLocal = hipLocal;
            this.hip = hip;
            this.knee = knee;
            this.ankle = ankle;
            this.contacts = contacts;
        }

        public boolean destroyed() {
            return destroyed;
        }

        public void destroy() {
            destroyed = true;
            hip.disableMotor();
            knee.disableMotor();
            ankle.disableMotor();
            for (FrictionContact contact : contacts) {
                contact.setEnabled(false);
            }
        }

        public boolean loaded() {
            for (FrictionContact contact : contacts) {
                if (contact.normalImpulse() > 0.0) {
                    return true;
                }
            }
            return false;
        }

        /** Current material centre of the four sole contacts, also valid before the first solve. */
        Vec3 solePosition() {
            return ankle.child().worldPoint(new Vec3(0, -FOOT * 0.5, 0));
        }

        double soleY() {
            double result = 0.0;
            for (FrictionContact contact : contacts) {
                result += contact.pointY();
            }
            return result / contacts.size();
        }

        double soleZ() {
            double result = 0.0;
            for (FrictionContact contact : contacts) {
                result += contact.pointZ();
            }
            return result / contacts.size();
        }

        /** Level-sole inverse kinematics in the target torso frame, followed by joint drives. */
        void target(double dx, double dy, double dz, double torsoRoll) {
            double sin = Math.sin(torsoRoll);
            double cos = Math.cos(torsoRoll);
            double x = cos * dx + sin * (dy + FOOT) - hipLocal.x();
            double y = -sin * dx + cos * (dy + FOOT) - hipLocal.y();
            double z = dz - hipLocal.z();
            double lateral = Math.atan2(x, -y);
            double reach = Math.hypot(x, y);
            double cosine = (reach * reach + z * z - FEMUR * FEMUR - TIBIA * TIBIA)
                    / (2.0 * FEMUR * TIBIA);
            double bend = -Math.acos(Math.max(-1.0, Math.min(1.0, cosine)));
            double pitch = Math.atan2(-z, reach)
                    - Math.atan2(TIBIA * Math.sin(bend), FEMUR + TIBIA * Math.cos(bend));
            hip.setTargets(lateral, pitch);
            knee.setTarget(bend);
            ankle.setTargets(-pitch - bend, -lateral - torsoRoll);
        }
    }
}
