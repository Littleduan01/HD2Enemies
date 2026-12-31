package com.myhd2.hd2physicslab;

import com.myhd2.hd2enemies.entity.terminid.BileTitanEntity;

/** Keep one epoch across BUILDUP, BURST, SUSTAINED and DECAY. Drips don't own the pose. */
final class TitanActionClock {
    private TitanActionClock() {}

    static NativeAction spray(BileTitanEntity titan) {
        if (titan.sprayEpoch() < 0) return null;
        return titan.isSnapSpray() ? NativeAction.SNAP : NativeAction.WINDUP;
    }
}
