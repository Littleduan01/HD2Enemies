package com.myhd2.hd2physicslab;

import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.entity.terminid.BehemothChargerEntity;
import hd2lab.creature.SnapshotLegOrder;
import hd2lab.gait.LegChain;
import hd2lab.math.Vec3;
import hd2lab.rig.CollapsePose;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;

import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

public final class Collapse {
    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    private static final int COST_SAMPLES = 256;
    private static final Map<UUID, Tracked> TRACKED = new LinkedHashMap<>();
    private static LegChain chain;
    private static boolean chainTried;
    private static String chainProblem;
    private static double livePitchDeg = CollapsePose.TARGET_PITCH_DEG;
    private static double liveRollDeg = CollapsePose.TARGET_ROLL_DEG;
    private static double liveLiftBlocks = CollapsePose.TARGET_LIFT_BLOCKS;

    private Collapse() {}

    private static final class Tracked {
        final WeakReference<Entity> entity;
        final UUID id;
        int ticks;
        int settledAt = -1;
        int holdReportedAt = -1;
        final String cause;
        final double x, y, z;
        final float yaw;
        boolean released;
        final LabRecovery recovery;
        int noAiReasserts, navigationStops, targetClears, yawPins;
        long worstNanos, totalNanos;
        final long[] costSamples = new long[COST_SAMPLES];
        int sampleCount, sampleIndex;
        double worstHorizontalDrift, worstVerticalDrift;
        int poseWrites;

        Tracked(Entity entity, String cause) {
            this.entity = new WeakReference<>(entity);
            this.id = entity.getUUID();
            this.cause = cause;
            this.x = entity.getX();
            this.y = entity.getY();
            this.z = entity.getZ();
            this.yaw = entity.getYRot();
            this.recovery = CollapsePolicy.ENABLED && entity instanceof TerminidEntity t
                    ? new LabRecovery(t) : null;
        }

        TerminidEntity titan() {
            Entity entity = this.entity.get();
            return entity instanceof TerminidEntity found && !found.isRemoved() ? found : null;
        }
    }

    public static void init() {
        if (chain != null || chainTried) return;
        chainTried = true;
        try (InputStream in = Collapse.class.getResourceAsStream("/hd2physicslab/leg_chain.tsv")) {
            if (in == null) {
                chainProblem = "no /hd2physicslab/leg_chain.tsv in the jar";
            } else {
                chain = LegChain.load(in, Path.of("classpath", "hd2physicslab", "leg_chain.tsv"));
            }
        } catch (Exception ex) {
            chainProblem = ex.toString();
        }
        if (chain == null) {
            LOGGER.warn("[collapse] no bind chain ({}): a collapse will still fall, but its legs will keep their standing angles",
                    chainProblem);
        } else {
            LOGGER.info("[collapse] bind chain loaded: {} legs | pitch {} / roll {} deg, lift {}",
                    chain.size(), fmt(livePitchDeg), fmt(liveRollDeg), f3(liveSettledOffsetY()));
        }
    }

    public static boolean isCollapsed(UUID id) { return TRACKED.containsKey(id); }
    public static void forget(UUID id) { TRACKED.remove(id); }
    static void clear() { TRACKED.clear(); }

    static boolean shortTiltOnly(TerminidEntity e) {
        return !CollapsePolicy.ENABLED && LabRecovery.eligible(e);
    }

    static void interrupt(TerminidEntity e) {
        if (!CollapsePolicy.ENABLED) return;
        Tracked t = TRACKED.get(e.getUUID());
        if (t != null && t.recovery != null) t.recovery.interrupt(t.ticks);
    }

    public static boolean begin(TerminidEntity titan, String cause) {
        if (!CollapsePolicy.ENABLED || titan.isDying() || !titan.isAlive() || titan.isRemoved()) return false;
        UUID id = titan.getUUID();
        if (TRACKED.containsKey(id)) return false;
        Tracked tracked = new Tracked(titan, cause);
        TRACKED.put(id, tracked);
        DownedState.mark(titan);
        if (tracked.recovery != null && tracked.recovery.ownsPause) {
            titan.getPersistentData().putBoolean("lab8Ai", true);
        }
        park(titan, tracked);
        String volumes = describeHitVolumes(titan);
        LOGGER.info("[collapse] {} begins: {} | collapsed()={} | {} | no setPos, pose channel only",
                shortId(id), cause, titan.collapsed(), volumes);
        return true;
    }

    public static boolean restore(TerminidEntity titan) {
        if (!CollapsePolicy.ENABLED) return false;
        UUID id = titan.getUUID();
        if (TRACKED.containsKey(id)) return false;
        Tracked tracked = new Tracked(titan, "restored from the save's downed flag");
        tracked.ticks = CollapsePose.RAMP_TICKS;
        tracked.settledAt = CollapsePose.RAMP_TICKS;
        tracked.poseWrites = 1;
        TRACKED.put(id, tracked);
        park(titan, tracked);
        publish(titan, CollapsePose.RAMP_TICKS);
        LOGGER.info("[collapse] {} restored from the downed flag: tilt {} deg (pitch {} roll {}) | no setPos",
                shortId(id), fmt(liveTiltAt(CollapsePose.RAMP_TICKS)),
                fmt(livePitchAt(CollapsePose.RAMP_TICKS)), fmt(liveRollAt(CollapsePose.RAMP_TICKS)));
        return true;
    }

    public static void tick(MinecraftServer server) {
        if (!CollapsePolicy.ENABLED || TRACKED.isEmpty()) return;
        Iterator<Map.Entry<UUID, Tracked>> iterator = TRACKED.entrySet().iterator();
        while (iterator.hasNext()) {
            Tracked tracked = iterator.next().getValue();
            TerminidEntity titan = tracked.titan();
            if (titan == null) {
                iterator.remove();
                continue;
            }
            if (titan.isDying() || !titan.isAlive()) {
                TitanPoseHistory.forget(tracked.id);
                DownedState.clear(titan);
                titan.getEntityData().set(LabPose.POSE, new CompoundTag());
                iterator.remove();
                continue;
            }
            long started = System.nanoTime();
            step(titan, tracked);
            if (tracked.recovery != null
                    && tracked.recovery.step(titan, tracked.ticks, tracked.worstHorizontalDrift)) {
                iterator.remove();
                continue;
            }
            long elapsed = System.nanoTime() - started;
            tracked.totalNanos += elapsed;
            tracked.worstNanos = Math.max(tracked.worstNanos, elapsed);
            tracked.costSamples[tracked.sampleIndex] = elapsed;
            tracked.sampleIndex = (tracked.sampleIndex + 1) % COST_SAMPLES;
            if (tracked.sampleCount < COST_SAMPLES) tracked.sampleCount++;
        }
    }

    private static void step(TerminidEntity titan, Tracked tracked) {
        tracked.ticks++;
        park(titan, tracked);
        if (tracked.ticks <= CollapsePose.RAMP_TICKS) {
            publish(titan, tracked.ticks);
            tracked.poseWrites++;
        } else if (tracked.settledAt < 0) {
            tracked.settledAt = tracked.ticks;
            double drift = Math.hypot(titan.getX() - tracked.x, titan.getZ() - tracked.z);
            double vertical = Math.abs(titan.getY() - tracked.y);
            LOGGER.info("[collapse] {} settled after {} ticks at tilt {} deg (pitch {}, roll {})"
                            + " | horizontal drift {} blocks | vertical {} | published {} poses"
                            + " | worst tick {} us",
                    shortId(tracked.id), tracked.ticks, fmt(liveTiltAt(tracked.ticks)),
                    fmt(livePitchAt(tracked.ticks)), fmt(liveRollAt(tracked.ticks)),
                    f3(drift), f3(vertical), tracked.poseWrites, tracked.worstNanos / 1000.0);
        }
        boolean changing = tracked.recovery != null && tracked.recovery.changing();
        if (tracked.ticks > CollapsePose.RAMP_TICKS && !changing && TitanPoseHistory.refreshSettled(titan)) {
            publish(titan, CollapsePose.RAMP_TICKS);
            tracked.poseWrites++;
        }
        if (tracked.holdReportedAt < 0 && tracked.ticks >= CollapsePose.RAMP_TICKS + CollapsePose.HOLD_TICKS) {
            tracked.holdReportedAt = tracked.ticks;
            long mean = tracked.sampleCount == 0 ? 0 : tracked.totalNanos / Math.max(1, tracked.ticks);
            LOGGER.info("[collapse] {} held {} ticks: pitch still {} deg | worst horizontal drift {}"
                            + " | worst per-tick cost {} us (mean {} us, p95 {} us) | reasserts"
                            + " noAi={} nav={} target={} yaw={}",
                    shortId(tracked.id), CollapsePose.HOLD_TICKS,
                    fmt(liveTiltAt(tracked.ticks)), f3(tracked.worstHorizontalDrift),
                    tracked.worstNanos / 1000.0, mean / 1000.0, percentile95(tracked) / 1000.0,
                    tracked.noAiReasserts, tracked.navigationStops, tracked.targetClears, tracked.yawPins);
        }
        double horizontal = Math.hypot(titan.getX() - tracked.x, titan.getZ() - tracked.z);
        double vertical = Math.abs(titan.getY() - tracked.y);
        tracked.worstHorizontalDrift = Math.max(tracked.worstHorizontalDrift, horizontal);
        tracked.worstVerticalDrift = Math.max(tracked.worstVerticalDrift, vertical);
    }

    private static void park(TerminidEntity titan, Tracked tracked) {
        if (tracked.released) return;
        if (!titan.isNoAi()) {
            if (tracked.recovery != null) tracked.recovery.ownsPause = true;
            titan.setNoAi(true);
            tracked.noAiReasserts++;
        }
        if (titan.getTarget() != null) {
            titan.setTarget(null);
            tracked.targetClears++;
        }
        if (!titan.getNavigation().isDone()) {
            titan.getNavigation().stop();
            tracked.navigationStops++;
        }
        if (titan.getYRot() != tracked.yaw || titan.yBodyRot != tracked.yaw || titan.yHeadRot != tracked.yaw) {
            titan.setYRot(tracked.yaw);
            titan.yBodyRot = tracked.yaw;
            titan.yHeadRot = tracked.yaw;
            tracked.yawPins++;
        }
        net.minecraft.world.phys.Vec3 delta = titan.getDeltaMovement();
        if (Math.abs(delta.x) > 1.0E-6 || Math.abs(delta.z) > 1.0E-6) {
            titan.setDeltaMovement(0.0, delta.y, 0.0);
        }
    }

    static void publish(TerminidEntity titan, int ticks) {
        if (!CollapsePolicy.ENABLED) return;
        if (titan instanceof BehemothChargerEntity) {
            var tag = DownedBoxes.charger(titan, CollapsePose.fraction(ticks));
            titan.getEntityData().set(LabPose.POSE, tag);
            TitanPoseHistory.published(titan, tag, TitanPoseHistory.Driver.COLLAPSE);
            DownedBoxes.update(titan);
            return;
        }
        CompoundTag pose = new CompoundTag();
        if (LabRecovery.eligible(titan)) pose.putBoolean("down8", true);
        pose.putFloat("pitch", (float) livePitchAt(ticks));
        pose.putFloat("roll", (float) liveRollAt(ticks));
        Vec3 offset = CollapsePose.offsetAt(CollapsePose.fraction(ticks),
                livePitchAt(ticks), liveRollAt(ticks));
        double liftDelta = liveLiftBlocks - CollapsePose.liftFor(livePitchDeg, liveRollDeg);
        if (liftDelta != 0.0) offset = offset.add(0.0, liftDelta, 0.0);
        pose.putFloat("ox", (float) offset.x());
        pose.putFloat("oy", (float) offset.y());
        pose.putFloat("oz", (float) offset.z());
        pose.putLong("tick", titan.level().getGameTime());
        double fraction = CollapsePose.fraction(ticks);
        if (chain != null) {
            for (LegChain.Leg leg : chain.legs()) {
                String key = SnapshotLegOrder.boneKeyForLeg(leg.key(), true);
                CollapsePose.LegPose solved = CollapsePose.legPose(leg, fraction,
                        livePitchDeg, liveRollDeg, liveSettledOffsetY());
                put(pose, key + "h", solved.hip().toEulerZyxRadians());
                put(pose, key + "t", solved.tibia().toEulerZyxRadians());
                zero(pose, key + "a");
                zero(pose, key + "m");
            }
        } else {
            for (String key : SnapshotLegOrder.BONE_KEYS) {
                zero(pose, key + "h");
                zero(pose, key + "a");
                zero(pose, key + "m");
                zero(pose, key + "t");
            }
        }
        String cut = CombatGait.cut(titan);
        if (!cut.isEmpty()) pose.putString("cut", cut);
        titan.getEntityData().set(LabPose.POSE, pose);
        TitanPoseHistory.published(titan, pose, TitanPoseHistory.Driver.COLLAPSE);
        DownedBoxes.update(titan);
    }

    private static void put(CompoundTag tag, String prefix, double[] xyz) {
        tag.putFloat(prefix + "x", (float) xyz[0]);
        tag.putFloat(prefix + "y", (float) xyz[1]);
        tag.putFloat(prefix + "z", (float) xyz[2]);
    }

    private static void zero(CompoundTag tag, String prefix) {
        tag.putFloat(prefix + "x", 0.0F);
        tag.putFloat(prefix + "y", 0.0F);
        tag.putFloat(prefix + "z", 0.0F);
    }

    private static String describeHitVolumes(TerminidEntity titan) {
        try {
            var definition = titan.definition();
            if (definition == null) return "hit volumes: definition not loaded";
            int parts = 0, moved = 0;
            for (var part : definition.parts()) {
                if (!part.hasVolume(true) && !part.hasVolume(false)) continue;
                parts++;
                if (!part.volume(true).equals(part.volume(false))) moved++;
            }
            return String.format(Locale.ROOT, "hit volumes: %d/%d parts have a separate collapsed box%s",
                    moved, parts, moved == 0 ? " - standing boxes fallback" : "");
        } catch (Throwable t) {
            return "hit volumes: unavailable (" + t.getClass().getSimpleName() + ")";
        }
    }

    private static double livePitchAt(int ticks) { return livePitchDeg * CollapsePose.fraction(ticks); }
    private static double liveRollAt(int ticks) { return liveRollDeg * CollapsePose.fraction(ticks); }
    private static double liveSettledOffsetY() { return CollapsePose.settledOffset(livePitchDeg, liveRollDeg).y(); }
    private static double liveTiltAt(int ticks) { return CollapsePose.tiltDeg(livePitchAt(ticks), liveRollAt(ticks)); }

    private static long percentile95(Tracked tracked) {
        if (tracked.sampleCount == 0) return 0;
        long[] copy = java.util.Arrays.copyOf(tracked.costSamples, tracked.sampleCount);
        java.util.Arrays.sort(copy);
        return copy[(int) Math.min(copy.length - 1L, Math.round(0.95 * (copy.length - 1)))];
    }

    private static String shortId(UUID id) { return id.toString().substring(0, 8); }
    private static String fmt(double value) { return String.format(Locale.ROOT, "%.1f", value); }
    private static String f3(double value) { return String.format(Locale.ROOT, "%.3f", value); }
}
