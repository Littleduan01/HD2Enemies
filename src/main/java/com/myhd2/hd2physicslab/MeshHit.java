package com.myhd2.hd2physicslab;
import com.myhd2.hd2enemies.data.TerminidDefinition;
import com.myhd2.hd2enemies.data.TerminidDefinitionRegistry;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.entity.TerminidPartEntity;
import com.myhd2.hd2enemies.entity.terminid.HiveGuardEntity;
import com.myhd2.hd2enemies.entity.terminid.WarriorEntity;
import com.myhd2.hd2physicslab.net.StaticMeshShotPayload.Frame;
import com.tacz.guns.api.hit.IMeshHitResolver;
import com.tacz.guns.config.util.HeadShotAABBConfigRead;
import com.tacz.guns.entity.EntityKineticBullet;
import com.tacz.guns.util.EntityUtil;
import com.tacz.guns.util.HitboxHelper;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import com.myhd2.hd2enemies.climb.SurfacePose;
import com.myhd2.hd2enemies.climb.SurfaceClimb;
import java.util.function.Supplier;
public final class MeshHit implements IMeshHitResolver {
    private static final Logger LOGGER = LoggerFactory.getLogger("hd2physicslab/meshhit");
    public static final double MARGIN_BLOCKS = 0.05;
    public static double renderScaleOf(TerminidEntity entity) {
        double base = TerminidDefinitionRegistry.baseScaleOf(entity.speciesId());
        if (!(base > 0.0) || !Double.isFinite(base)) base = entity.hitTransform().scale();
        return base * entity.getScale();
    }
    private static final class Holder {
        static final MeshHit INSTANCE = new MeshHit();
    }
    private static boolean enabled;
    public static void setEnabled(boolean value) {
        EntityUtil.setMeshHitResolver(value ? Holder.INSTANCE : null);
        enabled = value;
        if (value) {
            LOGGER.info("[hd2meshhit] resolver installed (margin={} blocks)", MARGIN_BLOCKS);
        } else {
            MeshTimings.clear();
            SHOT_PREVIEWS.clear();
            LOGGER.info("[hd2meshhit] TaCZ AABB resolution active");
        }
    }
    public static boolean enabled() {
        return enabled;
    }
    private MeshHit() {
    }
    private static long hitsExact;
    private static long hitsMargin;
    private static long meshMisses;
    private static long staleFrames;
    private static long noClock;
    private static long phaseMisses;
    private static long yawFallbacks;
    private static long errors;
    private static long ordinaryHits;
    private static long ordinaryMisses;
    private static long staticHits;
    private static long staticMisses;
    private static long staticFallbacks;
    private static long movingHits;
    private static long movingMisses;
    private static long movingFallbacks;
    private static final java.util.ArrayDeque<Supplier<String>> RECENT = new java.util.ArrayDeque<>();
    public static List<Entity> staticCandidates(List<Entity> candidates, Projectile bullet, Vec3 start, Vec3 end) {
        if (!enabled) {
            return candidates;
        }
        if (bullet instanceof StaticMeshShots.ProjectileFrame carrier) {
            carrier.hd2lab$ordinarySweep(null, null, null);
            if (OrdinaryMesh.enabled()) candidates = ordinaryCandidates(candidates, bullet, start, end, carrier);
        }
        candidates = stateCandidates(candidates, bullet);
        return candidates;
    }
    private static List<Entity> ordinaryCandidates(List<Entity> candidates, Projectile bullet, Vec3 start, Vec3 end,
                                                   StaticMeshShots.ProjectileFrame carrier) {
        if (!(bullet.getOwner() instanceof ServerPlayer player)) return candidates;
        var shot = StaticMeshShots.renderFrame(bullet);
        if (shot == null) return candidates;
        LinkedHashSet<TerminidEntity> resolved = new LinkedHashSet<>();
        LinkedHashMap<UUID, Vec3> points = new LinkedHashMap<>();
        // Precompute bullet ray sweep AABB once to skip distant/off-ray targets before pose evaluation.
        AABB rayBroad = new AABB(start, end).inflate(2.5D);
        AABB bulletSweep = bullet.getBoundingBox().expandTowards(bullet.getDeltaMovement()).inflate(1.0);
        for (int id : shot.targetIds()) {
            if (!(bullet.level().getEntity(id) instanceof TerminidEntity target)
                    || target.distanceToSqr(player) > 64.0 * 64.0
                    || target.isPassengerOfSameVehicle(player) || carrier.hd2lab$contacted(target.getUUID())) continue;
            if (!SurfaceClimb.active(target)
                    && !rayBroad.intersects(target.getBoundingBox().inflate(2.0D))
                    && !hasPartCandidate(candidates, target)) {
                continue;
            }
            try {
                var pose = OrdinaryMesh.pose(target, shot);
                String rejection = pose.rejection();
                if (rejection == null && !inSweep(candidates, bulletSweep, target, pose.origin(), pose.surface())) rejection = "outside-sweep";
                if (MeshTimings.recording()) {
                    boolean traceOn = com.myhd2.hd2core.debug.CombatTrace.combat();
                    if (traceOn || LOGGER.isDebugEnabled()) {
                        var frame = shot.target(target);
                        var clock = AnimClock.entry(id);
                        if (traceOn) {
                            LOGGER.info("[ordinary-eval] bullet={} timestamp={} id={} uuid={} start={} draw={} recv={} clock={} phase={} result={}",
                                    bullet.getId(), shot.timestamp(), id, target.getUUID(), frame == null ? -1 : frame.animationStart(),
                                    frame == null ? null : frame.renderTime(), shot.recvTick(), clock == null ? "-" : clock.clip(),
                                    pose.phase(), rejection == null ? "trace" : rejection);
                        } else {
                            LOGGER.debug("[ordinary-eval] bullet={} timestamp={} id={} uuid={} start={} draw={} recv={} clock={} phase={} result={}",
                                    bullet.getId(), shot.timestamp(), id, target.getUUID(), frame == null ? -1 : frame.animationStart(),
                                    frame == null ? null : frame.renderTime(), shot.recvTick(), clock == null ? "-" : clock.clip(),
                                    pose.phase(), rejection == null ? "trace" : rejection);
                        }
                    }
                }
                if (MeshTimings.recording() && pose.state() != null && pose.state().driver() != null) {
                    if (com.myhd2.hd2core.debug.CombatTrace.combat()) {
                        LOGGER.info("[exp8-state] id={} bullet={} driver={} clip={} phase={} mask={} cut={} rejection={}",
                                id, bullet.getId(), pose.state().driver(), pose.state().clip(),
                                pose.phase(), target.visualMask(), pose.state().cutRoot(),
                                rejection == null ? "-" : rejection);
                    } else if (LOGGER.isDebugEnabled()) {
                        LOGGER.debug("[exp8-state] id={} bullet={} driver={} clip={} phase={} mask={} cut={} rejection={}",
                                id, bullet.getId(), pose.state().driver(), pose.state().clip(),
                                pose.phase(), target.visualMask(), pose.state().cutRoot(),
                                rejection == null ? "-" : rejection);
                    }
                }
                if (rejection != null) {
                    if (MeshTimings.recording()) {
                        if (com.myhd2.hd2core.debug.CombatTrace.combat()) {
                            LOGGER.info("[exp8-reject] id={} bullet={} reason={}", id, bullet.getId(), rejection);
                        } else if (LOGGER.isDebugEnabled()) {
                            LOGGER.debug("[exp8-reject] id={} bullet={} reason={}", id, bullet.getId(), rejection);
                        }
                    }
                    continue;
                }
                var hit = trace(target, AnimClock.entry(id), start, end, pose.phase(), pose.yaw(),
                        pose.origin(), bullet, false, pose.state(), true, pose.action(),pose.surface());
                if (hit != null) points.put(target.getUUID(), hit.getHitPos());
                resolved.add(target);
            } catch (RuntimeException error) {
                errors++;
                LOGGER.error("[hd2meshhit] ordinary target {} retained original boxes", id, error);
            }
        }
        if (resolved.isEmpty()) return candidates;
        List<Entity> adjusted = new ArrayList<>(candidates.size() + points.size());
        var added = new HashSet<UUID>();
        for (Entity candidate : candidates) {
            Entity owner = candidate instanceof TerminidPartEntity part ? part.getParent() : candidate;
            if (!resolved.contains(owner)) {
                adjusted.add(candidate);
            } else if (points.containsKey(owner.getUUID()) && added.add(owner.getUUID())) {
                adjusted.add(owner);
            }
        }
        resolved.stream().filter(t -> points.containsKey(t.getUUID()) && !added.contains(t.getUUID()))
                .sorted(java.util.Comparator.comparingDouble((TerminidEntity t) ->
                        start.distanceToSqr(points.get(t.getUUID()))).thenComparingInt(Entity::getId))
                .forEachOrdered(adjusted::add);
        if (!points.isEmpty()) carrier.hd2lab$ordinarySweep(start, end, points);
        return adjusted;
    }
    private static List<Entity> stateCandidates(List<Entity> candidates, Projectile bullet) {
        if (!(bullet.getOwner() instanceof ServerPlayer shooter)) {
            return candidates;
        }
        var renderFrame = StaticMeshShots.renderFrame(bullet);
        if (renderFrame == null) {
            return candidates;
        }
        LinkedHashSet<TerminidEntity> promoted = new LinkedHashSet<>();
        for (int id : renderFrame.targetIds()) {
            if (bullet.level().getEntity(id) instanceof TerminidEntity target
                    && target.distanceToSqr(shooter) <= 64.0 * 64.0
                    && M55ShotPose.supports(target)) {
                var frame = renderFrame.target(target);
                if (frame != null && M55ShotPose.resolve(target, frame, renderFrame.recvTick(), renderFrame.root(target)) != null) {
                    promoted.add(target);
                }
            }
        }
        if (promoted.isEmpty()) {
            return candidates;
        }
        List<Entity> adjusted = new ArrayList<>(candidates.size() + promoted.size());
        for (Entity candidate : candidates) {
            Entity parent = candidate instanceof TerminidPartEntity part ? part.getParent() : candidate;
            if (!promoted.contains(parent)) {
                adjusted.add(candidate);
            }
        }
        adjusted.addAll(promoted);
        return adjusted;
    }
    private static boolean hasPartCandidate(List<Entity> candidates, TerminidEntity target) {
        for (int i = 0, n = candidates.size(); i < n; i++) {
            Entity candidate = candidates.get(i);
            if (candidate instanceof TerminidPartEntity part && part.getParent() == target) {
                return true;
            }
        }
        return false;
    }

    private static boolean inSweep(List<Entity> candidates, AABB sweep, TerminidEntity target, Vec3 origin, SurfacePose surface) {
        AABB current = target.getBoundingBox();
        if (surface.active()) {
            AABB local = current.move(origin.subtract(target.position()));
            if (sweep.intersects(surface.bounds(local.inflate(.45), origin))) return true;
        }
        if (sweep.intersects(current) || sweep.intersects(current.move(origin.subtract(target.position())))) {
            return true;
        }
        return hasPartCandidate(candidates, target);
    }
    @Override
    public boolean handles(Entity entity) {
        if (!enabled || !(entity instanceof TerminidEntity terminid) || !NetworkPhysics.permits(terminid) || terminid.level().isClientSide()) {
            return false;
        }
        if (M55ShotPose.supports(terminid)) {
            return true;
        }
        AnimClock.Entry entry = AnimClock.entry(terminid.getId());
        if (entry == null) {
            return false;
        }
        String species = terminid.definition().speciesId().getPath();
        if (!(entry.forced() ? B2Phase.verifiedClip(species, entry.clip())
                : ClipPhase.calibratedLoop(species, entry.clip()))) {
            return false;
        }
        double length = ServerPose.clipLength(species, entry.clip());
        if (entry.forced()) {
            return B2Phase.supports(species, entry.clip(), entry.clip(), length);
        }
        return ClipPhase.supports(species, entry.clip(), entry.forced(), length);
    }
    private static EntityKineticBullet.EntityResult aabbFallback(Projectile bullet, Entity entity,
                                                                 Vec3 start, Vec3 end, String reason) {
        var result = originalHit(bullet, entity, start, end);
        if (result != null) {
            Vec3 hit = result.getHitPos();
            int targetId = entity.getId();
            int bulletId = bullet.getId();
            remember(() -> String.format(Locale.ROOT,
                    "aabb-fallback %s target=%d bullet=%d world=(%.2f,%.2f,%.2f)",
                    reason, targetId, bulletId, hit.x, hit.y, hit.z));
        }
        return result;
    }
    @Override
    public EntityKineticBullet.EntityResult resolve(Projectile bullet, Entity entity,
                                                    Vec3 startVec, Vec3 endVec) {
        try {
            if (!(bullet.getOwner() instanceof ServerPlayer)) {
                return aabbFallback(bullet, entity, startVec, endVec, "no-player-shooter");
            }
            TerminidEntity terminid = (TerminidEntity) entity;
            AnimClock.Entry entry = AnimClock.entry(terminid.getId());
            long now = terminid.level().getGameTime();
            var shotFrame = StaticMeshShots.renderFrame(bullet);
            if (shotFrame == null) {
                staleFrames++;
                return aabbFallback(bullet, entity, startVec, endVec, "stale-frame");
            }
            long recvTick = shotFrame.recvTick();
            var frame = shotFrame.target(terminid);
            if (frame == null) {
                yawFallbacks++;
                return aabbFallback(bullet, entity, startVec, endVec, "yaw-unavailable");
            }
            if (M55ShotPose.supports(terminid)) {
                M55ShotPose state = M55ShotPose.resolve(terminid, frame, shotFrame.recvTick(), shotFrame.root(terminid));
                if (state == null) {
                    return terminid.isDying() ? null : aabbFallback(bullet, entity, startVec, endVec, "state-frame-rejected");
                }
                if (MeshTimings.recording() && state.driver() != null) {
                    if (com.myhd2.hd2core.debug.CombatTrace.combat()) {
                        LOGGER.info("[m3-pose] id={} bullet={} driver={} tag={} draw={} recv={} mask={} cut={} origin={}",
                                terminid.getId(), bullet.getId(), state.driver(), frame.statePose().poseTick(),
                                frame.renderTime(), recvTick, frame.brokenMask(), state.cutRoot(), state.origin());
                    } else if (LOGGER.isDebugEnabled()) {
                        LOGGER.debug("[m3-pose] id={} bullet={} driver={} tag={} draw={} recv={} mask={} cut={} origin={}",
                                terminid.getId(), bullet.getId(), state.driver(), frame.statePose().poseTick(),
                                frame.renderTime(), recvTick, frame.brokenMask(), state.cutRoot(), state.origin());
                    }
                }
                return trace(terminid, entry, startVec, endVec, state.phase(), frame.yaw(),
                        state.origin() == null ? terminid.position() : state.origin(), bullet, false, state);
            }
            if (entry == null) {
                noClock++;
                return aabbFallback(bullet, entity, startVec, endVec, "no-clock");
            }
            double renderTime = RenderTimeServer.clampTime(frame.renderTime(), now);
            long brokenMask = terminid.visualMask();
            if (terminid instanceof WarriorEntity) {
                if (frame.brokenMask() != brokenMask) {
                    return aabbFallback(bullet, entity, startVec, endVec, "broken-mask-mismatch");
                }
                if (!frame.poseSupported() || !terminid.isAlive()
                        || terminid.isDying() || terminid.isStaggered() || terminid.isEmerging()
                        || Collapse.isCollapsed(terminid.getUUID())
                        || !terminid.getEntityData().get(LabPose.POSE).isEmpty()) {
                    return aabbFallback(bullet, entity, startVec, endVec, "pose-override");
                }
                if (frame.animationStart() != entry.startTick()) {
                    return aabbFallback(bullet, entity, startVec, endVec, "animation-epoch");
                }
                if (brokenMask != 0) {
                    if (Math.abs(frame.renderTime() - recvTick) > 1.0) {
                        return aabbFallback(bullet, entity, startVec, endVec, "render-time-window");
                    }
                    renderTime = frame.renderTime();
                }
            }
            double worldTick = Math.floor(renderTime);
            double partial = renderTime - worldTick;
            String species = terminid.definition().speciesId().getPath();
            double length = ServerPose.clipLength(species, entry.clip());
            double phase;
            if (entry.forced() && B2Phase.supports(species, entry.clip(), entry.clip(), length)) {
                phase = B2Phase.sample(entry.startTick(), (long) worldTick, partial);
            } else if (ClipPhase.supports(species, entry.clip(), entry.forced(), length)) {
                phase = ClipPhase.sampleForClip(species, entry.clip(), entry.startTick(), (long) worldTick,
                        partial, length);
            } else {
                phaseMisses++;
                return aabbFallback(bullet, entity, startVec, endVec, "phase-unsupported");
            }
            if (Double.isNaN(phase)) {
                phaseMisses++;
                return aabbFallback(bullet, entity, startVec, endVec, "transition-window");
            }
            return trace(terminid, entry, startVec, endVec, phase, frame.yaw(), terminid.position(), bullet, false);
        } catch (Throwable t) {
            errors++;
            LOGGER.error("[hd2meshhit] resolve failed", t);
            return aabbFallback(bullet, entity, startVec, endVec, "resolver-error");
        }
    }
    public record VisualPose(String clip, double phase, double yaw, double scale, Vec3 origin,
                             long brokenMask, boolean visibleGeometry, String rejection,
                             boolean shotFrame, ShotStamp stamp, M55ShotPose titanPose) {
        public VisualPose(String clip, double phase, double yaw, double scale, Vec3 origin, long brokenMask,
                          boolean visibleGeometry, String rejection, boolean shotFrame, ShotStamp stamp) {
            this(clip, phase, yaw, scale, origin, brokenMask, visibleGeometry, rejection, shotFrame, stamp, null);
        }
    }
    public record ShotStamp(int bulletId, long timestamp, double renderTime) {}
    private record ShotPreview(TerminidDefinition definition, long tick, long animationStart, VisualPose pose) {}
    private static final int MAX_SHOT_PREVIEWS = 32;
    private static final int PREVIEW_LIFETIME_TICKS = 100;
    private static final LinkedHashMap<UUID, ShotPreview> SHOT_PREVIEWS = new LinkedHashMap<>();
    private static void rememberPreview(TerminidEntity target, AnimClock.Entry entry, VisualPose pose) {
        long now = target.level().getGameTime();
        SHOT_PREVIEWS.values().removeIf(preview -> now - preview.tick() > PREVIEW_LIFETIME_TICKS);
        SHOT_PREVIEWS.remove(target.getUUID());
        if (SHOT_PREVIEWS.size() >= MAX_SHOT_PREVIEWS) {
            SHOT_PREVIEWS.pollFirstEntry();
        }
        SHOT_PREVIEWS.put(target.getUUID(), new ShotPreview(target.definition(), now, entry.startTick(), pose));
    }
    private static ShotStamp previewStamp(Projectile bullet, TerminidEntity target, boolean markedTest) {
        if (markedTest) {
            var bound = StaticMeshShots.boundFrame(bullet);
            if (bound != null && bound.frame().targetId() == target.getId()) {
                return new ShotStamp(bullet.getId(), bound.timestamp(),
                        (double) bound.frame().tick() + bound.frame().partial());
            }
            return null;
        }
        var bound = StaticMeshShots.renderFrame(bullet);
        var frame = bound == null ? null : bound.target(target);
        return frame == null ? null : new ShotStamp(bullet.getId(), bound.timestamp(), frame.renderTime());
    }
    public static VisualPose visualPose(TerminidEntity target) {
        AnimClock.Entry entry = AnimClock.entry(target.getId());
        if (entry == null) {
            return rejectPreview("no-clock");
        }
        long tick = target.level().getGameTime();
        String species = target.definition().speciesId().getPath();
        long brokenMask = target.visualMask();
        if (brokenMask != 0 || !target.isNoAi() || entry.action() != null
                || M55ShotPose.supports(target)) {
            ShotPreview preview = SHOT_PREVIEWS.get(target.getUUID());
            if (preview != null && preview.definition() == target.definition()
                    && tick >= preview.tick() && tick - preview.tick() <= PREVIEW_LIFETIME_TICKS
                    && preview.animationStart() == entry.startTick()
                    && preview.pose().clip().equals(entry.action() == null ? entry.clip()
                            : entry.action().stage(preview.pose().stamp().renderTime() - entry.startTick()).clip)
                    && preview.pose().brokenMask() == brokenMask
                    && TitanPoseHistory.sameDriver(target, preview.pose().titanPose())) {
                return preview.pose();
            }
            SHOT_PREVIEWS.remove(target.getUUID());
            return rejectPreview("fire at this target to capture a verified pose");
        }
        if (StaticEligibility.hasPoseOverride(target) || !entry.forced()
                || target.getDeltaMovement().lengthSqr() > 1.0e-8 || target.isPassenger()) {
            return rejectPreview("no verified stationary pose");
        }
        double length = ServerPose.clipLength(species, entry.clip());
        if (!B2Phase.supports(species, target.debugClip(), entry.clip(), length)) {
            return rejectPreview("clip-unverified");
        }
        double phase = B2Phase.sample(entry.startTick(), tick, 0.0);
        if (!Double.isFinite(phase)) {
            return rejectPreview("transition-window");
        }
        return new VisualPose(entry.clip(), phase, 180.0 - target.yBodyRot, renderScaleOf(target),
                target.position(), brokenMask, true, null, false, null);
    }
    private static VisualPose rejectPreview(String reason) {
        return new VisualPose(null, Double.NaN, Double.NaN, Double.NaN, null, 0L, false, reason, false, null);
    }
    private static EntityKineticBullet.EntityResult originalStaticHit(Projectile bullet, TerminidEntity target,
                                                                      Vec3 start, Vec3 end) {
        if (!target.isMultipartEntity()) {
            return originalHit(bullet, target, start, end);
        }
        EntityKineticBullet.EntityResult best = null;
        for (var part : target.getParts()) {
            if (!part.isPickable()) {
                continue;
            }
            var hit = originalHit(bullet, part, start, end);
            if (hit != null && (best == null || start.distanceToSqr(hit.getHitPos()) < start.distanceToSqr(best.getHitPos()))) {
                best = hit;
            }
        }
        return best;
    }
    private static AABB oldBox(Projectile bullet, Entity target) {
        return HitboxHelper.getFixedBoundingBox(target, bullet.getOwner());
    }
    private static EntityKineticBullet.EntityResult originalHit(Projectile bullet, Entity target, Vec3 start, Vec3 end) {
        Vec3 hit = oldBox(bullet, target).clip(start, end).orElse(null);
        if (hit == null) {
            return null;
        }
        AABB headBox = HeadShotAABBConfigRead.getAABB(BuiltInRegistries.ENTITY_TYPE.getKey(target.getType()));
        Vec3 local = hit.subtract(target.position());
        float eye = target.getEyeHeight();
        boolean headshot = headBox == null ? eye - 0.25 < local.y && local.y < eye + 0.25 : headBox.contains(local);
        return new EntityKineticBullet.EntityResult(target, hit, headshot);
    }
    private static EntityKineticBullet.EntityResult trace(TerminidEntity terminid, AnimClock.Entry entry,
                                                         Vec3 startVec, Vec3 endVec, double phase, double yaw,
                                                         Vec3 origin, Projectile bullet, boolean markedTest) {
        return trace(terminid, entry, startVec, endVec, phase, yaw, origin, bullet, markedTest, null);
    }
    private static EntityKineticBullet.EntityResult trace(TerminidEntity terminid, AnimClock.Entry entry,
                                                         Vec3 startVec, Vec3 endVec, double phase, double yaw,
                                                         Vec3 origin, Projectile bullet, boolean markedTest,
                                                         M55ShotPose state) {
        return trace(terminid, entry, startVec, endVec, phase, yaw, origin, bullet, markedTest, state, false, null, SurfaceClimb.pose(terminid,1));
    }
    private static EntityKineticBullet.EntityResult trace(TerminidEntity terminid, AnimClock.Entry entry,
                                                         Vec3 startVec, Vec3 endVec, double phase, double yaw,
                                                         Vec3 origin, Projectile bullet, boolean markedTest,
                                                         M55ShotPose state, boolean ordinary, NativeAction action, SurfacePose surface) {
        String species = terminid.definition().speciesId().getPath();
        boolean moving = false;
        double scale = renderScaleOf(terminid);
        Vec3 dir = surface.inverseDirection(endVec.subtract(startVec));
        Vec3 start = surface.inverse(startVec, origin);
        double posx = start.x - origin.x;
        double posy = start.y - origin.y;
        double posz = start.z - origin.z;
        double dirx = dir.x;
        double diry = dir.y;
        double dirz = dir.z;
        double rad = Math.toRadians(yaw);
        double c = Math.cos(rad);
        double s = Math.sin(rad);
        double mox = (c * posx - s * posz) / scale;
        double moy = posy / scale;
        double moz = (s * posx + c * posz) / scale;
        double mdx = (c * dirx - s * dirz) / scale;
        double mdy = diry / scale;
        double mdz = (s * dirx + c * dirz) / scale;
        moy -= 0.01;
        double margin = MARGIN_BLOCKS / scale;
        boolean warrior = !markedTest && terminid instanceof WarriorEntity;
        long brokenMask = terminid.visualMask();
        boolean visibleGeometry = true; // cube variants must follow parent visibility even on a pristine actor
        String clip = action != null ? action.clip : state == null ? entry.clip() : state.clip();
        MeshTimings capture = MeshTimings.begin();
        boolean shield = ordinary && state == null && GuardBrace.CLIP.equals(clip);
        ExactMesh.Prepared geometry = surface.grip() != 0 && state == null && action == null
                ? ExactMesh.preparePose(terminid.definition(), brokenMask,
                        EdgeMesh.transforms(species, clip, phase, surface), null)
                : action != null && terminid instanceof com.myhd2.hd2enemies.entity.terminid.BileTitanEntity titan
                ? ExactMesh.preparePose(terminid.definition(), brokenMask,
                        TitanAttackPose.transforms(titan, clip, phase, action.visualTime(entry.startTick(), phase)))
                : shield || action != null
                ? ExactMesh.ordinaryPose(terminid.definition(), brokenMask, clip, phase)
                : state != null ? ExactMesh.preparePose(terminid.definition(), brokenMask, state.transforms(), state.cutRoot())
                : visibleGeometry ? ExactMesh.prepare(terminid.definition(), brokenMask, clip, phase)
                : ExactMesh.prepare(species, clip, phase);
        if (capture != null) capture.prepared();
        ExactMesh.Hit contact = geometry.trace(margin, mox, moy, moz, mdx, mdy, mdz, capture);
        // A remaining shell on a depleted shared pool must still transmit a real hit.
        // Retain its bone id so the damage pipeline can identify the correct side.
        boolean depleted = contact != null && ("torso_armor".equals(contact.part())
                || "rear_armor".equals(contact.part())) && terminid.isPartBroken(contact.part());
        ExactMesh.Hit hit = depleted
                ? new ExactMesh.Hit("core", contact.bone(), contact.t(), contact.x(),
                        contact.y(), contact.z(), contact.graze())
                : contact;
        if (capture != null) capture.finish(hit);
        if (state != null && state.driver() != null && hit != null
                && (hit.part() == null || terminid.definition().part(hit.part()) == null)) {
            return aabbFallback(bullet, terminid, startVec, endVec, "unmapped-titan-surface");
        }
        if (ordinary && hit != null && (hit.part() == null || terminid.definition().part(hit.part()) == null)) {
            throw new IllegalStateException("unmapped ordinary mesh part");
        }
        boolean titanPose = state != null && state.driver() != null;
        var stamp = (state == null || titanPose) ? previewStamp(bullet, terminid, markedTest) : null;
        if (stamp == null) {
            SHOT_PREVIEWS.remove(terminid.getUUID());
        } else {
            rememberPreview(terminid, entry,
                    new VisualPose(clip, phase, yaw, scale, origin, brokenMask, visibleGeometry || shield || action != null,
                            null, true, stamp, titanPose ? state : null));
        }
        int targetId = terminid.getId();
        int bulletId = bullet.getId();
        String stateName = action != null ? action.name().toLowerCase(Locale.ROOT)
                : state == null ? null : state.driver() != null ? state.driver() : state.kind().name().toLowerCase(Locale.ROOT);
        if (hit == null) {
            meshMisses++;
            if (ordinary) {
                ordinaryMisses++;
                boolean boxHit = originalStaticHit(bullet, terminid, startVec, endVec) != null;
                remember(() -> "ordinary-mesh-miss target=" + targetId + " bullet=" + bulletId
                        + " clip=" + clip + " boxHit=" + boxHit);
            } else if (state != null) {
                boolean boxHit = originalStaticHit(bullet, terminid, startVec, endVec) != null;
                if (boxHit) {
                    remember(() -> String.format(Locale.ROOT,
                            "m55-%s-mesh-miss target=%d bullet=%d clip=%s phase=%.6f mask=%x boxHit=true",
                            stateName, targetId, bulletId, clip, phase, brokenMask));
                }
            } else if (markedTest) {
                if (moving) {
                    movingMisses++;
                } else {
                    staticMisses++;
                }
                boolean boxHit = originalStaticHit(bullet, terminid, startVec, endVec) != null;
                remember(() -> String.format(Locale.ROOT,
                        "%s-mesh-miss target=%d bullet=%d clip=%s phase=%.6f boxHit=%s",
                        moving ? "moving" : "static", targetId, bulletId, clip, phase, boxHit)
                        + (brokenMask == 0 ? "" : " mask=" + Long.toHexString(brokenMask)));
            } else if (warrior && oldBox(bullet, terminid).clip(startVec, endVec).isPresent()) {
                remember(() -> String.format(Locale.ROOT,
                        "warrior-mesh-miss target=%d bullet=%d mask=%x phase=%.3f boxHit=true",
                        targetId, bulletId, brokenMask, phase));
            }
            return null;
        }
        double sx = hit.x() * scale;
        double sy = (hit.y() + 0.01) * scale;
        double sz = hit.z() * scale;
        double wx = c * sx + s * sz + origin.x;
        double wy = sy + origin.y;
        double wz = -s * sx + c * sz + origin.z;
        if (!(hit.t() >= 0.0 && hit.t() <= 1.0)) {
            throw new IllegalStateException("mesh hit outside the ray segment: " + hit.t());
        }
        if (hit.graze() < 1.0e-9) {
            hitsExact++;
        } else {
            hitsMargin++;
        }
        if (markedTest) {
            if (moving) {
                movingHits++;
            } else {
                staticHits++;
            }
        }
        Vec3 point = surface.forward(new Vec3(wx, wy, wz), origin);
        var mark = geometry.contact(hit, mdx, mdy, mdz);
        if (ordinary) {
            ordinaryHits++;
            remember(() -> "ordinary-mesh-hit target=" + targetId + " bullet=" + bulletId
                    + " clip=" + clip + " action=" + (shield ? "shield" : stateName == null ? "loop" : stateName) + " "
                    + formatHit(species, hit, point, yaw, phase, scale, false, false, false,
                            targetId, bulletId, brokenMask, clip));
            if (terminid.isDying()) return null;
            MovingMeshImpact.record(bullet, terminid, point, hit, mark);
            return new EntityKineticBullet.EntityResult(terminid, point, false);
        }
        if (state != null) {
            remember(() -> "m55-" + stateName + "-mesh-hit target=" + targetId + " bullet=" + bulletId
                    + " clip=" + clip + " " + formatHit(species, hit, point, yaw, phase, scale, false, false,
                            false, targetId, bulletId, brokenMask, clip)
                    + " mask=" + Long.toHexString(brokenMask));
            if (terminid.isDying()) {
                return null;
            }
            MovingMeshImpact.record(bullet, terminid, point, hit, mark);
            return new EntityKineticBullet.EntityResult(terminid, point, false);
        }
        remember(() -> formatHit(species, hit, point, yaw, phase, scale, markedTest, moving, warrior,
                targetId, bulletId, brokenMask, clip));
        boolean nativeWarrior = warrior && OrdinaryMesh.enabled() && !entry.forced()
                && !terminid.isNoAi() && !terminid.isInvulnerable() && !terminid.isNoGravity();
        if (moving || nativeWarrior || (markedTest && MeshClips.smallSpecies(species))) {
            MovingMeshImpact.record(bullet, terminid, point, hit, mark);
        }
        return new EntityKineticBullet.EntityResult(terminid, point, false);
    }
    private static String formatHit(String species, ExactMesh.Hit hit, Vec3 point, double yaw,
                                    double phase, double scale, boolean marked, boolean moving, boolean warrior,
                                    int targetId, int bulletId, long mask, String clip) {
        String detail = String.format(Locale.ROOT,
                "%s/%s bone=%s t=%.3f graze=%.4f model=(%.3f,%.3f,%.3f) yaw=%.2f phase=%.3f scale=%.3f"
                        + " world=(%.2f,%.2f,%.2f)", species, hit.part(), hit.bone(), hit.t(), hit.graze(),
                hit.x(), hit.y(), hit.z(), yaw, phase, scale, point.x, point.y, point.z);
        if (marked) {
            return (moving ? "moving" : "static") + "-mesh-hit target=" + targetId + " bullet=" + bulletId
                    + " " + detail + (moving || MeshClips.smallSpecies(species) ? " clip=" + clip : "")
                    + (mask == 0 ? "" : " mask=" + Long.toHexString(mask));
        }
        return warrior ? detail + String.format(Locale.ROOT, " target=%d bullet=%d mask=%x", targetId, bulletId, mask)
                : detail;
    }
    private static void remember(Supplier<String> detail) {
        if (MeshTimings.recording()) {
            if (com.myhd2.hd2core.debug.CombatTrace.combat()) {
                LOGGER.info("[mesh-candidate] {}", detail.get());
            } else if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("[mesh-candidate] {}", detail.get());
            }
        }
        RECENT.addLast(detail);
        if (RECENT.size() > 20) {
            RECENT.removeFirst();
        }
    }
}
