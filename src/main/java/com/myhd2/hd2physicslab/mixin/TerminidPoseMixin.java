package com.myhd2.hd2physicslab.mixin;

import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.entity.TerminidPartEntity;
import com.myhd2.hd2physicslab.DownedBoxes;
import com.myhd2.hd2physicslab.LabPause;
import com.myhd2.hd2physicslab.LabPose;
import com.myhd2.hd2physicslab.LabReactions;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import javax.annotation.Nullable;

@Mixin(value = TerminidEntity.class, remap = false)
public abstract class TerminidPoseMixin implements LabPause {
    @Shadow private boolean ownsTemporaryAiHold;

    @Override
    public boolean hd2lab$temporarilyHeld() {
        return ownsTemporaryAiHold;
    }

    @Inject(method = "updatePartPositions", at = @At("RETURN"), remap = false)
    private void hd2lab$poseBoxes(CallbackInfo ci) {
        DownedBoxes.update((TerminidEntity) (Object) this);
    }

    // B02: NeoForge already registers getParts() in its multipart index when tracking starts.
    // Adding the same part instances to Level leaves orphan world entities after parent removal.
    @Redirect(method = "buildParts", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/Level;addFreshEntity(Lnet/minecraft/world/entity/Entity;)Z"),
            require = 1, allow = 1, remap = false)
    private boolean hd2lab$partsFollowParent(Level level, Entity part) {
        if (part instanceof TerminidPartEntity child && child.getParent() == (Object) this) {
            return true;
        }
        return level.addFreshEntity(part);
    }

    @Unique
    private static final EntityDataAccessor<CompoundTag> HD2LAB_POSE = LabPose.POSE;

    @Inject(method = "defineSynchedData", at = @At("TAIL"), remap = false)
    private void hd2lab$definePose(SynchedEntityData.Builder builder, CallbackInfo ci) {
        builder.define(HD2LAB_POSE, new CompoundTag());
        builder.define(LabPose.REACTION, new CompoundTag());
        builder.define(LabPose.SAMPLE_TICK, -1L);
    }

    @Inject(method = "beginEmergence", at = @At("RETURN"), remap = false)
    private void hd2lab$emerge(int ticks, CallbackInfo ci) {
        LabReactions.emerge((TerminidEntity) (Object) this);
    }

    @Nullable
    public CompoundTag hd2lab$pose() {
        CompoundTag tag = ((TerminidEntity) (Object) this).getEntityData().get(HD2LAB_POSE);
        return tag == null || tag.isEmpty() ? null : tag;
    }
}
