package com.myhd2.hd2physicslab.net;
import java.util.List;
public record DamageClips(String species, String idle, String stagger, String death, boolean holdsDeath) {
    private static final List<DamageClips> TESTED = List.of(
            clips("scavenger", "0xf10c5e7d21332b82", "stagger", "death", false),
            clips("hive_guard", "0xeb54f68a7fb21ecf", "stagger", "death", false),
            clips("behemoth_charger", "0x3e8ff0e81b24fc20", "0x1228f6057b313942",
                    "cha_charger.animations.idle.death", true),
            clips("bile_titan", "0x10fff9985c880370", "0x5cdb17d5715cd92a", "0x5e5d689aa7fe758d", true));
    private static DamageClips clips(String species, String idle, String stagger, String death, boolean hold) {
        String prefix = "animation." + species + ".";
        return new DamageClips(species, prefix + idle, prefix + stagger, prefix + death, hold);
    }
    public static DamageClips of(String species) {
        for (var entry : TESTED) if (entry.species.equals(species)) return entry;
        return null;
    }
    static boolean knownAction(String base, String action, boolean dying) {
        for (var entry : TESTED) {
            if (dying ? entry.death.equals(action) && base.isEmpty()
                    : entry.stagger.equals(action) && entry.idle.equals(base)) return true;
        }
        return false;
    }
    public boolean accepts(M55PoseFrame pose, boolean dying, double age, double length) {
        if (pose == null || !Double.isFinite(age) || !Double.isFinite(length) || !(length > 0)
                || !(pose.actionPhase() >= 0 && pose.actionPhase() <= length)) return false;
        if (dying) {
            if (pose.kind() != M55PoseFrame.Kind.DEATH || !death.equals(pose.actionClip())) return false;
            if ("bile_titan".equals(species) && pose.actionPhase() != length) return false;
        } else if (pose.kind() != M55PoseFrame.Kind.STAGGER || !stagger.equals(pose.actionClip())
                || !idle.equals(pose.baseClip())) return false;
        double delay = age - pose.actionPhase();
        if (delay < -1.0) return false;
        return delay <= 4.0 || (dying && holdsDeath && pose.actionPhase() == length);
    }
}
