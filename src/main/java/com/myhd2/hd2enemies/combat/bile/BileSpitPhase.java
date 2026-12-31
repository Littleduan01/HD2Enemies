package com.myhd2.hd2enemies.combat.bile;

/**
 * Five-stage lifecycle of the Bile Titan's acid spit attack:
 * BUILDUP (蓄积) -> BURST (爆发) -> SUSTAINED (持续喷射) -> DECAY (衰减) -> RESIDUAL_DRIP (残液滴落).
 * Shared identically by server simulation/network sync and client mesh/shader presentation.
 */
public enum BileSpitPhase {
    NONE(0),
    BUILDUP(1),
    BURST(2),
    SUSTAINED(3),
    DECAY(4),
    RESIDUAL_DRIP(5);

    public static final int BUILDUP_TICKS = 30;       // 1.50 s (matches bile_prepare clip)
    public static final int BURST_TICKS = 8;          // 0.40 s explosive eruption
    public static final int SUSTAINED_TICKS = 58;     // 2.90 s continuous pressurized jet
    public static final int DECAY_TICKS = 14;         // 0.70 s pressure tail-off (total active = 80 ticks = 4.0 s)
    public static final int ACTIVE_TOTAL_TICKS = BURST_TICKS + SUSTAINED_TICKS + DECAY_TICKS;
    public static final int RESIDUAL_DRIP_TICKS = 24; // 1.20 s mouth residual acid dripping

    public final byte id;

    BileSpitPhase(int id) {
        this.id = (byte) id;
    }

    public static BileSpitPhase byId(int id) {
        for (BileSpitPhase p : values()) {
            if (p.id == id) return p;
        }
        return NONE;
    }

    /** True while the Titan's mouth is actively emitting the pressurized liquid jet. */
    public boolean isEmittingStream() {
        return this == BURST || this == SUSTAINED || this == DECAY;
    }

    /** True during buildup or active spray (while the mouth holds visible glowing acid pressure). */
    public boolean hasMouthGlow() {
        return this != NONE;
    }

    /** Maps active spit elapsed ticks [0 .. ACTIVE_TOTAL_TICKS-1] to BURST / SUSTAINED / DECAY. */
    public static BileSpitPhase activeSubPhase(int activeTick) {
        if (activeTick < BURST_TICKS) return BURST;
        if (activeTick < BURST_TICKS + SUSTAINED_TICKS) return SUSTAINED;
        return DECAY;
    }

    /** Normalized visual/pressure intensity [0..1.25] for the given phase and tick within that phase. */
    public float pressureAt(int phaseTick) {
        return switch (this) {
            case BUILDUP -> {
                float u = Math.clamp(phaseTick / (float) BUILDUP_TICKS, 0.0F, 1.0F);
                yield 0.25F + 0.75F * u * u;
            }
            case BURST -> {
                float u = Math.clamp(phaseTick / (float) BURST_TICKS, 0.0F, 1.0F);
                yield 1.25F - 0.20F * u;
            }
            case SUSTAINED -> 1.0F;
            case DECAY -> {
                float u = Math.clamp(phaseTick / (float) DECAY_TICKS, 0.0F, 1.0F);
                yield Math.max(0.18F, 1.0F - 0.78F * u * u);
            }
            case RESIDUAL_DRIP -> {
                float u = Math.clamp(phaseTick / (float) RESIDUAL_DRIP_TICKS, 0.0F, 1.0F);
                yield Math.max(0.0F, 0.35F * (1.0F - u));
            }
            case NONE -> 0.0F;
        };
    }

    /** Launch velocity multiplier across BURST -> SUSTAINED -> DECAY. */
    public float speedScaleAt(int phaseTick) {
        return switch (this) {
            case BURST -> {
                float u = Math.clamp(phaseTick / (float) BURST_TICKS, 0.0F, 1.0F);
                yield 1.10F - 0.10F * u;
            }
            case SUSTAINED -> 1.0F;
            case DECAY -> {
                float u = Math.clamp(phaseTick / (float) DECAY_TICKS, 0.0F, 1.0F);
                yield 1.0F - 0.45F * u;
            }
            default -> 0.25F;
        };
    }

    /** Stream nozzle cross-section multiplier across BURST -> SUSTAINED -> DECAY. */
    public float radiusScaleAt(int phaseTick) {
        return switch (this) {
            case BURST -> {
                float u = Math.clamp(phaseTick / (float) BURST_TICKS, 0.0F, 1.0F);
                yield 1.26F - 0.22F * u;
            }
            case SUSTAINED -> 1.0F;
            case DECAY -> {
                float u = Math.clamp(phaseTick / (float) DECAY_TICKS, 0.0F, 1.0F);
                yield Math.max(0.42F, 1.0F - 0.56F * u);
            }
            default -> 0.45F;
        };
    }
}
