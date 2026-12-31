package com.myhd2.hd2physicslab.mixin;

import com.myhd2.hd2enemies.entity.terminid.BileTitanEntity;
import com.myhd2.hd2physicslab.Collapse;
import com.myhd2.hd2physicslab.LabPose;
import com.myhd2.hd2physicslab.MeshHit;
import com.myhd2.hd2physicslab.TitanHandoff;
import com.myhd2.hd2physicslab.collision.DeckFrame;
import com.myhd2.hd2physicslab.collision.TitanDeck;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Entity tracking owns delivery, including late joins, dimension transfers and untracking. */
@Mixin(value = BileTitanEntity.class, remap = false)
public abstract class TitanDeckMixin implements TitanDeck.Source {
    @Unique private static final EntityDataAccessor<CompoundTag> HD2_DECK =
            SynchedEntityData.defineId(BileTitanEntity.class, EntityDataSerializers.COMPOUND_TAG);
    @Unique private double hd2deck$lx, hd2deck$ly, hd2deck$lz, hd2deck$la, hd2deck$ls;
    @Unique private boolean hd2deck$has;

    @Inject(method = "defineSynchedData", at = @At("TAIL"), remap = false)
    private void hd2deck$define(SynchedEntityData.Builder builder, CallbackInfo ci) {
        builder.define(HD2_DECK, new CompoundTag());
    }

    @Inject(method = "tick", at = @At("TAIL"), remap = false)
    private void hd2deck$publish(CallbackInfo ci) {
        hd2deck$update();
    }

    @Override
    public void hd2deck$update() {
        BileTitanEntity titan = (BileTitanEntity) (Object) this;
        if (titan.level().isClientSide()) return;
        var data = titan.getEntityData();
        double scale = MeshHit.renderScaleOf(titan);
        if (!titan.isAlive() || titan.isDying() || titan.isEmerging() || titan.isPassenger()
                || Collapse.isCollapsed(titan.getUUID()) || !(scale > 0 && scale <= 2)) {
            if (hd2deck$has || !data.get(HD2_DECK).isEmpty()) {
                hd2deck$has = false;
                data.set(HD2_DECK, new CompoundTag());
            }
            return;
        }

        // Recomputed on pose changes too. Suppress clip vibration, pitch and roll (ADR-004).
        var pose = data.get(LabPose.POSE);
        double blend = pose.contains("handoff")
                ? TitanHandoff.weight(pose, titan.level().getGameTime(), 0)
                : pose.getBoolean("autoGait") ? 1 : 0;
        double yaw = Math.toRadians(titan.yBodyRot + 180.0);
        double c = Math.cos(yaw), s = Math.sin(yaw);
        double ox = pose.getFloat("ox") * blend, oz = pose.getFloat("oz") * blend;
        double nx = titan.getX() + (c * ox - s * oz) * scale;
        double ny = titan.getY() + (DeckFrame.HEIGHT + pose.getFloat("oy") * blend) * scale;
        double nz = titan.getZ() + (s * ox + c * oz) * scale;
        // Dirty-check deck transform before writing SynchedEntityData NBT.
        if (hd2deck$has
                && Math.abs(nx - hd2deck$lx) < 1.0E-3D
                && Math.abs(ny - hd2deck$ly) < 1.0E-3D
                && Math.abs(nz - hd2deck$lz) < 1.0E-3D
                && Math.abs(yaw - hd2deck$la) < 1.0E-3D
                && Math.abs(scale - hd2deck$ls) < 1.0E-4D) {
            return;
        }
        hd2deck$lx = nx;
        hd2deck$ly = ny;
        hd2deck$lz = nz;
        hd2deck$la = yaw;
        hd2deck$ls = scale;
        hd2deck$has = true;
        CompoundTag tag = new CompoundTag();
        tag.putDouble("x", nx);
        tag.putDouble("y", ny);
        tag.putDouble("z", nz);
        tag.putDouble("a", yaw);
        tag.putDouble("s", scale);
        data.set(HD2_DECK, tag);
    }

    @Override
    public DeckFrame hd2deck$frame() {
        BileTitanEntity titan = (BileTitanEntity) (Object) this;
        if (!titan.isAlive() || titan.isRemoved() || titan.isDying()) return null;
        CompoundTag tag = titan.getEntityData().get(HD2_DECK);
        return tag.isEmpty() ? null : new DeckFrame(tag.getDouble("x"), tag.getDouble("y"),
                tag.getDouble("z"), tag.getDouble("a"), tag.getDouble("s"));
    }
}
