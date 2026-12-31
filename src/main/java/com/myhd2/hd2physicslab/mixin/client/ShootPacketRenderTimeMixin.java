package com.myhd2.hd2physicslab.mixin.client;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2physicslab.net.ClientFrameCache;
import com.myhd2.hd2physicslab.net.OrdinaryShotPayload;
import com.myhd2.hd2physicslab.net.OrdinaryRender;
import com.myhd2.hd2physicslab.net.RenderTimePayload;
import com.myhd2.hd2physicslab.net.StaticMeshShotPayload;
import com.tacz.guns.network.message.ClientMessagePlayerShoot;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.neoforged.neoforge.network.PacketDistributor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
@Mixin(ClientMessagePlayerShoot.class)
public abstract class ShootPacketRenderTimeMixin {
    private static final double MAX_DISTANCE_SQR = 64.0 * 64.0;
    @Unique
    private static final Logger hd2lab$staticShotLog = LoggerFactory.getLogger("hd2physicslab/staticshot");
    @Inject(method = "<init>(JFFF)V", at = @At("TAIL"), remap = false)
    private void hd2lab$renderTime(long timestamp, float chargeProgress,
                                   float lagYaw, float lagPitch, CallbackInfo ci) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc.level == null || mc.player == null) {
                return;
            }
            List<Entity> raw = mc.level.getEntities(mc.player, mc.player.getBoundingBox().inflate(64.0));
            long tick = mc.level.getGameTime();
            double renderTime = RenderTimePayload.atTick(tick, mc.getTimer().getGameTimeDeltaPartialTick(false));
            List<TerminidEntity> near = new ArrayList<>();
            for (Entity entity : raw) {
                if (entity instanceof TerminidEntity terminid
                        && terminid.distanceToSqr(mc.player) <= MAX_DISTANCE_SQR) {
                    near.add(terminid);
                }
            }
            near.sort(Comparator.comparingDouble(t -> t.distanceToSqr(mc.player)));
            int n = Math.min(near.size(), RenderTimePayload.MAX_TARGETS);
            List<RenderTimePayload.TargetFrame> frames = new ArrayList<>(n);
            List<OrdinaryShotPayload.Root> roots = OrdinaryRender.enabled() ? new ArrayList<>(n) : null;
            int frameMiss = 0;
            for (int i = 0; i < n; i++) {
                TerminidEntity target = near.get(i);
                var frame = ClientFrameCache.get(target, tick);
                if (frame == null || !Float.isFinite(frame.renderYaw())
                        || !Float.isFinite(frame.partial()) || frame.partial() < 0 || frame.partial() > 1) {
                    if (roots != null && Boolean.getBoolean("hd2lab.clockTrace")) {
                        hd2lab$staticShotLog.info("[ordinary-draw] timestamp={} id={} uuid={} result={}",
                                timestamp, target.getId(), target.getUUID(), frame == null ? "missing" : "invalid");
                    }
                    frameMiss++;
                    continue;
                }
                double rawTime = RenderTimePayload.atTick(frame.tick(), frame.partial());
                boolean ordinary = roots != null && frame.root() != null;
                double visualTime = ordinary ? frame.visualTime() : rawTime;
                if (!Double.isFinite(visualTime)) {
                    frameMiss++;
                    continue;
                }
                if (roots != null && Boolean.getBoolean("hd2lab.clockTrace")) {
                    String result = ordinary ? "submitted" : frame.tick() <= frame.overlayResetThrough()
                            ? "overlay-or-reset" : frame.animationStart() < 0 ? "no-epoch"
                            : !frame.poseSupported() ? "controller-or-transition" : "unlocked-or-ineligible";
                    hd2lab$staticShotLog.info("[ordinary-draw] timestamp={} id={} uuid={} start={} draw={} yaw={} mask={} result={}",
                            timestamp, target.getId(), target.getUUID(), frame.animationStart(), visualTime,
                            frame.renderYaw(), frame.brokenMask(), result);
                }
                if (ordinary) {
                    roots.add(frame.root());
                    if (Boolean.getBoolean("hd2lab.clockTrace")) {
                        hd2lab$staticShotLog.info("[hd2sync] client timestamp={} id={} raw={} visual={}",
                                timestamp, target.getId(), rawTime, visualTime);
                    }
                }
                frames.add(new RenderTimePayload.TargetFrame(target.getId(), frame.renderYaw(),
                        visualTime, frame.brokenMask(),
                        frame.animationStart(), frame.poseSupported(), frame.statePose()));
                if (frames.size() == 1) {
                    renderTime = visualTime;
                }
            }
            var shot = new RenderTimePayload(timestamp, renderTime, frames);
            if (roots != null && !roots.isEmpty() && mc.getConnection() != null
                    && mc.getConnection().hasChannel(OrdinaryShotPayload.TYPE)) {
                PacketDistributor.sendToServer(new OrdinaryShotPayload(shot, roots));
            } else {
                PacketDistributor.sendToServer(shot);
            }
        } catch (Throwable t) {
            org.slf4j.LoggerFactory.getLogger("hd2physicslab/shootdiag").error(
                    "[hd2shootdiag] shoot packet diagnostic failed", t);
        }
    }
}
