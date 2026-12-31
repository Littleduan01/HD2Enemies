package com.myhd2.hd2physicslab;

import hd2lab.creature.SnapshotLegOrder;
import hd2lab.gait.LegChain;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;

/** One immutable resource shared by the network gait and the pose history. */
final class NetworkChain {
    private static LegChain chain;
    private NetworkChain() {}
    static void load() {
        try (var in = NetworkChain.class.getResourceAsStream("/hd2physicslab/leg_chain.tsv")) {
            if (in == null) throw new IOException("missing leg_chain.tsv");
            var loaded = LegChain.load(in, Path.of("hd2physicslab/leg_chain.tsv"));
            var keys = new HashSet<String>();
            for (var leg : loaded.legs()) keys.add(leg.key());
            if (loaded.size() != 4 || !keys.equals(new HashSet<>(SnapshotLegOrder.BONE_KEYS)))
                throw new IOException("unexpected Titan leg chain");
            chain = loaded;
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to initialize Titan gait", ex);
        }
    }
    static LegChain chain() { return chain; }
}