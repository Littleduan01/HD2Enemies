package com.myhd2.hd2physicslab;

import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2weapons.combat.HD2BlastEvent;
import com.myhd2.hd2weapons.data.HD2WeaponRegistry;
import com.tacz.guns.api.event.common.EntityHurtByGunEvent;
import hd2lab.rig.PostureImpulse;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.ExplosionEvent;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

public final class Impulse {
    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    private static final Map<UUID, Lurch> LURCHES = new LinkedHashMap<>();
    private static final List<Completed> RECENT = new ArrayList<>();
    private static final int RECENT_KEEP = 8;
    private static final int GUN_PEN_SLOTS = 4;

    private record Completed(double dv, double peakDeg, double rollDeg, double pitchDeg,
                             boolean down, int ticks, String backend, String cause) {}

    private static volatile boolean installed;
    @SuppressWarnings("unchecked")
    private static final WeakReference<EntityHurtByGunEvent.Pre>[] GUN_PEN_EVENTS =
            new WeakReference[GUN_PEN_SLOTS];
    private static final float[] GUN_PEN_MULTS = new float[GUN_PEN_SLOTS];
    private static int gunPenCursor;

    private static int responsesStarted;
    private static int downedByImpulse;
    private static int skippedWalking;
    private static int skippedDown;
    private static int ignored;

    private Impulse() {}

    private static final class Lurch {
        final WeakReference<Entity> entity;
        final UUID id;
        final PostureImpulse.Response response;
        final String cause;
        final double dv;
        int ticks;
        int poseWrites;

        Lurch(TerminidEntity titan, PostureImpulse.Response response, String cause) {
            this.entity = new WeakReference<>(titan);
            this.id = titan.getUUID();
            this.response = response;
            this.cause = cause;
            this.dv = response.dv();
        }

        TerminidEntity titan() {
            Entity entity = this.entity.get();
            return entity instanceof TerminidEntity found && !found.isRemoved() && !found.isDying()
                    ? found : null;
        }
    }

    public static void init() {
        installed = true;
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, Impulse::onGunHurt);
        NeoForge.EVENT_BUS.addListener(Impulse::onHd2Blast);
        NeoForge.EVENT_BUS.addListener(Impulse::onVanillaExplosion);
    }

    /** Records TerminidDamagePipeline penetration outcome for an in-flight gun hit event (D3-2). */
    public static void recordGunPenetration(EntityHurtByGunEvent.Pre event, float penMultiplier) {
        if (!installed || event == null) return;
        synchronized (GUN_PEN_EVENTS) {
            GUN_PEN_EVENTS[gunPenCursor] = new WeakReference<>(event);
            GUN_PEN_MULTS[gunPenCursor] = penMultiplier;
            gunPenCursor = (gunPenCursor + 1) % GUN_PEN_SLOTS;
        }
    }

    /** Consumes the recorded penetration multiplier for this event, or returns 1.0F if unrecorded. */
    static float consumeGunPenetration(EntityHurtByGunEvent.Pre event) {
        if (event == null) return 1.0F;
        synchronized (GUN_PEN_EVENTS) {
            for (int i = 0; i < GUN_PEN_SLOTS; i++) {
                WeakReference<EntityHurtByGunEvent.Pre> ref = GUN_PEN_EVENTS[i];
                if (ref != null && ref.get() == event) {
                    float mult = GUN_PEN_MULTS[i];
                    GUN_PEN_EVENTS[i] = null;
                    return mult;
                }
            }
        }
        return 1.0F;
    }

    static boolean active(UUID id) { return LURCHES.containsKey(id); }
    static boolean transientLean(UUID id) { return LURCHES.containsKey(id); }
    public static void forget(UUID id) { LURCHES.remove(id); }
    static void clear() {
        LURCHES.clear();
        RECENT.clear();
        synchronized (GUN_PEN_EVENTS) {
            java.util.Arrays.fill(GUN_PEN_EVENTS, null);
            gunPenCursor = 0;
        }
    }

    private static void onGunHurt(EntityHurtByGunEvent.Pre event) {
        if (event.isCanceled() || event.getLogicalSide() != net.neoforged.fml.LogicalSide.SERVER) return;
        if (consumeGunPenetration(event) <= 0.0F) return;
        TerminidEntity titan = terminidOf(event.getHurtEntity());
        if (titan == null) return;
        net.minecraft.resources.ResourceLocation gunId = event.getGunId();
        if (gunId == null) return;
        UUID shooter = event.getAttacker() instanceof net.minecraft.server.level.ServerPlayer player
                ? player.getUUID() : null;
        float damage = HD2WeaponRegistry.effectiveStandardDamage(gunId, shooter);
        if (!(damage > 0.0F)) return;
        Vec3 hit = event.getHitLocation();
        Vec3 direction = null;
        Entity bullet = event.getBullet();
        if (bullet != null && bullet.getDeltaMovement().lengthSqr() > 1.0E-8) {
            direction = bullet.getDeltaMovement();
        } else if (hit != null) {
            direction = titan.position().add(0.0, PostureImpulse.COM_HEIGHT * 0.5, 0.0).subtract(hit);
        }
        if (direction == null) return;
        double height = hit == null ? PostureImpulse.COM_HEIGHT : hit.y - titan.getY();
        apply(titan, PostureImpulse.gunDv(damage), direction.x, direction.z,
                PostureImpulse.leverFor(height), "gun " + gunId.getPath()
                        + " dmg=" + String.format(Locale.ROOT, "%.0f", damage), false);
    }

    private static void onHd2Blast(HD2BlastEvent event) {
        if (event.silent()) return;
        ServerLevel level = event.level();
        if (level == null) return;
        blast(event.centre(), event.radius(), level, "hd2 blast r="
                + String.format(Locale.ROOT, "%.1f", event.radius())
                + " dmg=" + String.format(Locale.ROOT, "%.0f", event.damage()));
    }

    private static void onVanillaExplosion(ExplosionEvent.Detonate event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        net.minecraft.world.level.Explosion explosion = event.getExplosion();
        blast(explosion.center(), explosion.radius(), level,
                "vanilla explosion r=" + String.format(Locale.ROOT, "%.1f", explosion.radius()));
    }

    private static void blast(Vec3 centre, double radius, ServerLevel level, String cause) {
        if (centre == null || !(radius > 1.0E-6)) return;
        AABB box = new AABB(centre, centre).inflate(radius);
        int applied = 0;
        for (TerminidEntity titan : level.getEntitiesOfClass(TerminidEntity.class, box)) {
            Vec3 offset = titan.position().subtract(centre);
            double distance = offset.length();
            double dv = PostureImpulse.blastDv(distance, radius);
            if (dv <= 0.0) continue;
            if (apply(titan, dv, offset.x, offset.z, 1.0, cause, true)) {
                LabReactions.blast(titan, offset.x, offset.z);
                applied++;
            }
        }
        if (applied > 0) {
            if (com.myhd2.hd2core.debug.CombatTrace.combat()) {
                LOGGER.info("[impact] {} reached {} creature(s) at ({}, {}, {})", cause, applied,
                        String.format(Locale.ROOT, "%.1f", centre.x),
                        String.format(Locale.ROOT, "%.1f", centre.y),
                        String.format(Locale.ROOT, "%.1f", centre.z));
            } else if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("[impact] {} reached {} creature(s) at ({}, {}, {})", cause, applied,
                        String.format(Locale.ROOT, "%.1f", centre.x),
                        String.format(Locale.ROOT, "%.1f", centre.y),
                        String.format(Locale.ROOT, "%.1f", centre.z));
            }
        }
    }

    public static boolean apply(TerminidEntity titan, double dv, double worldDx, double worldDz,
                                double lever, String cause) {
        return apply(titan, dv, worldDx, worldDz, lever, cause, false);
    }

    private static boolean apply(TerminidEntity titan, double dv, double worldDx, double worldDz,
                                 double lever, String cause, boolean isBlast) {
        if (!(titan.level() instanceof ServerLevel)) return false;
        if (!NetworkPhysics.permits(titan) || titan.isRemoved() || titan.isDying()) {
            ignored++;
            return false;
        }
        UUID id = titan.getUUID();
        if (Collapse.isCollapsed(id)) {
            if (CollapsePolicy.ENABLED) Collapse.interrupt(titan);
            skippedDown++;
            return false;
        }
        // A01: Keep a walking CombatGait Titan walking instead of flushing its pose into lean.
        if (isBlast && CombatGait.applyBlastImpulse(titan, dv, worldDx, worldDz, cause)) {
            responsesStarted++;
            return true;
        }
        double[] body = PostureImpulse.bodyComponents(worldDx, worldDz, titan.getYRot());
        if (Math.hypot(body[0], body[1]) < 1.0E-9) {
            body = new double[]{1.0, 0.0};
        }
        PostureImpulse.Response response = CollapsePolicy.impact(PhysicsBackend.law(), dv,
                body[0], body[1], lever);
        if (!response.visible()) return false;
        if (response.down()) {
            responsesStarted++;
            downedByImpulse++;
            if (com.myhd2.hd2core.debug.CombatTrace.combat()) {
                LOGGER.info("[impact] {} dv={} lever={} -> DOWN at threshold {} (backend {}) | {}",
                        shortId(id), f3(response.dv()), f2(lever), f3(response.scaleDv()),
                        PhysicsBackend.id(), cause);
            } else if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("[impact] {} dv={} lever={} -> DOWN at threshold {} (backend {}) | {}",
                        shortId(id), f3(response.dv()), f2(lever), f3(response.scaleDv()),
                        PhysicsBackend.id(), cause);
            }
            record(new Completed(response.dv(), 0.0, 0.0, 0.0, true, 0, PhysicsBackend.id(), cause));
            Collapse.begin(titan, cause + " (impulse dv=" + f3(response.dv()) + ")");
            return true;
        }
        responsesStarted++;
        LURCHES.put(id, new Lurch(titan, response, cause));
        if (com.myhd2.hd2core.debug.CombatTrace.combat()) {
            LOGGER.info("[impact] {} dv={} lever={} -> lean {} deg (roll {} pitch {}) for {} ticks"
                            + " | threshold {} | backend {} | {}",
                    shortId(id), f3(response.dv()), f2(lever), f2(response.peakLeanDeg()),
                    f2(response.rollDeg()), f2(response.pitchDeg()), response.leanTicks(),
                    f3(response.scaleDv()), PhysicsBackend.id(), cause);
        } else if (LOGGER.isDebugEnabled()) {
            LOGGER.debug("[impact] {} dv={} lever={} -> lean {} deg (roll {} pitch {}) for {} ticks"
                            + " | threshold {} | backend {} | {}",
                    shortId(id), f3(response.dv()), f2(lever), f2(response.peakLeanDeg()),
                    f2(response.rollDeg()), f2(response.pitchDeg()), response.leanTicks(),
                    f3(response.scaleDv()), PhysicsBackend.id(), cause);
        }
        return true;
    }

    public static void tick(MinecraftServer server) {
        if (LURCHES.isEmpty()) return;
        Iterator<Map.Entry<UUID, Lurch>> iterator = LURCHES.entrySet().iterator();
        while (iterator.hasNext()) {
            Lurch lurch = iterator.next().getValue();
            TerminidEntity titan = lurch.titan();
            if (titan == null || Collapse.isCollapsed(titan.getUUID())) {
                iterator.remove();
                continue;
            }
            lurch.ticks++;
            if (lurch.ticks > PostureImpulse.LEAN_TICKS) {
                titan.getEntityData().set(LabPose.POSE, new CompoundTag());
                TitanPoseHistory.forget(titan.getUUID());
                record(new Completed(lurch.dv, lurch.response.peakLeanDeg(),
                        lurch.response.rollDeg(), lurch.response.pitchDeg(), false,
                        PostureImpulse.LEAN_TICKS, PhysicsBackend.id(), lurch.cause));
                iterator.remove();
                continue;
            }
            if (OrdinaryMesh.bracing(titan)) continue;
            double[] angles = PostureImpulse.leanAt(lurch.response, lurch.ticks);
            publish(titan, angles[0], angles[1]);
            lurch.poseWrites++;
        }
    }

    private static void record(Completed completed) {
        RECENT.add(0, completed);
        while (RECENT.size() > RECENT_KEEP) RECENT.remove(RECENT.size() - 1);
    }

    private static void publish(TerminidEntity titan, double rollDeg, double pitchDeg) {
        CompoundTag pose = new CompoundTag();
        pose.putFloat("pitch", (float) pitchDeg);
        pose.putFloat("roll", (float) rollDeg);
        pose.putFloat("ox", 0.0F);
        pose.putFloat("oy", 0.0F);
        pose.putFloat("oz", 0.0F);
        pose.putLong("tick", titan.level().getGameTime());
        String cut = CombatGait.cut(titan);
        if (!cut.isEmpty()) pose.putString("cut", cut);
        titan.getEntityData().set(LabPose.POSE, pose);
        TitanPoseHistory.published(titan, pose, TitanPoseHistory.Driver.LEAN);
    }

    private static TerminidEntity terminidOf(Entity hurt) {
        if (hurt instanceof TerminidEntity direct) return direct;
        if (hurt instanceof com.myhd2.hd2enemies.entity.TerminidPartEntity part) return part.getParent();
        return null;
    }

    private static String shortId(UUID id) { return id.toString().substring(0, 8); }
    private static String f2(double value) { return String.format(Locale.ROOT, "%.2f", value); }
    private static String f3(double value) { return String.format(Locale.ROOT, "%.3f", value); }
}
