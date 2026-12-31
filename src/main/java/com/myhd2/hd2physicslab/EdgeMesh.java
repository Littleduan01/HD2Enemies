package com.myhd2.hd2physicslab;

import com.myhd2.hd2enemies.climb.EdgeGrip;
import com.myhd2.hd2enemies.climb.SurfacePose;

import java.util.HashMap;

/** Same per-sample channels as the renderer. Never mutate the cached base transform. */
final class EdgeMesh {
    private EdgeMesh() {}

    static double[][] transforms(String species, String clip, double phase, SurfacePose surface) {
        String[] names = ServerPose.boneNames(species);
        double[][] local = new double[names.length][6];
        double[][] base = ServerPose.transforms(species, clip, phase, local);
        if (surface.grip() == 0) return base;
        var overrides = new HashMap<String,M55Pose.Channels>();
        for (int i = 0; i < names.length; i++) {
            var c = local[i];
            var q = EdgeGrip.adjust(species, names[i], surface,
                    (float)c[0], (float)c[1], (float)c[2], (float)c[3], (float)c[4], (float)c[5]);
            if (q != null) overrides.put(names[i],
                    new M55Pose.Channels(q.rx(), q.ry(), q.rz(), q.px(), q.py(), q.pz()));
        }
        return overrides.isEmpty() ? base : ServerPose.transformsWithOverrides(species, clip, phase, overrides);
    }
}
