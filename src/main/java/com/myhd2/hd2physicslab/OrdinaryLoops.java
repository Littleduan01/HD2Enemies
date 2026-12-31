package com.myhd2.hd2physicslab;
public final class OrdinaryLoops {
    private OrdinaryLoops() {}
    public static boolean supports(String species, String clip) {
        if (clip == null) return false;
        if (MeshClips.smallSpecies(species)) return MeshClips.verifiedSmallLoop(species, clip);
        return switch (species) {
            case "bile_titan" -> switch (clip) {
                case "animation.bile_titan.0x10fff9985c880370",
                     "animation.bile_titan.cha_strider.animations.walk",
                     "animation.bile_titan.0x595fc8dbb141b3e2",
                     "animation.bile_titan.0x7fd7571b08944d1d" -> true;
                default -> false;
            };
            case "behemoth_charger" -> switch (clip) {
                case "animation.behemoth_charger.0x3e8ff0e81b24fc20",
                     "animation.behemoth_charger.0x44837b21d770c26f",
                     "animation.behemoth_charger.0xe10087a15b19081c",
                     "animation.behemoth_charger.0x3b5eb868cbb41ed2",
                     "animation.behemoth_charger.0x3adeb9ba61b9df32",
                     "animation.behemoth_charger.0x15c17f66aa648460" -> true;
                default -> false;
            };
            default -> false;
        };
    }
    public static double phase(String species, String clip, long start, long tick, double partial, double length) {
        if (OrdinaryLimbs.isCrawl(clip)) {
            return OrdinaryLimbs.crawlPhase(species, clip, start, tick, partial, length);
        }
        return supports(species, clip)
                ? ClipPhase.sampleProbe(species, clip, start, tick, partial, length, 5.0) : Double.NaN;
    }
}
