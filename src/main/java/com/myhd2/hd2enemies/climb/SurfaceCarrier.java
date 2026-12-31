package com.myhd2.hd2enemies.climb;

/** The synchronized payload is kept on the mob itself, never on a shared model. */
public interface SurfaceCarrier {
    int surfaceFrame();
    int priorSurfaceFrame();
    void setSurfaceFrame(int encoded);
}
