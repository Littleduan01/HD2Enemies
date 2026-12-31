package com.myhd2.hd2physicslab;
import com.myhd2.hd2enemies.data.TerminidDefinition;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2physicslab.net.RenderTimePayload;
import com.myhd2.hd2enemies.entity.terminid.HiveGuardEntity;
import com.myhd2.hd2enemies.entity.terminid.BileTitanEntity;
import com.myhd2.hd2physicslab.net.StaticMeshShotPayload.Frame;
import net.minecraft.world.entity.Pose;
import java.util.Set;
public final class StaticEligibility {
    static boolean hasPoseOverride(TerminidEntity entity) {
        return poseBlocker(entity) != null;
    }
    static String poseBlocker(TerminidEntity entity) {
        if (!entity.isAlive() || entity.isDying()) return "dying";
        if (entity.isStaggered()) return "stagger";
        if (entity.isEmerging()) return "emerging";
        if (entity.collapsed()) return "collapsed";
        if (!entity.getEntityData().get(LabPose.POSE).isEmpty()) return "lab-pose";
        if (entity instanceof HiveGuardEntity guard && guard.isShielding()) return "shield";
        if (entity instanceof BileTitanEntity titan && titan.isSpittingBile()) return "bile";
        return entity.brokenMask() == 0 ? null : "broken";
    }
    static String stationaryPoseBlocker(TerminidEntity entity) {
        String block = poseBlocker(entity);
        if ("broken".equals(block) && verifiedClaw(entity.definition(), entity.brokenMask())) return null;
        return block;
    }
    private static final Set<String> CLAWS = Set.of("claw_left", "claw_right");
    public static boolean verifiedClaw(TerminidDefinition definition, long mask) {
        if (Long.bitCount(mask) != 1 || !MeshClips.smallSpecies(definition.speciesId().getPath())) {
            return false;
        }
        for (String id : CLAWS) {
            var part = definition.part(id);
            if (part != null && part.bit() == mask) return true;
        }
        return false;
    }
}
