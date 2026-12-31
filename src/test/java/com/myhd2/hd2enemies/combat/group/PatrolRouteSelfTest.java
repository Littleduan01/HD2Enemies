package com.myhd2.hd2enemies.combat.group;

import java.util.List;

/** Standalone geometry regression; include build/moddev/artifacts/neoforge-21.1.249.jar at runtime. */
public final class PatrolRouteSelfTest {
    public static void main(String[] args) {
        var sites = List.of(new PatrolGuidance.Target("post", 140, 0, 0, PatrolGuidance.Kind.OBJECTIVE, true));
        double leader = 0;
        for (int i = 0; i < 3; i++) {
            double[] p = PatrolGuidance.chooseWaypointXZ(leader, 0, sites, false, 1, 14, 0, 0, 0);
            double travel = p[0] - leader;
            require(travel == 26 && p[1] == 0, "advance from leader");
            require(PatrolManager.acceptGuidedStep(travel * travel, p[0] * p[0], 60) == (i < 2), "leash reserve");
            require(!PatrolManager.acceptGuidedStep(0, leader * leader, 60), "already arrived");
            leader = p[0];
        }
        require(!PatrolManager.acceptGuidedStep(9, 60 * 60, 60), "arrival plus sampling tolerance");
        require(PatrolManager.acceptGuidedStep(16, 60 * 60, 60), "exact leash margin");
        require(!PatrolManager.hears(25, 0), "alert disabled");
        require(!PatrolManager.hears(9, 40), "already at sound");
        require(PatrolManager.hears(35*35, 40), "battle beyond normal sight");
        require(PatrolManager.hears(40*40, 40), "alert boundary");
        require(!PatrolManager.hears(41*41, 40), "outside alert");
        System.out.println("PatrolRouteSelfTest: 16 checks passed");
    }

    private static void require(boolean result, String reason) {
        if (!result) throw new AssertionError(reason);
    }
}
