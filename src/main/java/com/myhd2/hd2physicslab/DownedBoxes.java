package com.myhd2.hd2physicslab;

import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.entity.TerminidPartEntity;
import com.myhd2.hd2enemies.entity.terminid.BehemothChargerEntity;
import com.myhd2.hd2enemies.entity.terminid.BileTitanEntity;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** B04: Fallback boxes while living knockdown is active. Completely inert when CollapsePolicy is OFF. */
public final class DownedBoxes {
    private static final AABB HIDDEN = new AABB(0, -4096, 0, 0, -4096, 0);
    private DownedBoxes() {}

    public static boolean active(TerminidEntity e) {
        return CollapsePolicy.ENABLED && e.isAlive() && !e.isDying()
                && e.getEntityData().get(LabPose.POSE).getBoolean("down8");
    }

    static CompoundTag charger(TerminidEntity e, double fraction) {
        var pose = new CompoundTag();
        pose.putBoolean("charger", true);
        pose.putBoolean("down8", true);
        pose.putLong("tick", e.level().getGameTime());
        pose.putFloat("rz", (float) (-Math.PI / 2 * fraction));
        var boxes = geometry(e, pose).partBoxes(0, 1, Vec3.ZERO);
        double bottom = boxes.values().stream().mapToDouble(b -> b.minY).min().orElse(0);
        pose.putFloat("py", (float) (-16 * bottom * Math.min(1, fraction * 5)));
        return pose;
    }

    private static ExactMesh.Prepared geometry(TerminidEntity e, CompoundTag pose) {
        double[][] xf = e instanceof BehemothChargerEntity
                ? ServerPose.transformsWithOverrides("behemoth_charger", "bind", 0,
                        LabReactions.channels("lab.charger", 0, pose))
                : M55Pose.collapseTransforms(pose, true, "bind", 0);
        return ExactMesh.preparePose(e.definition(), e.visualMask(), xf,
                M55Pose.cutRoot(pose.getString("cut")));
    }

    public static void update(TerminidEntity e) {
        if (!CollapsePolicy.ENABLED || !(e instanceof BileTitanEntity || e instanceof BehemothChargerEntity)
                || !active(e) || !e.isMultipartEntity()) return;
        var boxes = geometry(e, e.getEntityData().get(LabPose.POSE)).partBoxes(
                Math.toRadians(180 - e.yBodyRot), MeshHit.renderScaleOf(e), e.position());
        for (var part : e.getParts()) {
            if (!(part instanceof TerminidPartEntity child)) continue;
            String name = child.part().id();
            AABB box = boxes.get(name);
            if (name.endsWith("_flesh")) {
                String plate = name.substring(0, name.length() - 6);
                if (e.isPartBroken(plate)) box = boxes.getOrDefault(plate, box);
                else box = null;
            }
            child.setWorldBox(box == null || e.isPartBroken(child.part()) ? HIDDEN : box);
        }
    }
}
