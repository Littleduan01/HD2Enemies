package com.myhd2.hd2physicslab;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;

public final class LabPose {
    public static final EntityDataAccessor<CompoundTag> POSE =
            SynchedEntityData.defineId(com.myhd2.hd2enemies.entity.TerminidEntity.class,
                    EntityDataSerializers.COMPOUND_TAG);

    public static final EntityDataAccessor<CompoundTag> REACTION =
            SynchedEntityData.defineId(com.myhd2.hd2enemies.entity.TerminidEntity.class,
                    EntityDataSerializers.COMPOUND_TAG);

    public static final EntityDataAccessor<Long> SAMPLE_TICK =
            SynchedEntityData.defineId(com.myhd2.hd2enemies.entity.TerminidEntity.class,
                    EntityDataSerializers.LONG);

    private LabPose() {}

    public static final ResourceLocation ID =
            ResourceLocation.fromNamespaceAndPath("hd2physicslab", "pose");
}
