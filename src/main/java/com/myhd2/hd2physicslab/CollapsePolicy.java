package com.myhd2.hd2physicslab;

import hd2lab.rig.PostureImpulse;

/** Startup switch for persistent enemy knockdowns. Independent of wounds and player ragdolls. */
final class CollapsePolicy {
    static final boolean ENABLED = Boolean.getBoolean("hd2enemies.collapse");

    private CollapsePolicy() {}

    static PostureImpulse.Response impact(PostureImpulse.Law law, double dv,
                                          double right, double forward, double lever) {
        var hit = PostureImpulse.fromImpulse(law, dv, right, forward, lever);
        if (ENABLED || !hit.down()) return hit;

        // Reuse the existing maximum standing lean and its return curve. The threshold is
        // already expressed after leverage, so evaluate it at unit leverage exactly once.
        var lean = PostureImpulse.fromImpulse(law, Math.nextDown(hit.scaleDv()), right, forward, 1.0);
        return new PostureImpulse.Response(false, lean.peakLeanDeg(), lean.rollDeg(), lean.pitchDeg(),
                hit.dv(), hit.scaleDv(), lean.leanTicks(), law);
    }
}
