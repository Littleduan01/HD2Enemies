package com.myhd2.hd2physicslab.mixin;

import com.myhd2.hd2enemies.entity.terminid.BehemothChargerEntity;
import com.myhd2.hd2enemies.entity.terminid.BileTitanEntity;
import com.myhd2.hd2physicslab.collision.ChargerDeck;
import com.myhd2.hd2physicslab.collision.DeckFrame;
import com.myhd2.hd2physicslab.collision.TitanDeck;
import com.myhd2.hd2weapons.stratagem.BeaconSurface;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

import javax.annotation.Nullable;

/** Convert a thrown utility beacon into a local contact on an existing rider surface. */
@Mixin(value = {BileTitanEntity.class, BehemothChargerEntity.class}, remap = false)
public abstract class PodBeaconMixin implements BeaconSurface {
    @Unique private static final double HD2_BEACON_RADIUS = .125;

    @Override
    @Nullable
    public BeaconSurface.Anchor hd2$catchBeacon(Vec3 start, Vec3 end) {
        Object actor = this;
        DeckFrame frame = actor instanceof TitanDeck.Source source ? source.hd2deck$frame() : null;
        BehemothChargerEntity charger = actor instanceof BehemothChargerEntity c && ChargerDeck.live(c) ? c : null;
        if (frame == null && charger == null) return null;
        // Sampling at less than half the diameter catches the sloped tail and narrow patch seams.
        int steps = Math.clamp((int) Math.ceil(start.distanceTo(end) / .06), 1, 72);
        for (int i = 0; i <= steps; i++) {
            double t = (double) i / steps;
            Vec3 sample = start.lerp(end, t);
            double u, v, top;
            if (frame != null) {
                double dx = sample.x - frame.x(), dz = sample.z - frame.z();
                double c = Math.cos(frame.yaw()), s = Math.sin(frame.yaw());
                u = (dx*c + dz*s) / frame.scale();
                v = (dz*c - dx*s) / frame.scale();
                if (Math.abs(u) > .95 || v < -.60 || v > 2.15 || !frame.insideRim(sample.x, sample.z)) continue;
                top = frame.heightAt(sample.x, sample.z);
            } else {
                var transform = charger.getSurfaceTransform();
                Vec3 local = transform.worldToLocal(sample);
                var patch = ChargerDeck.patchAt(charger, local);
                if (patch == null) continue;
                u = local.x;
                v = local.z;
                top = transform.position().y + patch.getHeight(u, v);
            }
            double gap = sample.y - top;
            if (gap <= HD2_BEACON_RADIUS && gap >= -.12)
                return new BeaconSurface.Anchor(u, v, t);
        }
        return null;
    }

    @Override
    @Nullable
    public Vec3 hd2$beaconPoint(BeaconSurface.Anchor anchor) {
        Object actor = this;
        if (actor instanceof TitanDeck.Source source) {
            DeckFrame f = source.hd2deck$frame();
            if (f == null) return null;
            double c = Math.cos(f.yaw()) * f.scale(), s = Math.sin(f.yaw()) * f.scale();
            double x = f.x() + anchor.x()*c - anchor.z()*s;
            double z = f.z() + anchor.x()*s + anchor.z()*c;
            return new Vec3(x, f.heightAt(x, z) + HD2_BEACON_RADIUS, z);
        }
        if (actor instanceof BehemothChargerEntity c && ChargerDeck.live(c)) {
            Vec3 local = new Vec3(anchor.x(), 0, anchor.z());
            var patch = ChargerDeck.patchAt(c, local);
            if (patch != null) return c.getSurfaceTransform().localToWorld(
                    local.add(0, patch.getHeight(local.x, local.z) + HD2_BEACON_RADIUS, 0));
        }
        return null;
    }

    /** Recompute at impact time. A marker can outlive its carrier or move off the final column. */
    @Override
    @Nullable
    public BeaconSurface.PodContact hd2$podContact(Vec3 column) {
        Object actor = this;
        var carrier = (com.myhd2.hd2enemies.entity.TerminidEntity) actor;
        if (!carrier.isAlive() || carrier.isDying() || carrier.isRemoved() || carrier.level().isClientSide()
                || Math.abs(column.y - carrier.getY()) > 1.5) return null;
        boolean rear = false;
        double height;
        if (actor instanceof TitanDeck.Source source) {
            var frame = source.hd2deck$frame();
            if (frame == null) return null;
            double dx = column.x - frame.x(), dz = column.z - frame.z();
            double c = Math.cos(frame.yaw()), s = Math.sin(frame.yaw());
            double u = (dx*c + dz*s) / frame.scale();
            double v = (dz*c - dx*s) / frame.scale();
            if (Math.abs(u) > .95 || v < -.60 || v > 2.15 || !frame.insideRim(column.x, column.z)) return null;
            height = frame.heightAt(column.x, column.z);
        } else if (actor instanceof BehemothChargerEntity charger && ChargerDeck.live(charger)) {
            var transform = charger.getSurfaceTransform();
            Vec3 local = transform.worldToLocal(column);
            var patch = ChargerDeck.patchAt(charger, local);
            if (patch == null) return null;
            rear = patch.id() != 0;
            height = transform.position().y + patch.getHeight(local.x, local.z);
        } else return null;
        if (!Double.isFinite(height) || height <= column.y) return null;
        String plate = rear ? "rear_armor" : "torso_armor";
        for (var child : carrier.getParts()) {
            if (child instanceof com.myhd2.hd2enemies.entity.TerminidPartEntity part
                    && plate.equals(part.part().id()) && part.isPickable())
                return new BeaconSurface.PodContact(part, new Vec3(column.x, height, column.z));
        }
        return null;
    }
}
