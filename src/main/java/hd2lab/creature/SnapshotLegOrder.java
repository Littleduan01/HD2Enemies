package hd2lab.creature;

import java.util.List;

/**
 * Which leg fills which slot on the SNAPSHOT channel, and which bone that slot poses.
 *
 * <p><b>Why this is its own class.</b> On 2026-10-21 the entity-data path stopped publishing legs by
 * their anatomical name and started publishing them by <b>bone</b> name: the baked GeckoMesh model is
 * the X-mirror of the geo JSON, so the bone called {@code l_front} carries the geo's RIGHT-front
 * geometry and has to be posed with the right-front leg's angles ({@code poseMirror} in
 * {@code LabGait}). The snapshot channel was filled one day later and did not apply that rule: it wrote
 * leg {@code fl} into slot 0, which the client poses on bone {@code l_front}. The two render paths
 * therefore drew each leg with the opposite leg's angles - measured at <b>2.0-2.8 blocks</b> of foot
 * position on a stair walk ({@code ChannelParityTests}), not the 6.8 blocks that separate the two legs'
 * bind soles, because a left leg copying the right leg's phase is nearly the mirrored pose on a
 * straight walk. That is why a week of live A/B did not catch it and why the number had to be measured.
 *
 * <p>So the mapping is written down once, here, in the package both the server publisher and the
 * client renderer already share, and {@code ChannelParityTests} checks the property that makes the two
 * channels agree: <b>whatever leg a slot puts on a bone, the tag must name that same leg on the same
 * bone</b>. That is a round trip through one involution, so it can be checked exhaustively.
 *
 * <p>Keys are the gait's own: {@code fl/fr/bl/br} = {front,back}{left,right}, in <b>creature</b> space.
 * Bones are named {@code <left|right>_<front|back>_legN}, see {@code LegChain.bonePrefixFor}.
 */
public final class SnapshotLegOrder {

    /**
     * The slot order on the wire, which is also the bone order the client writes by.
     *
     * <p>Slot {@code i} is always bone key {@code BONE_KEYS[i]}, on both sides. Keeping the wire order
     * fixed and moving only the <i>leg</i> that fills it means the codec, the buffer and the payload
     * needed no change when the mirror rule was added to this channel.
     */
    public static final List<String> BONE_KEYS = List.of("fl", "fr", "bl", "br");

    /** Joint slots inside one leg's twelve scalars: hip, tibia, ankle, femur mid. */
    public static final int JOINT_HIP = 0;
    public static final int JOINT_TIBIA = 3;
    public static final int JOINT_ANKLE = 6;
    public static final int JOINT_MID = 9;
    /** Scalars per leg on the snapshot wire. */
    public static final int SCALARS_PER_LEG = 12;

    private SnapshotLegOrder() {
    }

    public static int slotOf(String boneKey) {
        int index = BONE_KEYS.indexOf(boneKey);
        if (index < 0) {
            throw new IllegalArgumentException("not a leg bone key: " + boneKey);
        }
        return index;
    }

    public static String boneKeyForSlot(int slot) {
        if (slot < 0 || slot >= BONE_KEYS.size()) {
            throw new IllegalArgumentException("snapshot slot out of range: " + slot);
        }
        return BONE_KEYS.get(slot);
    }

    /** {@code fl <-> fr}, {@code bl <-> br} - the baked model's sides are the other way round. */
    public static String swapSide(String legKey) {
        return switch (legKey) {
            case "fl" -> "fr";
            case "fr" -> "fl";
            case "bl" -> "br";
            case "br" -> "bl";
            default -> legKey;
        };
    }

    /**
     * The BONE key that carries this leg's pose - the tag path's rule.
     *
     * <p>{@code poseMirror} is what {@code /hd2gait mirror on|off} switches. With it off, every bone
     * gets the leg of the same name, which is what a client that is not drawing the mirrored baked model
     * would want.
     */
    public static String boneKeyForLeg(String legKey, boolean poseMirror) {
        return poseMirror ? swapSide(legKey) : legKey;
    }

    /**
     * The LEG whose pose fills this slot - the snapshot path's rule, and the exact inverse of
     * {@link #boneKeyForLeg} because {@link #swapSide} is an involution of order two.
     */
    public static String legKeyForSlot(int slot, boolean poseMirror) {
        return boneKeyForLeg(boneKeyForSlot(slot), poseMirror);
    }
}
