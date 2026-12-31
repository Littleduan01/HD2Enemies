package com.myhd2.hd2enemies.entity.terminid;

/** Classifies the measured surface under the centre and both edges of a Titan's path. */
enum TitanTerrainGrade {
    WALK, DROP, BLOCKED;

    private static final double WALKABLE_STEP = 1.25;
    private static final double MAX_DROP = 6.0;

    static TitanTerrainGrade classify(double[][] lanes) {
        boolean steep = false;
        boolean supportedLanding = true;
        double lowestLanding = Double.POSITIVE_INFINITY;
        double highestLanding = Double.NEGATIVE_INFINITY;
        for (double[] lane : lanes) {
            double highRise = 0.0;
            for (int i = 0; i < lane.length; i++) {
                if (!Double.isFinite(lane[i])) {
                    return BLOCKED;
                }
                if (i > 0) {
                    double rise = lane[i] - lane[i - 1];
                    steep |= rise < -WALKABLE_STEP;
                    highRise = Math.max(highRise, rise);
                }
            }
            double landing = lane[lane.length - 1];
            double drop = lane[0] - landing;
            supportedLanding &= drop > WALKABLE_STEP && drop <= MAX_DROP && highRise <= WALKABLE_STEP;
            lowestLanding = Math.min(lowestLanding, landing);
            highestLanding = Math.max(highestLanding, landing);
        }
        if (!steep) {
            return WALK;
        }
        return supportedLanding && highestLanding - lowestLanding <= WALKABLE_STEP ? DROP : BLOCKED;
    }
}
