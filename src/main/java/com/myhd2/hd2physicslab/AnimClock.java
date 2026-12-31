package com.myhd2.hd2physicslab;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.entity.terminid.HiveGuardEntity;
import com.myhd2.hd2enemies.entity.terminid.WarriorEntity;
import com.myhd2.hd2enemies.entity.terminid.BileTitanEntity;
import com.myhd2.hd2enemies.entity.terminid.BehemothChargerEntity;
import com.myhd2.hd2enemies.entity.terminid.ScavengerEntity;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import com.myhd2.hd2physicslab.net.AnimStatePayload;
import net.neoforged.neoforge.network.PacketDistributor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
public final class AnimClock {
    private static final Logger LOGGER = LoggerFactory.getLogger("hd2physicslab/animstate");
    public record Entry(String clip, long startTick, boolean forced, NativeAction action) {
        public Entry(String clip, long startTick, boolean forced) {
            this(clip, startTick, forced, null);
        }
    }
    private static final Map<Integer, Entry> CLOCK = new HashMap<>();
    private static final Map<Integer, String> PENDING = new HashMap<>();
    private static final Map<Integer, Integer> PENDING_TICKS = new HashMap<>();
    private AnimClock() {
    }
    static {
        ClipPhase.registerLoopClips("scavenger", java.util.List.of(
                ScavengerEntity.HD2_IDLE_CLIP, ScavengerEntity.HD2_WALK_CLIP));
        ClipPhase.registerLoopClips("hive_guard", java.util.List.of(
                HiveGuardEntity.HD2_IDLE_CLIP, HiveGuardEntity.HD2_WALK_CLIP));
        ClipPhase.registerLoopClips("warrior", java.util.Arrays.asList(WarriorEntity.LOOP_CLIP_NAMES));
        ClipPhase.registerLoopClips("bile_titan", java.util.Arrays.asList(BileTitanEntity.LOOP_CLIP_NAMES));
        ClipPhase.registerLoopClips("behemoth_charger", java.util.Arrays.asList(BehemothChargerEntity.LOOP_CLIP_NAMES));
    }
    static void preloadGeometry() {
        for (String species : java.util.List.of("scavenger", "hive_guard", "warrior", "bile_titan",
                "behemoth_charger")) {
            long start = System.nanoTime();
            try {
                ExactMesh.preload(species);
                int count = 0;
                for (String clip : ClipPhase.loops(species)) {
                    ServerPose.transforms(species, clip, 0.0, null);
                    count++;
                }
                int states = 0;
                if (MeshClips.smallSpecies(species)) {
                    ServerPose.transforms(species, OrdinaryLimbs.Pose.CRAWL.clip(species), 0, null);
                    ServerPose.transforms(species, OrdinaryLimbs.Pose.CRAWL_FRONT.clip(species), 0, null);
                    states += 2;
                }
                for (NativeAction action : NativeAction.values()) {
                    if (action.clip.startsWith("animation." + species + ".")) {
                        ServerPose.oneShotTransforms(species, action.clip, 0, null);
                        states++;
                    }
                }
                if ("hive_guard".equals(species)) {
                    ServerPose.transformsWithOverrides(species, GuardBrace.CLIP, 0, GuardBrace.sample(0));
                    states++;
                }
                var fixture = com.myhd2.hd2physicslab.net.DamageClips.of(species);
                if (fixture != null) {
                    for (String action : java.util.List.of(fixture.death(), fixture.stagger())) {
                        ServerPose.oneShotTransforms(species, action, 0.0, null);
                        states++;
                    }
                }
                LOGGER.info("[mesh-preload] species={} loops={} states={} elapsedMs={}",
                        species, count, states,
                        (System.nanoTime() - start) / 1_000_000);
            } catch (RuntimeException failure) {
                LOGGER.warn("[mesh-preload] failed for {}; retaining on-demand loading", species, failure);
            }
        }
    }
    static String testLoop(String species, boolean walk) {
        String clip = switch (species) {
            case "scavenger" -> walk ? ScavengerEntity.HD2_WALK_CLIP : ScavengerEntity.HD2_IDLE_CLIP;
            case "hive_guard" -> walk ? HiveGuardEntity.HD2_WALK_CLIP : HiveGuardEntity.HD2_IDLE_CLIP;
            default -> null;
        };
        if (clip == null) return null;
        return MeshClips.verifiedSmallLoop(species, clip) ? clip : null;
    }
    private static String resolveClip(TerminidEntity e) {
        if (e instanceof HiveGuardEntity guard && guard.isShielding()) {
            return OrdinaryMesh.shieldClock(guard) ? GuardBrace.CLIP : null;
        }
        if (e instanceof WarriorEntity && e.collapsed() && !e.isDying()) {
            if (e.anyBrokenTag(TerminidEntity.FRONT_LEG_TAG)) return OrdinaryLimbs.WARRIOR_FRONT;
            return WarriorEntity.USE_HD2_ANIMS ? OrdinaryLimbs.WARRIOR_REAR : OrdinaryLimbs.WARRIOR_BASE;
        }
        String clip = e.activeLocomotionClip();
        if (clip != null) {
            return clip;
        }
        return genericClip(e, e.definition().speciesId().getPath());
    }
    private static boolean moving(TerminidEntity e) {
        return com.myhd2.hd2enemies.climb.SurfaceClimb.active(e) || e.getDeltaMovement().horizontalDistanceSqr() > 0.0016D
                || e.walkAnimation.speed() > 0.15F;
    }
    private static String genericClip(TerminidEntity e, String sp) {
        String role = !moving(e) ? "idle" : (e.getTarget() != null ? "run" : "walk");
        String clip = "animation." + sp + "." + role;
        return ServerPose.clipLength(sp, clip) > 0 ? clip : null;
    }
    static boolean pendingTitanLoop(int entityId) {
        return !CLOCK.containsKey(entityId) && OrdinaryLoops.supports("bile_titan",PENDING.get(entityId));
    }
    public static Entry entry(int entityId) {
        return CLOCK.get(entityId);
    }
    private static final int SWITCH_DEBOUNCE_TICKS = 4;
    public static void update(TerminidEntity entity) {
        if (entity.level().isClientSide()) {
            return;
        }
        int id = entity.getId();
        // D16: Corpse tick cutoff — release clock entry once on death instead of polling corpses.
        if (entity.isDying() || !entity.isAlive()) {
            Entry prev = CLOCK.get(id);
            forget(id);
            if (prev != null) {
                PacketDistributor.sendToPlayersTrackingEntity(
                        entity, new AnimStatePayload(id, "", -1, entity.level().getGameTime(), false));
            }
            return;
        }
        String forced = entity.debugClip();
        boolean isForced = forced != null && !forced.isEmpty();
        String clip = isForced ? forced : resolveClip(entity);
        Entry cur = CLOCK.get(id);
        long now = entity.level().getGameTime();
        boolean nativeMode = !isForced && OrdinaryMesh.enabled();
        if (nativeMode && entity.collapsed()) {
            String crawl = OrdinaryMesh.crawlClock(entity);
            if (crawl != null) clip = crawl;
        }
        var spray = nativeMode && entity instanceof BileTitanEntity titan ? TitanActionClock.spray(titan) : null;
        if (spray != null) clip = spray.clip;
        if (nativeMode && "animation.behemoth_charger.0xa77e0f7711ba0ce7".equals(clip)) clip = null;
        NativeAction action = nativeMode ? NativeAction.first(clip) : null;
        long start = now;
        if (action != null && entity instanceof BileTitanEntity titan) {
            if (action.bile()) start = titan.sprayEpoch();
            if (action.stomp()) start = titan.stompEpoch();
        }
        if (action != null && entity instanceof BehemothChargerEntity charger)
            start = now - charger.chargeStateTicks();
        if (start < 0) clip = null;
        if (cur != null && cur.action() != null && action != cur.action()) {
            forget(id);
            cur = null;
            if (action == null && !isForced) {
                PacketDistributor.sendToPlayersTrackingEntity(entity, new AnimStatePayload(id, "", -1, now, false));
            }
        }
        boolean brace = !isForced && GuardBrace.CLIP.equals(clip);
        if (cur != null && !cur.forced() && GuardBrace.CLIP.equals(cur.clip()) && !brace) {
            forget(id);
            cur = null;
        }
        if (clip == null || clip.isEmpty()) {
            forget(id);
            if (cur != null) {
                PacketDistributor.sendToPlayersTrackingEntity(entity, new AnimStatePayload(id, "", -1, now, false));
            }
            return;
        }
        if (cur != null && cur.clip().equals(clip) && cur.forced() == isForced && cur.action() == action
                && (action == null || cur.startTick() == start)) {
            PENDING.remove(id);
            PENDING_TICKS.remove(id);
            return;
        }
        boolean crawlChange = OrdinaryLimbs.isCrawl(clip)
                || cur != null && !cur.forced() && OrdinaryLimbs.isCrawl(cur.clip());
        if (!isForced && !brace && action == null && !crawlChange) {
            String pending = PENDING.get(id);
            int n = clip.equals(pending) ? PENDING_TICKS.getOrDefault(id, 0) + 1 : 1;
            PENDING.put(id, clip);
            PENDING_TICKS.put(id, n);
            if (n < SWITCH_DEBOUNCE_TICKS) {
                return;
            }
        }
        PENDING.remove(id);
        PENDING_TICKS.remove(id);
        CLOCK.put(id, new Entry(clip, start, isForced, action));
        PacketDistributor.sendToPlayersTrackingEntity(entity, packet(id, CLOCK.get(id), now));
        LOGGER.debug("[hd2animstate] send id={} species={} clip={} start={}",
                id, entity.definition().speciesId().getPath(), clip, start);
    }
    private static AnimStatePayload packet(int id, Entry entry, long now) {
        String clip = !entry.forced() && (GuardBrace.CLIP.equals(entry.clip())
                || entry.action() == NativeAction.WINDUP) ? "" : entry.clip();
        return new AnimStatePayload(id, clip, entry.startTick(), now, entry.forced());
    }
    public static void onStartTracking(net.neoforged.neoforge.event.entity.player.PlayerEvent.StartTracking event) {
        if (event.getEntity() instanceof net.minecraft.server.level.ServerPlayer player
                && event.getTarget() instanceof TerminidEntity entity) {
            Entry entry = entry(entity.getId());
            if (entry != null) {
                PacketDistributor.sendToPlayer(player, packet(entity.getId(), entry, entity.level().getGameTime()));
            }
        }
    }
    public static void onLeave(net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent event) {
        if (!event.getLevel().isClientSide() && event.getEntity() instanceof TerminidEntity entity) {
            forget(entity.getId());
        }
    }
    private static void forget(int id) {
        CLOCK.remove(id);
        PENDING.remove(id);
        PENDING_TICKS.remove(id);
    }
    public static int print(CommandSourceStack source) {
        try {
            StringBuilder sb = new StringBuilder();
            int n = 0;
            for (net.minecraft.world.entity.Entity candidate : source.getLevel().getAllEntities()) {
                if (!(candidate instanceof TerminidEntity e)) {
                    continue;
                }
                Entry entry = CLOCK.get(e.getId());
                if (entry == null) {
                    continue;
                }
                long now = e.level().getGameTime();
                long age = now - entry.startTick();
                double len = ServerPose.clipLength(
                        e.definition().speciesId().getPath(), entry.clip());
                if (n > 0) {
                    sb.append('\n');
                }
                String sp = e.definition().speciesId().getPath();
                double b2 = entry.forced() && B2Phase.supports(sp, e.debugClip(), entry.clip(), len)
                        ? B2Phase.sample(entry.startTick(), now, 0.0) : Double.NaN;
                sb.append(String.format(Locale.ROOT,
                        "[NetworkPhysics] animclock %s id=%d clip=%s start=%d now=%d tick=%d len=%.1f legacyPhase=%.3f b2Phase=%.3f",
                        sp, e.getId(), entry.clip(), entry.startTick(), now, age, len,
                        len > 0 ? (age % len) : 0.0, b2));
                n++;
            }
            if (n == 0) {
                source.sendFailure(Component.literal(
                        "[NetworkPhysics] animclock: no Terminid with a resolved clip"));
                return 0;
            }
            String msg = sb.toString();
            source.sendSuccess(() -> Component.literal(msg), false);
            return 1;
        } catch (Throwable t) {
            source.sendFailure(Component.literal("[NetworkPhysics] animclock failed: " + t));
            return 0;
        }
    }
}
