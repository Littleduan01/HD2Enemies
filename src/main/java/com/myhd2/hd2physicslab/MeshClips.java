package com.myhd2.hd2physicslab;
public final class MeshClips {
    private MeshClips() {}
    public static boolean smallSpecies(String species) {
        return "scavenger".equals(species) || "hive_guard".equals(species);
    }
    public static boolean verifiedSmallLoop(String species, String clip) {
        return switch (species) {
            case "scavenger" -> "animation.scavenger.0xf10c5e7d21332b82".equals(clip)
                    || "animation.scavenger.0x7da2fa6a3facd047".equals(clip);
            case "hive_guard" -> "animation.hive_guard.0xeb54f68a7fb21ecf".equals(clip)
                    || "animation.hive_guard.0x3a4c47e510f2e37e".equals(clip);
            default -> false;
        };
    }
    public static boolean supports(String species) {
        return smallSpecies(species) || "bile_titan".equals(species) || "behemoth_charger".equals(species);
    }
}
