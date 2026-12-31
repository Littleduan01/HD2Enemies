package com.myhd2.hd2physicslab.net;
public final class OrdinaryClock {
    private static final double TICK_NS = 50_000_000.0;
    private static final long LIFETIME = 1_500_000_000L;
    private long lastTick = -1;
    private long received;
    private double anchor;
    private long draw;
    private boolean drawing;
    public void clear() {
        lastTick = -1;
        drawing = false;
    }
    public void receive(long tick, long now) {
        if (tick < 0) return;
        long elapsed = now - received;
        if (lastTick >= 0 && tick <= lastTick && elapsed >= 0 && elapsed <= LIFETIME) return;
        double prediction = anchor + elapsed / TICK_NS;
        if (lastTick < 0 || elapsed < 0 || elapsed > LIFETIME || Math.abs(prediction - tick) > 1.0) {
            anchor = tick;
        } else {
            anchor = prediction + (tick - prediction) * 0.25;
        }
        lastTick = tick;
        received = now;
    }
    public void beginFrame(long now) {
        draw = now;
        drawing = true;
    }
    public double visualTime(long tick, float partial) {
        double raw = tick + (double) partial;
        if (tick < 0 || !(partial >= 0 && partial <= 1)) return Double.NaN;
        long elapsed = draw - received;
        if (!drawing || lastTick < 0 || elapsed < 0 || elapsed > LIFETIME) return raw;
        double estimate = anchor + elapsed / TICK_NS;
        return Math.abs(estimate - raw) <= 1.0 ? estimate : raw;
    }
}
