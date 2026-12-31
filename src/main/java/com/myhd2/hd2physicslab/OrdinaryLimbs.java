package com.myhd2.hd2physicslab;
import com.myhd2.hd2enemies.data.TerminidDefinition;
import com.myhd2.hd2enemies.entity.TerminidEntity;
public final class OrdinaryLimbs {
    private OrdinaryLimbs() {}
    private static final String SCAVENGER = "animation.scavenger.crawl";
    private static final String GUARD = "animation.hive_guard.crawl";
    public enum Pose {
        STANDING, CRAWL, CRAWL_FRONT, UNSUPPORTED;
        public boolean crawling() { return this == CRAWL || this == CRAWL_FRONT; }
        public String clip(String species) {
            if (!crawling()) return null;
            return switch (species) {
                case "scavenger" -> this == CRAWL_FRONT ? SCAVENGER + "_front" : SCAVENGER;
                case "hive_guard" -> this == CRAWL_FRONT ? GUARD + "_front" : GUARD;
                default -> null;
            };
        }
    }
    public static Pose pose(TerminidDefinition definition, long mask) {
        if (mask == 0) return Pose.STANDING;
        String species = definition.speciesId().getPath();
        if ("bile_titan".equals(species) || "behemoth_charger".equals(species)) {
            // Broken shell variants are addressed by the synchronized visibility program.
            return definition.visuals().supports(2) ? Pose.STANDING : Pose.UNSUPPORTED;
        }
        boolean small = MeshClips.smallSpecies(species);
        boolean titan = "bile_titan".equals(species);
        if (!small && !titan) return Pose.UNSUPPORTED;
        boolean leg = false, front = false;
        for (long remaining = mask; remaining != 0; remaining &= remaining - 1) {
            var part = definition.partByIndex(Long.numberOfTrailingZeros(remaining));
            if (part == null || part.brokenHideBones().isEmpty()) return Pose.UNSUPPORTED;
            switch (part.id()) {
                case "claw_left", "claw_right" -> {
                    if (!small || !part.hasTag("attack_limb")) return Pose.UNSUPPORTED;
                }
                case "claw_l", "claw_r" -> {
                    if (!titan || !part.hasTag("attack_limb")) return Pose.UNSUPPORTED;
                }
                case "leg_fl", "leg_fr", "leg_rl", "leg_rr" -> {
                    if (!small || !part.hasTag(TerminidEntity.MOVEMENT_TAG)) return Pose.UNSUPPORTED;
                    leg = true;
                    front |= part.hasTag(TerminidEntity.FRONT_LEG_TAG);
                }
                default -> { return Pose.UNSUPPORTED; }
            }
        }
        return front ? Pose.CRAWL_FRONT : leg ? Pose.CRAWL : Pose.STANDING;
    }
    static final String WARRIOR_FRONT = "animation.warrior.crawl_front";
    static final String WARRIOR_REAR = "animation.warrior.0xb8c01c6e33ac5c09";
    static final String WARRIOR_BASE = "animation.warrior.crawl";
    public static boolean isCrawl(String clip) {
        if (WARRIOR_FRONT.equals(clip) || WARRIOR_REAR.equals(clip) || WARRIOR_BASE.equals(clip)) return true;
        return SCAVENGER.equals(clip) || (SCAVENGER + "_front").equals(clip)
                || GUARD.equals(clip) || (GUARD + "_front").equals(clip);
    }
    public static boolean matches(TerminidEntity entity, String clip) {
        Pose pose = pose(entity.definition(), entity.brokenMask());
        if (pose == Pose.UNSUPPORTED || pose.crawling() != entity.collapsed()) return false;
        if (!pose.crawling()) return !isCrawl(clip);
        return clip != null && clip.equals(pose.clip(entity.speciesId().getPath()));
    }
    static double crawlPhase(String species, String clip, long start, long tick, double partial, double length) {
        if (!MeshClips.smallSpecies(species)
                || !(Pose.CRAWL.clip(species).equals(clip) || Pose.CRAWL_FRONT.clip(species).equals(clip))
                || length != 20.0 || start < 0 || tick - start < TerminidEntity.COLLAPSE_TRANSITION + 1)
            return Double.NaN;
        return ClipPhase.sampleAtOffset(start, tick, partial, length, TerminidEntity.COLLAPSE_TRANSITION);
    }
}
