package hd2lab.creature;

import java.util.concurrent.atomic.AtomicLong;

/**
 * The snapshot channel's frame ordering, independent of any one gait session.
 *
 * <p><b>Why this is not the session's tick count.</b> It was, until 2026-10-24, and that made the
 * channel die on the second walk of every session: the client's buffer rejects anything not newer than
 * the last frame it accepted ({@link SnapshotBuffer#add}), while {@code Session.ticks} restarts at zero
 * on every {@code /hd2gait start}. So after one {@code stop} + {@code start} the client refused every
 * frame for the rest of the connection - measured live: {@code stale} grew by exactly the send rate
 * (20 per second), {@code aligned} stayed {@code n/a}, and the drawn pose froze while the entity-data
 * path kept updating. It reads as "the snapshot path stops working after a while", which is the worst
 * kind of symptom: nothing crashes, and the first walk always looks fine.
 *
 * <p>One counter for the process, not one per walk. {@code int} because the wire carries an int; it
 * wraps after 2^31 frames, i.e. about three and a half years of continuous broadcasting at 20 Hz.
 */
public final class SnapshotSequencer {

    private static final AtomicLong NEXT = new AtomicLong();

    private SnapshotSequencer() {
    }

    /** The next frame's ordering number: strictly increasing, across sessions and creatures. */
    public static int next() {
        return (int) NEXT.incrementAndGet();
    }
}
