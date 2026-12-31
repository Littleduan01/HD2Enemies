package com.myhd2.hd2enemies.combat.director;

import com.myhd2.hd2enemies.combat.director.TerminidCombatDirector.Detection;

/** Standalone, no server or registry bootstrap. Distances are observer-to-player. */
public final class PatrolDetectionSelfTest {
    public static void main(String[] args) {
        // The leader is outside the 20 block range, but a straggler is beside the player.
        check(26, Double.POSITIVE_INFINITY, false, Detection.SKIP);
        check(2, Double.POSITIVE_INFINITY, false, Detection.CLOSE);
        check(4, 8, false, Detection.CLOSE);
        check(4, 8, true, Detection.REQUIRE_SIGHT);
        check(4.01, 8, false, Detection.REQUIRE_SIGHT);
        check(20, 21, false, Detection.REQUIRE_SIGHT);
        check(20.01, 21, false, Detection.SKIP);
        check(12, 8, false, Detection.SKIP);
        System.out.println("PatrolDetectionSelfTest: 8 checks passed");
    }

    private static void check(double distance, double best, boolean searching, Detection expected) {
        var actual = Detection.check(distance * distance, best * best, 20, 4, searching);
        if (actual != expected) throw new AssertionError(distance + ": " + actual + " != " + expected);
    }
}
