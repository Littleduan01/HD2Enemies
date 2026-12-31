package hd2lab.body;

/** Distance and balance plan for seven four-placement cycles followed by a planted stop. */
final class FiveBlockCourse {
    static final int PHASE_TICKS = 110;
    static final int SWING_START = PHASE_TICKS - 34;
    static final int PHASES = 28;
    private static final int CYCLES = PHASES / 4;
    static final int CYCLE_TICKS = 4 * PHASE_TICKS + 100;
    static final int FINISH_TICK = CYCLES * CYCLE_TICKS;
    static final int DURATION = FINISH_TICK + 100;
    private static final double DISTANCE = 5.0;

    private double cycleStride = 0.78;
    private double lastAdvance;
    private double efficiency = 1.0;
    private double finalWeightShift;

    int phase(int tick) {
        return 4 * (tick / CYCLE_TICKS) + (tick % CYCLE_TICKS) / PHASE_TICKS;
    }

    boolean stepping(int tick) {
        return tick < FINISH_TICK && tick % CYCLE_TICKS < 4 * PHASE_TICKS;
    }

    int leg(int phase, int missing) {
        // Both intact-flank feet step once. The surviving injured-flank foot makes two half steps.
        return missing ^ switch (phase % 4) {
            case 0 -> 3;
            case 2 -> 2;
            default -> 1;
        };
    }

    double stride(int phase, int local, boolean stepping, double advance) {
        if (stepping && phase % 4 == 0 && local == 0) {
            if (phase > 0) {
                double measuredGain = (advance - lastAdvance) / cycleStride;
                efficiency = 0.65 * Math.clamp(measuredGain, 0.5, 1.6) + 0.35 * efficiency;
            }
            lastAdvance = advance;
            cycleStride = Math.clamp((DISTANCE + 0.03 - advance) / (CYCLES - phase / 4)
                    / efficiency, 0.32, 0.95);
        }
        return phase % 2 == 0 ? cycleStride : 0.5 * cycleStride;
    }

    double reload(int local, int swingTicks) {
        return Math.clamp((local - SWING_START - (double) swingTicks) / 12.0, 0.0, 1.0);
    }

    double inset(int local, double reload) {
        double shift = Math.clamp((local - SWING_START + 25.0) / 15.0, 0.0, 1.0);
        return 1.0 / 3.0 + (0.22 - 1.0 / 3.0) * shift * (1.0 - reload);
    }

    double settleOverFeet(double advance) {
        // Centimetre-scale terminal trim is applied through the planted legs' drives.
        finalWeightShift = Math.clamp(finalWeightShift + 0.025 * (DISTANCE - advance), -0.30, 0.30);
        return finalWeightShift;
    }

    double yawCorrection(RigidBody torso) {
        double yaw = Math.atan2(2 * (torso.qw() * torso.qy() + torso.qx() * torso.qz()),
                1 - 2 * (torso.qy() * torso.qy() + torso.qx() * torso.qx()));
        return Math.clamp(0.30 * yaw, -0.25, 0.25);
    }
}
