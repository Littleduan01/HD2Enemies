package com.myhd2.hd2enemies.combat.composition;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/** Publishes only complete candidates; failed preparation leaves the previous snapshot intact. */
public final class CompositionSnapshotStore {
    private final AtomicReference<CompositionSnapshot> current =
            new AtomicReference<>(CompositionSnapshot.empty());

    public CompositionSnapshot current() {
        return current.get();
    }

    public boolean reload(Supplier<CompositionSnapshot> prepare) {
        try {
            CompositionSnapshot candidate = prepare.get();
            if (candidate == null) {
                return false;
            }
            current.set(candidate);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }
}
