package com.myhd2.hd2enemies.combat.swarm;

import java.util.concurrent.atomic.LongAdder;

/** Process-wide, sampled server-side entity costs. No entity or world references. */
public final class SwarmMetrics {
    private static final LongAdder SAMPLES = new LongAdder();
    private static final LongAdder PARTS = new LongAdder();
    private static final LongAdder SYNC = new LongAdder();

    private SwarmMetrics() {}

    public static void entity(long partsNanos, long syncNanos) {
        PARTS.add(partsNanos);
        SYNC.add(syncNanos);
        SAMPLES.increment();
    }

    static String describe() {
        long count = SAMPLES.sum();
        return " entitySamples=" + count + " partsNs=" + PARTS.sum() / Math.max(1L, count)
                + " syncNs=" + SYNC.sum() / Math.max(1L, count);
    }
}
