package com.myhd2.hd2physicslab;
import java.util.Arrays;
import java.util.Locale;
final class MeshTimings {
    private static final int LIMIT = 4096;
    private static MeshTimings active;
    private final long[] preparation = new long[LIMIT];
    private final long[] broad = new long[LIMIT];
    private final long[] query = new long[LIMIT];
    private final long[] total = new long[LIMIT];
    private int samples;
    private int outside;
    private int exact;
    private int graze;
    private boolean stopped;
    private long start;
    private long prepared;
    private long candidateTime;
    private boolean culled;
    private MeshTimings() {}
    static void start() {
        active = new MeshTimings();
    }
    static void clear() {
        active = null;
    }
    static boolean recording() {
        return active != null && !active.stopped;
    }
    static MeshTimings begin() {
        MeshTimings capture = active;
        if (capture == null || capture.stopped) return null;
        capture.candidateTime = 0;
        capture.culled = false;
        capture.start = System.nanoTime();
        return capture;
    }
    void prepared() {
        prepared = System.nanoTime();
    }
    void candidates(long since, boolean outsideBox) {
        candidateTime += System.nanoTime() - since;
        culled |= outsideBox;
    }
    void finish(ExactMesh.Hit hit) {
        long end = System.nanoTime();
        preparation[samples] = prepared - start;
        broad[samples] = candidateTime;
        query[samples] = end - prepared;
        total[samples] = end - start;
        if (culled) outside++;
        if (hit != null) {
            if (hit.graze() < 1.0e-9) exact++;
            else graze++;
        }
        stopped = ++samples == LIMIT;
    }
    static String report(boolean stop) {
        MeshTimings c = active;
        if (c == null) return "timing off";
        if (stop) c.stopped = true;
        return "timing " + (c.stopped ? "stopped" : "on") + " samples=" + c.samples + "/" + LIMIT
                + " outside=" + c.outside + " exact=" + c.exact + " graze=" + c.graze
                + " insideMiss=" + (c.samples - c.outside - c.exact - c.graze)
                + (c.samples == 0 ? "" : "\n  us (p50/p99/max) prepare=" + c.summary(c.preparation)
                + " broad=" + c.summary(c.broad) + " trace=" + c.summary(c.query)
                + " prepare+trace=" + c.summary(c.total));
    }
    private String summary(long[] values) {
        long[] sorted = Arrays.copyOf(values, samples);
        Arrays.sort(sorted);
        return String.format(Locale.ROOT, "%.3f/%.3f/%.3f", sorted[(samples - 1) / 2] / 1000.0,
                sorted[(int) Math.ceil(samples * 0.99) - 1] / 1000.0, sorted[samples - 1] / 1000.0);
    }
}
