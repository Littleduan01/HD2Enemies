package com.myhd2.hd2physicslab.net;
import com.myhd2.hd2enemies.entity.terminid.HiveGuardEntity;
import com.myhd2.hd2physicslab.GuardBrace;
import com.myhd2.hd2physicslab.M55Pose;
import net.minecraft.util.Mth;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import software.bernie.geckolib.cache.object.GeoBone;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
@OnlyIn(Dist.CLIENT)
public final class GuardRender {
    private static final class Window {
        final long start;
        UUID owner;
        double lastAge = -1;
        double release = -1;
        double lastDraw = -1;
        boolean closed;
        Window(long start) { this.start = start; }
    }
    private static final Map<Integer, Window> WINDOWS = new HashMap<>();
    private GuardRender() {}
    static void clock(AnimStatePayload clock) {
        if (clock.clip().isEmpty() && !clock.forced() && clock.startTick() >= 0) {
            Window current = WINDOWS.get(clock.entityId());
            if (current == null || current.start != clock.startTick()) {
                WINDOWS.put(clock.entityId(), new Window(clock.startTick()));
            }
        } else {
            Window w = WINDOWS.get(clock.entityId());
            if (w != null) w.closed = true;
        }
    }
    static void forget(int id) { WINDOWS.remove(id); }
    static void clear() { WINDOWS.clear(); }
    public static void apply(HiveGuardEntity guard, float partial, Collection<GeoBone> bones) {
        if (!OrdinaryRender.applies(guard)) return;
        int id = guard.getId();
        Window w = WINDOWS.get(id);
        if (w == null) return;
        if (w.owner != null && !w.owner.equals(guard.getUUID())) {
            forget(id);
            return;
        }
        w.owner = guard.getUUID();
        if (!guard.isAlive() || guard.isDying() || guard.brokenMask() != 0 || guard.isEmerging()
                || guard.collapsed() || guard.isPassenger() || guard.isSleeping()
                || guard.isFullyFrozen() || guard.isAutoSpinAttack() || ClientFrameCache.hasPoseOverlay(guard)) {
            w.lastAge = -1;
            return;
        }
        long tick = guard.level().getGameTime();
        double time = OrdinaryRender.renderedTime(guard, tick, partial);
        if (!Double.isFinite(time)) return;
        boolean raised = guard.isShielding() && !w.closed && w.release < 0;
        double age;
        double blend = 1;
        if (raised) {
            age = Math.max(0, time - w.start);
            w.lastAge = age;
            w.lastDraw = time;
        } else {
            if (w.lastDraw >= 0 && time - w.lastDraw > 5) {
                forget(id);
                return;
            }
            if (w.lastAge < 0) {
                if (w.closed || time - w.start > 6) forget(id);
                return;
            }
            if (w.release < 0) w.release = w.lastDraw;
            double progress = Mth.clamp((time - w.release) / 5.0, 0, 1);
            if (progress >= 1) {
                forget(id);
                return;
            }
            age = Math.min(w.lastAge, 5.25 * (1 - progress));
            blend = 1 - progress * progress * (3 - 2 * progress);
        }
        OrdinaryRender.begin();
        var pose = GuardBrace.sample(age);
        int applied = 0;
        boolean unscaled = true;
        for (GeoBone b : bones) {
            unscaled &= b.getScaleX() == 1 && b.getScaleY() == 1 && b.getScaleZ() == 1;
            var c = pose.get(b.getName());
            if (c == null) c = M55Pose.FROZEN;
            else applied++;
            float f = (float) blend;
            b.setRotX(Mth.lerp(f, b.getRotX(), c.rx()));
            b.setRotY(Mth.lerp(f, b.getRotY(), c.ry()));
            b.setRotZ(Mth.lerp(f, b.getRotZ(), c.rz()));
            b.setPosX(Mth.lerp(f, b.getPosX(), c.px()));
            b.setPosY(Mth.lerp(f, b.getPosY(), c.py()));
            b.setPosZ(Mth.lerp(f, b.getPosZ(), c.pz()));
        }
        if (raised && unscaled && applied == pose.size() && GuardBrace.stable(time, w.start)) {
            OrdinaryRender.noteShield(id, tick, partial, w.start, time);
        }
    }
}
