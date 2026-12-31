package hd2lab.rig;

import hd2lab.gait.LegChain;
import hd2lab.math.Quat;
import hd2lab.math.Vec3;

/**
 * Where a pose puts one foot. <b>One implementation</b>, used by the harness and by the client.
 *
 * <p><b>Why this class exists.</b> The arithmetic below had been written out three times before
 * ({@code PathParityTests}, {@code PosePitchTests}, {@code ExtendedPoseProbe}) and R1c would have made
 * it four, in the client's live parity instrument. That is precisely the failure this task is about:
 * the two render paths can only be compared by code that is identical for both, and two copies of
 * "where does this pose put the foot" can only agree by accident. The copies were verified to be
 * character-for-character the same before being folded in here, so no number moved.
 *
 * <p><b>The chain, exactly as the client composes it.</b> The rig is
 * {@code hip -> mid -> knee -> tip}; the gait solves a rotation for the hip ({@code leg1}), the femur
 * mid joint ({@code leg2}) and the tibia ({@code leg3}), and the ankle ({@code leg4}) is frozen, so
 * everything below the knee is rigid with the tibia. That makes the foot a three-rotation chain:
 *
 * <pre>
 *   mid  = hip + R_hip                * (bindMid  - bindHip)
 *   knee = mid + (R_hip * R_mid)      * (bindKnee - bindMid)
 *   sole = knee + (R_hip * R_mid * R_tibia) * (bindSole - bindKnee)
 * </pre>
 *
 * <p><b>Units: blocks.</b> {@code data/leg_chain.tsv} is written in blocks (model units / 16), so
 * every point this class returns is in blocks. A rotation pivot taken from a GeckoLib bone, on the
 * other hand, is in <i>model units</i> - {@link #ROOT_PIVOT_BLOCKS} and
 * {@link #ROOT_PIVOT_MODEL_UNITS} are the same pivot in the two units, and passing one where the
 * other is expected is off by a factor of sixteen with nothing to report it.
 *
 * <p><b>The root pitch.</b> The gait rotates the creature about its ROOT and publishes each joint in
 * creature space, so the client has to put that rotation back - see {@link RootPitch}, whose contract
 * this class implements in the one order that was measured live: position offset first, then rotate
 * about the root bone's pivot.
 */
public final class LegKinematics {

    /** Model units per block in the production geometry (one geo unit is 1/16 block). */
    public static final double MODEL_UNITS_PER_BLOCK = 16.0;

    /**
     * The production model's root bone pivot (geo {@code boss}: {@code 0, 74.74, 1.76} units).
     *
     * <p>GeckoLib rotates a bone about its pivot while the engine rotates the creature about the model
     * origin, and the difference between those two centres is this vector: 4.671 blocks of lever arm,
     * worth about two blocks of foot error if it is left out.
     */
    public static final Vec3 ROOT_PIVOT_MODEL_UNITS = new Vec3(0.0, 74.74, 1.76);

    /** The same pivot in blocks, which is the unit the leg chain and every point here use. */
    public static final Vec3 ROOT_PIVOT_BLOCKS =
            ROOT_PIVOT_MODEL_UNITS.scale(1.0 / MODEL_UNITS_PER_BLOCK);

    private LegKinematics() {
    }

    /**
     * The foot (the bind sole) in <b>creature space</b> for three solved joint rotations.
     *
     * @param bind  one leg from {@code data/leg_chain.tsv}, all points in blocks
     * @param hip   local rotation of the hip bone ({@code leg1})
     * @param mid   local rotation of the femur mid joint ({@code leg2}); identity while the femur is
     *              folded, which is what "frozen" meant before the extendable-femur solve
     * @param tibia local rotation of the tibia ({@code leg3})
     */
    public static Vec3 sole(LegChain.Leg bind, Quat hip, Quat mid, Quat tibia) {
        Vec3 kneePos = knee(bind, hip, mid);
        Quat tibiaWorld = hip.mul(mid).mul(tibia);
        return kneePos.add(tibiaWorld.rotate(bind.contact().sub(bind.knee())));
    }

    /** The knee (the apex the tibia hangs from) in creature space, after the hip and femur mid joints. */
    public static Vec3 knee(LegChain.Leg bind, Quat hip, Quat mid) {
        Vec3 midPos = bind.hip().add(hip.rotate(bind.mid().sub(bind.hip())));
        return midPos.add(hip.mul(mid).rotate(bind.knee().sub(bind.mid())));
    }

    /**
     * The same, from the ZYX Euler triples the wire actually carries.
     *
     * <p>Both channels publish {@code {x, y, z}} radians and the client turns each triple back into a
     * rotation with {@link Quat#fromZyxRadians} - the declared inverse of
     * {@link Quat#toEulerZyxRadians}, and the composition GeckoLib applies ({@code Rz * Ry * Rx}). Doing
     * that conversion here means the tag path and the snapshot path are decoded by the same line of
     * code, which is the whole point.
     */
    public static Vec3 sole(LegChain.Leg bind, double[] hipZyx, double[] midZyx, double[] tibiaZyx) {
        return sole(bind, fromZyx(hipZyx), fromZyx(midZyx), fromZyx(tibiaZyx));
    }

    /** {@code {rotX, rotY, rotZ}} radians to the rotation {@code Rz * Ry * Rx}. */
    public static Quat fromZyx(double[] euler) {
        return Quat.fromZyxRadians(euler[0], euler[1], euler[2]);
    }

    /**
     * Applies the root pitch the way GeckoLib applies it to the root bone: translate the pivot to the
     * origin, rotate, translate back, and add the offset that moves the rotation's centre onto the
     * model origin.
     */
    public static Vec3 applyRootPitch(RootPitch pitch, Vec3 pivot, Vec3 point) {
        Vec3 offset = new Vec3(pitch.posX(), pitch.posY(), pitch.posZ());
        return offset.add(pivot.add(pitch.rotation().rotate(point.sub(pivot))));
    }

    /**
     * The point a client actually draws, in world coordinates: entity yaw, root pitch, entity position.
     *
     * <p>Both channels share the entity's position and yaw, so those cancel in a comparison between the
     * two paths - but leaving them out would make the reported number a model-space length that no
     * longer means "blocks on screen", and the acceptance criterion is in blocks.
     */
    public static Vec3 drawn(Vec3 rootPosition, Quat yaw, RootPitch pitch, Vec3 pivot, Vec3 modelPoint) {
        return rootPosition.add(yaw.rotate(applyRootPitch(pitch, pivot, modelPoint)));
    }
}
