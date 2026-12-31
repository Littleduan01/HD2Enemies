package com.myhd2.hd2enemies.combat;

/** One interval of a descending underside in the rendered model's coordinates, in blocks. */
record CrushBand(int zone, double left, double right, double near, double far,
                 double bottom, double previousBottom) {
    // The victim is a world-axis box. Test both local axes and both world axes (2D SAT).
    // The falling underside, not the upper face of the shell, must meet the target.
    boolean touches(double cos, double sin, double dx, double dz, double halfX, double halfZ,
                    double feet, double head) {
        if (head < bottom - .06 || feet > previousBottom + .02) return false;
        double u = (left + right) * .5, v = (near + far) * .5;
        double a = (right - left) * .5, b = (far - near) * .5;
        double c = Math.abs(cos), s = Math.abs(sin);
        return Math.abs(cos*dx - sin*dz - u) <= a + c*halfX + s*halfZ
                && Math.abs(sin*dx + cos*dz - v) <= b + s*halfX + c*halfZ
                && Math.abs(dx - (cos*u + sin*v)) <= halfX + c*a + s*b
                && Math.abs(dz - (cos*v - sin*u)) <= halfZ + s*a + c*b;
    }
}
