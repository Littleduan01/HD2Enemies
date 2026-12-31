package com.myhd2.hd2physicslab;

import com.myhd2.hd2enemies.entity.TerminidEntity;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Entity;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;

public final class DownedState {
    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    public static final String DOWNED = "downed";
    public static final String CONTAINER = "NeoForgeData";

    private DownedState() {}

    public static void mark(TerminidEntity titan) {
        titan.getPersistentData().putBoolean(DOWNED, true);
    }

    public static void clear(TerminidEntity titan) {
        titan.getPersistentData().remove(DOWNED);
        titan.getPersistentData().remove("lab8Ai");
    }

    public static boolean isDowned(Entity entity) {
        return entity.getPersistentData().getBoolean(DOWNED);
    }

    public static void onJoin(EntityJoinLevelEvent event) {
        if (!(event.getEntity() instanceof TerminidEntity titan)) return;
        if (titan.level().isClientSide()) return;
        if (!isDowned(titan)) return;
        if (!CollapsePolicy.ENABLED) {
            // Legacy saves parked the mob with both downed and NoAI. Only undo that hold
            // for marked, living enemies. Do not touch wounds, unrelated tags or unmarked NoAI.
            clear(titan);
            if (titan.isNoAi() && titan.isAlive() && !titan.isDying() && !titan.isStaggered()
                    && !titan.isEmerging() && !titan.isCallingReinforcement()) {
                titan.setNoAi(false);
            }
            LOGGER.debug("[downed] cleared legacy knockdown for {}", titan.getUUID());
            return;
        }
        titan.getPersistentData().remove("cause");
        if (!Collapse.restore(titan)) return;
        LOGGER.info("[downed] {} came back from the save as down; the pose was recomputed, not loaded",
                titan.getUUID().toString().substring(0, 8));
    }

    public static CompoundTag snapshot(Entity entity) {
        return entity.getPersistentData().copy();
    }
}
