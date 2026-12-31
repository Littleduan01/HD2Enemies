package com.myhd2.hd2physicslab;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
public final class ClipPhase {
    static final Map<String, Double> OFFSETS = new HashMap<>();
    static final double DEFAULT_OFFSET_TICKS = 5.0;
    static final Map<String, Set<String>> LOOPS = new HashMap<>();
    static {
        calibrate("warrior", 3.9);
    }
    private ClipPhase() {
    }
    public static void registerLoopClips(String species, Iterable<String> clips) {
        Set<String> set = LOOPS.computeIfAbsent(species, k -> new HashSet<>());
        for (String c : clips) {
            if (c != null && !c.isEmpty()) {
                set.add(c);
            }
        }
    }
    public static void calibrate(String species, double offsetTicks) {
        if (!Double.isFinite(offsetTicks) || offsetTicks < 0.0) {
            throw new IllegalArgumentException("offset must be finite and >= 0");
        }
        OFFSETS.put(species, offsetTicks);
    }
    public static boolean supports(String species, String clip, boolean forced, double length) {
        return !forced && calibratedLoop(species, clip) && Double.isFinite(length) && length > 0.0;
    }
    static Set<String> loops(String species) {
        return Set.copyOf(LOOPS.getOrDefault(species, Set.of()));
    }
    static boolean calibratedLoop(String species, String clip) {
        return OFFSETS.containsKey(species) && LOOPS.getOrDefault(species, Set.of()).contains(clip);
    }
    private static boolean supportsLoop(String species, String clip, double length) {
        return Double.isFinite(length) && length > 0.0
                && LOOPS.getOrDefault(species, Set.of()).contains(clip);
    }
    public static double sampleProbe(String species, String clip, long startTick, long worldTick,
                                     double partialTick, double lengthTicks, double offset) {
        if (OFFSETS.containsKey(species) || !supportsLoop(species, clip, lengthTicks)) {
            return Double.NaN;
        }
        return sampleAtOffset(startTick, worldTick, partialTick, lengthTicks, offset);
    }
    public static double sampleForClip(String species, String clip, long startTick, long worldTick,
                                       double partialTick, double lengthTicks) {
        if ("warrior".equals(species) && OrdinaryLimbs.isCrawl(clip)) {
            int blend = com.myhd2.hd2enemies.entity.TerminidEntity.COLLAPSE_TRANSITION;
            if (worldTick - startTick < blend + 1) return Double.NaN;
            return sampleAtOffset(startTick, worldTick, partialTick, lengthTicks, blend);
        }
        return sample(species, startTick, worldTick, partialTick, lengthTicks);
    }
    public static double sample(String species, long startTick, long worldTick,
                                double partialTick, double lengthTicks) {
        return sampleAtOffset(startTick, worldTick, partialTick, lengthTicks,
                OFFSETS.getOrDefault(species, DEFAULT_OFFSET_TICKS));
    }
    static double sampleAtOffset(long startTick, long worldTick, double partialTick,
                                         double lengthTicks, double offset) {
        if (startTick < 0 || worldTick < startTick || !Double.isFinite(partialTick)
                || partialTick < 0.0 || partialTick > 1.0
                || !Double.isFinite(lengthTicks) || lengthTicks <= 0.0
                || !Double.isFinite(offset) || offset < 0.0) {
            return Double.NaN;
        }
        double age = (worldTick - startTick) + partialTick - offset;
        return age < 0.0 ? Double.NaN : age % lengthTicks;
    }
}
