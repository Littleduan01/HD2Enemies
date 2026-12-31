package com.myhd2.hd2physicslab;

import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.entity.terminid.BehemothChargerEntity;
import com.myhd2.hd2enemies.entity.terminid.BileTitanEntity;
import hd2lab.creature.SnapshotLegOrder;
import hd2lab.rig.CollapsePose;

/**
 * B04: Living knockdown auto-recovery. DEFAULT OFF in mainline (requires BOTH
 * -Dhd2enemies.collapse=true AND -Dhd2enemies.autoRise=true).
 */
final class LabRecovery {
    static boolean autoRise = CollapsePolicy.ENABLED && Boolean.getBoolean("hd2enemies.autoRise");
    static boolean falls = CollapsePolicy.ENABLED;
    private static final int RAMP = CollapsePose.RAMP_TICKS, WAIT = 80, RETRY = 20, MAX_ATTEMPTS = 12;
    private int nextTry = RAMP + WAIT, attempts, progress;
    private boolean rising;
    private float hp;
    boolean ownsPause;

    LabRecovery(TerminidEntity e) {
        hp = e.getHealth();
        ownsPause = !e.isNoAi() || (e instanceof LabPause p && p.hd2lab$temporarilyHeld())
                || e.getPersistentData().getBoolean("lab8Ai");
    }

    static boolean eligible(TerminidEntity e) {
        return CollapsePolicy.ENABLED && (e instanceof BileTitanEntity || e instanceof BehemothChargerEntity);
    }

    private static boolean otherHold(TerminidEntity e) {
        return e.isStaggered() || e.isEmerging() || e.isCallingReinforcement()
                || (e instanceof LabPause p && p.hd2lab$temporarilyHeld())
                || e instanceof BileTitanEntity titan && titan.isSpittingBile();
    }

    void finish(TerminidEntity e) {
        if (ownsPause && !otherHold(e) && e.isAlive() && !e.isDying()) e.setNoAi(false);
        e.getEntityData().set(LabPose.POSE, new net.minecraft.nbt.CompoundTag());
        TitanPoseHistory.forget(e.getUUID());
        DownedState.clear(e);
    }

    void interrupt(int ticks) {
        nextTry = Math.max(nextTry, ticks + WAIT);
        rising = false;
    }

    private static boolean canRise(TerminidEntity e) {
        if (!e.onGround() || otherHold(e) || e.isPassenger() || e.isInWater()
                || !e.level().noCollision(e, e.getBoundingBox().deflate(.02))) return false;
        boolean titan = e instanceof BileTitanEntity;
        int lost = 0;
        for (String key : SnapshotLegOrder.BONE_KEYS) {
            String id = "leg_" + key;
            if (e.isPartBroken(id + (titan ? "_3_flesh" : "_flesh"))) lost++;
            else if (titan) {
                int slices = 0;
                for (var part : e.definition().parts())
                    if (part.id().startsWith(id + "_") && e.isPartBroken(part)) slices++;
                if (slices >= 3) lost++;
            }
        }
        return lost <= 1 && (lost == 0 || !titan || !CombatGait.cut(e).isEmpty());
    }

    boolean changing() { return progress > 0 || rising; }

    boolean step(TerminidEntity e, int ticks, double drift) {
        if (!eligible(e) || ticks <= RAMP) return false;
        if (e.getHealth() < hp || rising && (!autoRise || !canRise(e))) interrupt(ticks);
        hp = e.getHealth();
        if (!changing() && autoRise && ticks >= nextTry && attempts < MAX_ATTEMPTS) {
            attempts++;
            nextTry = ticks + RETRY;
            rising = canRise(e);
            com.mojang.logging.LogUtils.getLogger().info("[exp8-rise] uuid={} tick={} attempt={} allowed={} noAiOwner={}",
                    e.getUUID(), ticks, attempts, rising, ownsPause);
        }
        if (!changing()) return false;
        progress += rising ? 1 : -1;
        Collapse.publish(e, RAMP - progress);
        if (progress < RAMP) return false;
        finish(e);
        com.mojang.logging.LogUtils.getLogger().info("[exp8-rise] recovered uuid={} tick={} mask={} drift={} noAi={}",
                e.getUUID(), ticks, e.brokenMask(), drift, e.isNoAi());
        return true;
    }
}
