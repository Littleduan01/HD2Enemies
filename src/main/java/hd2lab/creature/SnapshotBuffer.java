package hd2lab.creature;

import java.util.ArrayList;
import java.util.List;

/**
 * Client-side receive buffer for snapshots: hold the last few frames, render a little in the past,
 * interpolate between the two that bracket the render time.
 *
 * <p><b>Why interpolation instead of "use the latest".</b> Snapshots arrive 20 times a second and the
 * screen refreshes far more often. Drawing the newest frame makes the creature jump at 20 Hz; drawing
 * one frame behind and interpolating gives it motion that is smooth and, just as importantly, monotone -
 * a body that stops dead when a packet is late looks like a bug even when the server is right.
 *
 * <p><b>Why a delay instead of extrapolation.</b> Extrapolation looks better on a perfect network and
 * worse than nothing on a lossy one, where it invents motion that never happened and then snaps back.
 * Two frames of delay (100 ms at 20 Hz) is the standard trade and the research report's recommendation
 * (three buffered snapshots).
 *
 * <p><b>What is interpolated and what is not.</b> Position, velocity and joint angles are continuous,
 * so they interpolate. The planted-foot and broken-joint bitsets are discrete: interpolating a bit is
 * meaningless, so the older frame's value is used - it is already what the world looked like at the
 * time being rendered.
 *
 * <p>No Minecraft types: this is the part of the client that can be tested without a game, which is the
 * only part worth writing before a client is available to look at.
 */
public final class SnapshotBuffer {

    /** How far behind the newest frame the render time is kept, in ticks. */
    public static final double DEFAULT_DELAY_TICKS = 2.0;
    /** Hard cap: a stalled connection must not grow the buffer without bound. */
    public static final int CAPACITY = 8;

    private final List<CreatureSnapshot> frames = new ArrayList<>();
    private final double delayTicks;
    private int lastSequence = Integer.MIN_VALUE;
    private long rejectedOutOfOrder;
    private long rejectedDuplicate;

    public SnapshotBuffer() {
        this(DEFAULT_DELAY_TICKS);
    }

    public SnapshotBuffer(double delayTicks) {
        this.delayTicks = delayTicks;
    }

    /**
     * Adds a frame.
     *
     * <p>Out-of-order and duplicate frames are DROPPED and counted, not sorted in: a stale pose inserted
     * between two fresh ones makes the interpolation run backwards for a frame, which reads as a twitch.
     */
    public boolean add(CreatureSnapshot snapshot) {
        if (snapshot.sequence() == lastSequence) {
            rejectedDuplicate++;
            return false;
        }
        if (snapshot.sequence() < lastSequence) {
            rejectedOutOfOrder++;
            return false;
        }
        lastSequence = snapshot.sequence();
        frames.add(snapshot);
        while (frames.size() > CAPACITY) {
            frames.remove(0);
        }
        return true;
    }

    /** The pose to draw at {@code nowTick}, as server tick time. Null until two frames are buffered. */
    public CreatureSnapshot sample(long nowTick) {
        return sampleAt(nowTick - delayTicks);
    }

    /**
     * The pose at an EXACT server tick, with no render delay applied.
     *
     * <p>Exists for the R1c parity instrument, which has to ask "what does this channel say about the
     * very tick the entity-data tag describes" - and the tag carries its own server tick. Feeding
     * {@link #sample} that tick would silently subtract the two-tick render delay again and compare two
     * different instants, which is the exact mistake that made the first A/B measurement report 50.7
     * blocks.
     */
    public CreatureSnapshot sampleAt(double wantedTick) {
        if (frames.size() < 2) {
            return null;
        }
        CreatureSnapshot older = frames.get(0);
        CreatureSnapshot newer = frames.get(1);
        // Before the oldest frame there is nothing to interpolate FROM, so the honest answer is the
        // oldest frame. Returning the newer one of the first pair - the obvious-looking choice - makes
        // the pose jump by a whole frame interval the moment the render time crosses into the buffer,
        // measured as 0.95 blocks between two adjacent ticks before this line was corrected.
        if (wantedTick <= frames.get(0).serverTick()) {
            return frames.get(0);
        }
        for (int i = 1; i < frames.size(); i++) {
            older = frames.get(i - 1);
            newer = frames.get(i);
            if (wantedTick <= newer.serverTick()) {
                break;
            }
        }
        double span = newer.serverTick() - older.serverTick();
        if (span <= 0.0) {
            return newer;
        }
        double t = (wantedTick - older.serverTick()) / span;
        t = Math.max(0.0, Math.min(1.0, t));
        return blend(older, newer, t);
    }

    /** Linear blend; angles take the short way round so a joint does not spin through a full turn. */
    public static CreatureSnapshot blend(CreatureSnapshot a, CreatureSnapshot b, double t) {
        int[] joints = new int[CreatureSnapshot.JOINT_COUNT];
        for (int i = 0; i < joints.length; i++) {
            int from = a.jointAngles()[i];
            int delta = b.jointAngles()[i] - from;
            // int16 wrap: the short way round is at most half a turn.
            if (delta > 16384) {
                delta -= 32768;
            } else if (delta < -16384) {
                delta += 32768;
            }
            joints[i] = CreatureSnapshot.quantize(
                    CreatureSnapshot.dequantize(from) + CreatureSnapshot.dequantize(delta) * t);
        }
        float[] q = normalizeQuat(lerp(a.quatX(), b.quatX(), t), lerp(a.quatY(), b.quatY(), t),
                lerp(a.quatZ(), b.quatZ(), t), lerp(a.quatW(), b.quatW(), t));
        return new CreatureSnapshot(a.entityId(), b.sequence(), b.serverTick(),
                lerp(a.rootX(), b.rootX(), t), lerp(a.rootY(), b.rootY(), t),
                lerp(a.rootZ(), b.rootZ(), t),
                q[0], q[1], q[2], q[3],
                lerp(a.linVx(), b.linVx(), t), lerp(a.linVy(), b.linVy(), t),
                lerp(a.linVz(), b.linVz(), t),
                lerp(a.angVx(), b.angVx(), t), lerp(a.angVy(), b.angVy(), t),
                lerp(a.angVz(), b.angVz(), t),
                b.gaitPhase(), a.plantedFeet(), a.brokenJoints(), a.stateFlags(), joints);
    }

    private static float lerp(float a, float b, double t) {
        return (float) (a + (b - a) * t);
    }

    /**
     * Component-wise blend then renormalise.
     *
     * <p>Linearly blending quaternions is only correct for small angles, which is what consecutive
     * snapshots are - 18 degrees of yaw per tick at the extreme. The renormalisation is what keeps the
     * result a rotation; without it the client would feed GeckoLib a non-unit quaternion and get a
     * subtly scaled pose.
     */
    private static float[] normalizeQuat(float x, float y, float z, float w) {
        double length = Math.sqrt(x * x + y * y + z * z + w * w);
        if (length < 1.0E-9) {
            return new float[] {0.0f, 0.0f, 0.0f, 1.0f};
        }
        return new float[] {(float) (x / length), (float) (y / length), (float) (z / length),
                (float) (w / length)};
    }

    public int size() {
        return frames.size();
    }

    /**
     * Drops every frame and the ordering cursor, keeping the rejection counts.
     *
     * <p>Called when the frames start describing a DIFFERENT creature: the buffer is a singleton on the
     * client, so a new subject's pose would otherwise be interpolated against the previous one's. The
     * counters are kept because they are diagnostics of the channel, not of one creature.
     *
     * <p>Note what this is NOT for. A new <i>walk</i> of the same creature used to need exactly this -
     * the frame numbers restarted with the session and every frame was rejected as stale until the
     * client reconnected. The fix for that is {@link SnapshotSequencer}, on the side that assigns the
     * numbers: making the receiver tolerant of a resetting sender would only hide the next one.
     */
    public void clear() {
        frames.clear();
        lastSequence = Integer.MIN_VALUE;
    }

    public long rejectedOutOfOrder() {
        return rejectedOutOfOrder;
    }

    public long rejectedDuplicate() {
        return rejectedDuplicate;
    }

    /** Newest buffered frame, for callers that need the raw latest (debug overlay, tests). */
    public CreatureSnapshot newest() {
        return frames.isEmpty() ? null : frames.get(frames.size() - 1);
    }
}
