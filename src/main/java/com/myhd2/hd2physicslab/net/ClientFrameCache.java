package com.myhd2.hd2physicslab.net;

import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.entity.terminid.BileTitanEntity;
import com.myhd2.hd2enemies.entity.terminid.WarriorEntity;
import com.myhd2.hd2physicslab.LabPose;
import com.myhd2.hd2physicslab.LabReactions;
import com.myhd2.hd2physicslab.MeshClips;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import software.bernie.geckolib.animation.AnimationController;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@OnlyIn(Dist.CLIENT)
public final class ClientFrameCache {
    public record Frame(UUID uuid, float renderYaw, long tick, float partial, long brokenMask,
                        long animationStart, boolean poseSupported, long overlayResetThrough,
                        M55PoseFrame statePose, OrdinaryShotPayload.Root root, double visualTime) {}

    private static final Map<Integer, Frame> LAST = new ConcurrentHashMap<>();
    private static long noteCount;

    public static long noteCount() { return noteCount; }
    private ClientFrameCache() {}

    public static void note(TerminidEntity entity, float renderYaw, float partial, M55PoseFrame statePose) {
        noteCount++;
        int id = entity.getId();
        UUID uuid = entity.getUUID();
        long tick = entity.level().getGameTime();
        long brokenMask = entity.visualMask();
        var clock = AnimStateClient.clockFor(id);
        long animationStart = clock == null ? -1L : clock.startTick();
        boolean poseSupported = Float.isFinite(renderYaw);
        long overlayResetThrough = Long.MIN_VALUE;
        boolean ordinary = OrdinaryRender.applies(entity);
        long shieldStart = ordinary ? OrdinaryRender.shieldStart(id, tick, partial) : -1;
        boolean smallFixture = entity.isNoAi() && entity.isNoGravity()
                && MeshClips.smallSpecies(entity.definition().speciesId().getPath());
        if (poseSupported && (entity instanceof WarriorEntity || smallFixture || ordinary)) {
            Frame previous = LAST.get(id);
            if (previous != null && previous.uuid().equals(uuid)) {
                overlayResetThrough = previous.overlayResetThrough();
            }
            var action = ordinary ? OrdinaryRender.drawn(id, tick, partial) : null;
            boolean spray = action != null && action.bile() && OrdinaryRender.cleanSpray(entity, action);
            if (!spray && hasPoseOverlay(entity)) {
                overlayResetThrough = tick + (long) Math.ceil(entity.getBoneResetTime());
            }
            if (spray) {
                animationStart = AnimStateClient.nativeStart(id);
                poseSupported = tick > overlayResetThrough && clock == null && statePose == null;
            } else if (shieldStart >= 0) {
                animationStart = shieldStart;
                poseSupported = tick > overlayResetThrough && clock == null && statePose == null;
            } else {
                var manager = entity.getAnimatableInstanceCache().getManagerForId(id);
                var locomotion = manager.getAnimationControllers().get("locomotion");
                var animation = locomotion == null ? null : locomotion.getCurrentAnimation();
                poseSupported = tick > overlayResetThrough && clock != null && animation != null
                        && animation.animation().name().equals(action == null ? clock.clip() : action.clip)
                        && locomotion.getAnimationState() == AnimationController.State.RUNNING;
            }
        }
        if (entity instanceof BileTitanEntity && entity.getEntityData().get(LabPose.POSE).contains("handoff")) {
            poseSupported = false;
            statePose = null;
        }
        if (ordinary && !LabReactions.clip(entity).isEmpty()) {
            statePose = OrdinaryRender.labFrame(id);
            poseSupported = statePose != null;
            animationStart = entity.getEntityData().get(LabPose.REACTION).getLong("start");
        }
        var root = ordinary && Float.isFinite(renderYaw)
                ? OrdinaryRender.root(entity, tick, partial, animationStart, poseSupported, statePose) : null;
        LAST.put(id, new Frame(uuid, renderYaw, tick, partial, brokenMask,
                animationStart, poseSupported, overlayResetThrough, Float.isFinite(renderYaw) ? statePose : null, root,
                root == null ? RenderTimePayload.atTick(tick, partial) : OrdinaryRender.renderedTime(entity, tick, partial)));
    }

    public static Frame get(TerminidEntity entity, long tick) {
        Frame saved = LAST.get(entity.getId());
        return saved != null && saved.uuid().equals(entity.getUUID()) && saved.tick() <= tick
                && tick - saved.tick() <= 1 ? saved : null;
    }

    public static void forget(int entityId) {
        LAST.remove(entityId);
        M55FrameCapture.forget(entityId);
        GuardRender.forget(entityId);
    }

    public static void clear() {
        LAST.clear();
        M55FrameCapture.clear();
    }

    static boolean hasPoseOverlay(TerminidEntity entity) {
        if (!entity.getEntityData().get(LabPose.POSE).isEmpty()) {
            return true;
        }
        var manager = entity.getAnimatableInstanceCache().getManagerForId(entity.getId());
        for (var c : manager.getAnimationControllers().values()) {
            if (!"locomotion".equals(c.getName()) && c.getAnimationState() != AnimationController.State.STOPPED) {
                return true;
            }
        }
        return false;
    }
}
