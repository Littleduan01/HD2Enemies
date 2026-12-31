package hd2lab.creature;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

/**
 * The creature snapshot's wire layout, with no Minecraft in it.
 *
 * <p><b>Why the layout lives here and not in the payload class.</b> The payload must implement
 * Minecraft's {@code CustomPacketPayload} and use its buffer type, so nothing in it can be exercised
 * without a game running. Bandwidth is decided by the layout, and a layout that has never been
 * round-tripped is a layout nobody knows the size of. So the bytes are written here, tested offline,
 * and the payload delegates - the same rule this module already follows for the collision engine: the
 * code that runs in the game is the code the harness measured, not a copy.
 *
 * <p><b>Why quantised angles instead of matrices.</b> Twelve joint matrices at 64 bytes each are 768
 * bytes per creature per frame, and they also hand the client the pose authority. Twelve int16 angles
 * are 24 bytes; the client composes the rotations. Half a quantisation step is 0.0055 degrees.
 *
 * <p><b>Size.</b> See {@link #encodedSizeBytes()}: fixed 81 + 48 joints x 2 = <b>177 bytes</b>.
 * The joint block grew 12 -> 36 -> <b>48</b>: 36 when it replaced the entity-data path's
 * hip/tibia/ankle triples, and 48 on 2026-10-22 when the extendable femur added the leg2 (mid)
 * joint - a snapshot that drives the renderer has to carry what the renderer needs or the swap
 * silently loses one axis per leg and the drawn legs stay folded while the server unfolds them.
 */
public record CreatureSnapshot(int entityId, int sequence, long serverTick,
                               float rootX, float rootY, float rootZ,
                               float quatX, float quatY, float quatZ, float quatW,
                               float linVx, float linVy, float linVz,
                               float angVx, float angVy, float angVz,
                               byte gaitPhase, int plantedFeet, int brokenJoints, int stateFlags,
                               int[] jointAngles) {

    /** 4 legs x (hip, tibia, ankle, mid) x 3 axes. */
    public static final int JOINT_COUNT = 48;
    /** Joint angle unit: one full turn divided by 32768, i.e. a signed int16 of turns. */
    public static final double QUANT_PER_TURN = 32768.0;

    public CreatureSnapshot {
        if (jointAngles == null || jointAngles.length != JOINT_COUNT) {
            throw new IllegalArgumentException("a snapshot carries exactly " + JOINT_COUNT
                    + " joint angles");
        }
    }

    /** Exactly what {@link #writeTo} produces, computed from the field widths rather than measured. */
    public static int encodedSizeBytes() {
        int fixed = 4 + 4 + 8 + 3 * 4 + 4 * 4 + 3 * 4 + 3 * 4 + 1 + 4 + 4 + 4;
        return fixed + JOINT_COUNT * 2;
    }

    /**
     * Radians to the int16 wire unit.
     *
     * <p>Wraps rather than clamps on purpose: a clamped angle is a pose that is visibly wrong at the
     * limit, while a wrapped one is the same rotation modulo a full turn - and a joint angle beyond a
     * turn is a bug in the caller, not something to protect the wire from.
     */
    public static int quantize(double radians) {
        double turns = radians / (Math.PI * 2.0);
        long units = Math.round(turns * QUANT_PER_TURN);
        long wrapped = ((units % 32768L) + 32768L) % 32768L;
        return (int) (wrapped >= 16384L ? wrapped - 32768L : wrapped);
    }

    public static double dequantize(int units) {
        return units / QUANT_PER_TURN * (Math.PI * 2.0);
    }

    public void writeTo(DataOutput out) throws IOException {
        out.writeInt(entityId);
        out.writeInt(sequence);
        out.writeLong(serverTick);
        out.writeFloat(rootX);
        out.writeFloat(rootY);
        out.writeFloat(rootZ);
        out.writeFloat(quatX);
        out.writeFloat(quatY);
        out.writeFloat(quatZ);
        out.writeFloat(quatW);
        out.writeFloat(linVx);
        out.writeFloat(linVy);
        out.writeFloat(linVz);
        out.writeFloat(angVx);
        out.writeFloat(angVy);
        out.writeFloat(angVz);
        out.writeByte(gaitPhase);
        out.writeInt(plantedFeet);
        out.writeInt(brokenJoints);
        out.writeInt(stateFlags);
        for (int jointAngle : jointAngles) {
            out.writeShort(jointAngle);
        }
    }

    public static CreatureSnapshot readFrom(DataInput in) throws IOException {
        int entityId = in.readInt();
        int sequence = in.readInt();
        long tick = in.readLong();
        float rootX = in.readFloat();
        float rootY = in.readFloat();
        float rootZ = in.readFloat();
        float qx = in.readFloat();
        float qy = in.readFloat();
        float qz = in.readFloat();
        float qw = in.readFloat();
        float lvx = in.readFloat();
        float lvy = in.readFloat();
        float lvz = in.readFloat();
        float avx = in.readFloat();
        float avy = in.readFloat();
        float avz = in.readFloat();
        byte phase = in.readByte();
        int planted = in.readInt();
        int broken = in.readInt();
        int flags = in.readInt();
        int[] joints = new int[JOINT_COUNT];
        for (int i = 0; i < JOINT_COUNT; i++) {
            joints[i] = in.readShort();
        }
        return new CreatureSnapshot(entityId, sequence, tick, rootX, rootY, rootZ,
                qx, qy, qz, qw, lvx, lvy, lvz, avx, avy, avz, phase, planted, broken, flags, joints);
    }
}
