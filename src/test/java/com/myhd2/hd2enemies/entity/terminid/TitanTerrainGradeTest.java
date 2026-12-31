package com.myhd2.hd2enemies.entity.terminid;

/** Pure Java shape-policy checks, runnable without a Minecraft server. */
public final class TitanTerrainGradeTest {
    public static void main(String[] args) {
        expect("flat", TitanTerrainGrade.WALK, sameLanes(0, 0, 0, 0, 0, 0));
        expect("half-block descent", TitanTerrainGrade.WALK, sameLanes(0, 0, -.5, -.5, -1, -1));
        expect("single-block stair", TitanTerrainGrade.WALK, sameLanes(0, 0, -1, -1, -2, -2));
        expect("bounded ledge", TitanTerrainGrade.DROP, sameLanes(0, 0, 0, -4, -4, -4));
        expect("maximum bounded ledge", TitanTerrainGrade.DROP, sameLanes(0, 0, 0, -6, -6, -6));
        expect("excessive drop", TitanTerrainGrade.BLOCKED, sameLanes(0, 0, -7, -7, -7, -7));
        expect("missing ground", TitanTerrainGrade.BLOCKED, sameLanes(0, 0, Double.NaN, -4, -4, -4));
        expect("blocked descent channel", TitanTerrainGrade.BLOCKED, sameLanes(0, 2, -4, -4, -4, -4));
        expect("one unsupported lane", TitanTerrainGrade.BLOCKED,
                new double[][]{{0, 0, -4, -4}, {0, 0, -4, -4}, {0, 0, 0, 0}});
        expect("uneven landing", TitanTerrainGrade.BLOCKED,
                new double[][]{{0, 0, -4, -4}, {0, 0, -4, -4}, {0, 0, -6, -6}});
        System.out.println("Titan terrain grade: 10 passed, 0 failed");
    }

    private static double[][] sameLanes(double... heights) {
        return new double[][]{heights, heights, heights};
    }

    private static void expect(String label, TitanTerrainGrade expected, double[][] heights) {
        TitanTerrainGrade actual = TitanTerrainGrade.classify(heights);
        if (actual != expected) {
            throw new AssertionError(label + ": expected " + expected + ", got " + actual);
        }
    }
}
