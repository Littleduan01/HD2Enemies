package com.myhd2.hd2physicslab.net;

import java.util.Objects;
import java.util.Set;

/** Clip phases evaluated by the renderer for one supported state. */
public record M55PoseFrame(Kind kind, String baseClip, double basePhase, String actionClip,
                           double actionPhase, long poseTick, boolean pitchEnabled) {
    public enum Kind { DEATH, STAGGER, COLLAPSE, LAB }

    static final int MAX_CLIP_LENGTH = 96;
    private static final double MAX_PHASE = 4096.0;

    private static final Set<String> DEATH_CLIPS = Set.of("animation.warrior.0x40714d8f1d88ba5c",
            "animation.warrior.0x107d3a97a0269b08", "animation.warrior.0x1d5aefaa00af9dcd",
            "animation.warrior.death");
    private static final Set<String> STAGGER_CLIPS = Set.of("animation.warrior.0x3d2a246d4b093534",
            "animation.warrior.stagger");

    public M55PoseFrame {
        Objects.requireNonNull(kind, "pose kind");
        Objects.requireNonNull(baseClip, "base clip");
        Objects.requireNonNull(actionClip, "action clip");
        if (!validPhase(basePhase) || !validPhase(actionPhase) || !validClip(baseClip) || !validClip(actionClip)) {
            throw new IllegalArgumentException("state pose clip or phase out of range");
        }
        boolean valid = switch (kind) {
            case LAB -> baseClip.isEmpty() && basePhase == 0 && !actionClip.isEmpty()
                    && actionPhase <= 40 && poseTick >= 0 && !pitchEnabled;
            case DEATH -> baseClip.isEmpty() && basePhase == 0.0 && (isDeathClip(actionClip)
                    || DamageClips.knownAction(baseClip, actionClip, true))
                    && poseTick == -1 && !pitchEnabled;
            case STAGGER -> !baseClip.isEmpty() && (isStaggerClip(actionClip)
                    || DamageClips.knownAction(baseClip, actionClip, false))
                    && poseTick == -1 && !pitchEnabled;
            case COLLAPSE -> com.myhd2.hd2physicslab.OrdinaryLoops.supports("bile_titan", baseClip) && actionClip.isEmpty()
                    && actionPhase == 0.0 && poseTick >= 0;
        };
        if (!valid) {
            throw new IllegalArgumentException("state pose fields do not match kind " + kind);
        }
    }

    public static boolean isDeathClip(String clip) { return clip != null && DEATH_CLIPS.contains(clip); }
    public static boolean isStaggerClip(String clip) { return clip != null && STAGGER_CLIPS.contains(clip); }
    public static boolean isCollapseClip(String clip) { return "animation.bile_titan.0x10fff9985c880370".equals(clip); }
    static boolean validPhase(double phase) { return Double.isFinite(phase) && phase >= 0.0 && phase <= MAX_PHASE; }
    static boolean validClip(String clip) {
        if (clip.length() > MAX_CLIP_LENGTH) return false;
        for (int i = 0; i < clip.length(); i++) {
            char c = clip.charAt(i);
            if (!(c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '_' || c == '.' || c == '-')) return false;
        }
        return true;
    }
}
