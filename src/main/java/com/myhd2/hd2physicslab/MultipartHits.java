package com.myhd2.hd2physicslab;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.entity.TerminidPartEntity;
import com.tacz.guns.entity.EntityKineticBullet.EntityResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;
public final class MultipartHits {
    private final HashSet<UUID> contacted = new HashSet<>();
    public static UUID parentId(Entity entity) {
        if (entity instanceof TerminidPartEntity part) {
            TerminidEntity parent = part.getParent();
            return parent == null ? null : parent.getUUID();
        }
        if (entity instanceof TerminidEntity parent && parent.isMultipartEntity()) return parent.getUUID();
        return null;
    }
    public void record(UUID parent) {
        contacted.add(parent);
    }
    public boolean contains(UUID parent) {
        return contacted.contains(parent);
    }
    public static List<EntityResult> closest(List<EntityResult> results, Vec3 from) {
        if (results.size() < 2) return results;
        return nearest(results, hit -> parentId(hit.getEntity()), hit -> hit.getHitPos().distanceTo(from));
    }
    static <T> List<T> nearest(List<T> hits, Function<T, UUID> owner, ToDoubleFunction<T> distance) {
        HashMap<UUID, Integer> winners = null;
        boolean[] skip = null;
        for (int i = 0; i < hits.size(); i++) {
            T hit = hits.get(i);
            UUID id = owner.apply(hit);
            if (id == null) continue;
            if (winners == null) winners = new HashMap<>();
            Integer prior = winners.putIfAbsent(id, i);
            if (prior == null) continue;
            if (skip == null) skip = new boolean[hits.size()];
            if (distance.applyAsDouble(hit) < distance.applyAsDouble(hits.get(prior))) {
                skip[prior] = true;
                winners.put(id, i);
            } else {
                skip[i] = true;
            }
        }
        if (skip == null) return hits;
        List<T> kept = new ArrayList<>(hits.size());
        for (int i = 0; i < hits.size(); i++) {
            if (!skip[i]) kept.add(hits.get(i));
        }
        return kept;
    }
}
