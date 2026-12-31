package com.myhd2.hd2enemies.combat;

import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.data.TerminidPartDefinition;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2weapons.data.HD2WeaponDefinition;
import com.myhd2.hd2weapons.data.HD2WeaponRegistry;
import com.tacz.guns.api.event.common.EntityHurtByGunEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;

/**
 * TaCZ gunfire into the Terminid damage pipeline (integrated +  ricochet VFX).
 */
@EventBusSubscriber(modid = HD2Enemies.MOD_ID)
public final class TerminidGunDamageHandler {

    private static final double MISS_TOLERANCE = 0.20D;

    private static volatile boolean hitDebug;

    public static boolean toggleHitDebug() {
        hitDebug = !hitDebug;
        return hitDebug;
    }

    public static boolean hitDebugOn() {
        return hitDebug;
    }

    private TerminidGunDamageHandler() {
    }

    @SubscribeEvent
    public static void onGunHurtPre(EntityHurtByGunEvent.Pre event) {
        TerminidEntity terminid;
        if (event.getHurtEntity() instanceof TerminidEntity direct) {
            terminid = direct;
        } else if (event.getHurtEntity()
                instanceof com.myhd2.hd2enemies.entity.TerminidPartEntity part) {
            terminid = part.getParent();
        } else {
            return;
        }
        if (terminid == null || terminid.isDying() || terminid.isDeadOrDying()) {
            event.setCanceled(true);
            return;
        }

        ResourceLocation gunId = event.getGunId();

        Vec3 exact = event.getHitLocation();
        Entity bullet = event.getBullet();
        Vec3 bulletPos = exact != null ? exact
                : (bullet == null ? null : bullet.position());
        Vec3 bulletDir = null;
        if (bullet != null) {
            Vec3 dir = bullet.getDeltaMovement();
            if (dir.lengthSqr() > 1.0E-8D) {
                bulletDir = dir;
            }
        }

        TerminidHitResolver.PartHitResult hit =
                terminid.resolveHit(bulletPos, bulletPos, bulletDir);
        if (exact != null) {
            hit = new TerminidHitResolver.PartHitResult(hit.part(), hit.localPosition(),
                    TerminidDamageContext.Precision.RAY, hit.distance(),
                    hit.matchedVolume(), hit.meshBone(), hit.mark());
        }
        if (hit.part() == null) {
            return;
        }

        if (hitDebug) {
            double range = bulletPos == null ? -1.0D
                    : Math.sqrt(bulletPos.distanceToSqr(terminid.position()));
            Entity shooterEntity = event.getAttacker();
            String shooterPos = shooterEntity == null ? "n/a"
                    : String.format("(%.2f,%.2f,%.2f)", shooterEntity.getX(),
                            shooterEntity.getY(), shooterEntity.getZ());
            com.myhd2.hd2enemies.HD2Enemies.logger().info(
                    "[GUNDBG] {} part={} matched={} dist={} range={} exact={} dir={}"
                            + " local={} | hitPos={} shooter={} entPos={}",
                    terminid.definition().speciesId().getPath(),
                    hit.part().id(), hit.matchedVolume(),
                    String.format("%.3f", hit.distance()),
                    String.format("%.1f", range), exact != null, bulletDir != null,
                    String.format("(%.2f,%.2f,%.2f)", hit.localPosition().x,
                            hit.localPosition().y, hit.localPosition().z),
                    exact == null ? "n/a"
                            : String.format("(%.2f,%.2f,%.2f)", exact.x, exact.y, exact.z),
                    shooterPos,
                    String.format("(%.2f,%.2f,%.2f)", terminid.getX(), terminid.getY(),
                            terminid.getZ()));
        }

        if (!hit.matchedVolume() && hit.distance() > MISS_TOLERANCE) {
            if (hitDebug) {
                com.myhd2.hd2enemies.HD2Enemies.logger().info(
                        "[GUNDBG] {} CANCELLED: part={} not matched, dist={} > {}",
                        terminid.definition().speciesId().getPath(), hit.part().id(),
                        String.format("%.3f", hit.distance()), MISS_TOLERANCE);
            }
            event.setBaseAmount(0.0F);
            event.setCanceled(true);
            return;
        }

        if (gunId == null) {
            return;
        }
        HD2WeaponDefinition weapon = HD2WeaponRegistry.get(gunId)
                .orElseGet(() -> HD2WeaponDefinition.defaults(gunId));
        ServerPlayer shooter = event.getAttacker() instanceof ServerPlayer sp ? sp : null;
        java.util.UUID shooterId = shooter == null ? null : shooter.getUUID();
        int penetration = HD2WeaponRegistry.effectivePenetration(gunId, shooterId);
        float durableDamage = HD2WeaponRegistry.effectiveDurableDamage(gunId, shooterId);

        float hd2Standard = HD2WeaponRegistry.effectiveStandardDamage(gunId, shooterId);
        float standard = hd2Standard > 0.0F ? hd2Standard : event.getBaseAmount();

        if (weapon.gunpackScaling() && hd2Standard > 0.0F
                && event.getAttacker() instanceof net.minecraft.world.entity.LivingEntity
                gunShooter) {
            standard = HD2WeaponRegistry.applyGunpackDamageScaling(gunShooter, gunId, standard);
        }

        if (bullet instanceof com.tacz.guns.entity.EntityKineticBullet kinetic) {
            standard *= kinetic.getRicochetDamageScale();
        }

        event.setBaseAmount(0.0F);

        TerminidDamageContext context = new TerminidDamageContext(
                shooter, gunId, standard, durableDamage, penetration,
                TerminidDamageContext.Kind.GUN, hit.localPosition(), null, hit.precision(),
                "gun " + gunId);
        // Resolve before plate/limb switches. Only the selected projectile contact is committed.
        boolean wasBleeding = terminid.isBleeding();
        var impact = com.myhd2.hd2physicslab.ImpactSurface.resolve(terminid, hit, bullet, exact, bulletDir);
        TerminidDamagePipeline.HitResult result =
                TerminidDamagePipeline.apply(terminid, hit.part(), context, hit.meshBone());
        // -2: record penetration outcome so Impulse skips ricochets without cancelling the event.
        com.myhd2.hd2physicslab.Impulse.recordGunPenetration(event, result.penMultiplier());

        if (impact != null) impact.commit(terminid, bullet, result, wasBleeding);

        // ---- real ricochet -------------------------------------------------
        boolean bounced = false;
        if (result.penMultiplier() <= 0.0F) {
            bounced = TerminidRicochet.bounce(terminid, hit, bulletPos, bulletDir, bullet, penetration);
            if (!bounced) {
                TerminidRicochet.emitArmorBlock(terminid, hit, bulletPos, bulletDir, penetration);
            }
        }

        if (result.penMultiplier() > 0.0F) {
            emitPenetrationVfx(terminid, event, hit, result, bulletPos, bulletDir, penetration);
        }

        if (shooter != null) {
            showHitFeedback(shooter, terminid, hit, result, penetration, context, bounced);
            if (terminid.getTarget() == null && shooter.isAlive()
                    && !shooter.isCreative() && !shooter.isSpectator()
                    && !terminid.isSameFaction(shooter)) {
                if (terminid instanceof com.myhd2.hd2enemies.entity.terminid.BileTitanEntity titan) {
                    // Bile Titan does NOT omnisciently lock onto distant snipers: it turns and
                    // searches along the incoming shot direction, locking on only once it spots you.
                    titan.alertFromHitDirection(shooter.position());
                } else {
                    terminid.setTarget(shooter);
                }
            }
            if (terminid.level() instanceof ServerLevel level) {
                var director = com.myhd2.hd2enemies.combat.director.TerminidCombatDirectors
                        .peek(level);
                if (director != null) {
                    director.onMemberDamaged(terminid.getUUID(), shooter, result.dealt());
                }
            }
        }
    }

    private static void showHitFeedback(ServerPlayer shooter, TerminidEntity terminid,
                                        TerminidHitResolver.PartHitResult hit,
                                        TerminidDamagePipeline.HitResult result,
                                        int penetration, TerminidDamageContext context,
                                        boolean bounced) {
        StringBuilder line = new StringBuilder();
        line.append("§6[HD2] §f").append(result.part().id()).append(' ');
        if (result.penMultiplier() <= 0.0F) {
            line.append("§4跳弹 §7(PEN ").append(penetration)
                    .append(" < AV ").append(result.armor()).append(") ");
            line.append(bounced ? "§c→ 弹开 " : "§8→ 未弹开 ");
        } else if (result.penMultiplier() < 1.0F) {
            line.append("§e").append(String.format("%.0f%%", result.penMultiplier() * 100f))
                    .append(" §7(PEN ").append(penetration)
                    .append(" = AV ").append(result.armor()).append(") ");
        }
        line.append(String.format("§c%.0f", result.dealt()));
        TerminidPartDefinition hpPart = result.part();
        float hpNow = Math.max(0.0F, terminid.partHp(hpPart.id()));
        float hpMax = hpPart.partHp();
        if (hpMax > 0.0F) {
            line.append(String.format(" §7部位 §e%.0f§8/§7%.0f", hpNow, hpMax));
        }
        if (result.toMain() > 0.0F) {
            line.append(String.format(" §7→ main §e-%.0f §8(§7%.0f§8/§7%.0f§8)",
                    result.toMain(), terminid.getHealth(), terminid.getMaxHealth()));
        } else {
            line.append(" §7→ main §8无");
        }
        if (terminid.isPartBroken(result.part())) {
            line.append(" §c[断肢:").append(result.part().id()).append("§c]");
        }
        if (terminid.isGibbed()) {
            line.append(" §4[爆开]");
        }
        if (hit.precision() != TerminidDamageContext.Precision.RAY) {
            line.append(" §8").append(hit.precision());
        }
        shooter.displayClientMessage(Component.literal(line.toString()), true);
    }

    private static void emitPenetrationVfx(TerminidEntity terminid, EntityHurtByGunEvent event,
                                           TerminidHitResolver.PartHitResult impact,
                                           TerminidDamagePipeline.HitResult result,
                                           Vec3 bulletPos, Vec3 incoming, int penetration) {
        if (!(terminid.level() instanceof ServerLevel level)) {
            return;
        }
        var part = impact.part();
        Vec3 hit = event.getHitLocation();
        boolean mesh = hit != null && impact.meshBone() != null;
        if (hit == null) hit = bulletPos;
        if (hit == null) hit = com.myhd2.hd2weapons.combat.ImpactExplosionHandler.impactPoint(event);
        if (hit == null) hit = terminid.getBoundingBox().getCenter();
        if (!mesh && part != null && part.hasVolume(terminid.collapsed())) {
            var partBox = TerminidHitResolver.localBoxToWorld(terminid.hitTransform(),
                    terminid.position(), terminid.yBodyRot, part.volume(terminid.collapsed()));
            if (!partBox.inflate(0.05D).contains(hit)) {
                hit = new Vec3(
                        Mth.clamp(hit.x, partBox.minX, partBox.maxX),
                        Mth.clamp(hit.y, partBox.minY, partBox.maxY),
                        Mth.clamp(hit.z, partBox.minZ, partBox.maxZ));
            }
        }
        Vec3 inDir = (incoming != null && incoming.lengthSqr() > 1.0E-8D)
                ? incoming.normalize()
                : (event.getAttacker() != null
                        ? hit.subtract(event.getAttacker().getEyePosition()).normalize()
                        : new Vec3(0.0D, -1.0D, 0.0D));
        Vec3 normal = TerminidRicochet.surfaceNormal(terminid, impact, hit, inDir);
        if (normal == null) {
            normal = inDir.scale(-1.0D);
        }
        boolean fullPen = result.penMultiplier() >= 0.99F;
        // Hard armor sparks only for AV >= 3 (Hive Guard shield/head, Charger & Bile Titan armor plates);
        // Scavenger (AV0), Warrior (AV0-2), and soft weakpoints play organic Terminid ichor splatter instead.
        boolean armored = result.armor() >= 3;
        int seed = (int) (level.getGameTime() * 31L
                ^ Double.doubleToLongBits(hit.x)
                ^ (Double.doubleToLongBits(hit.z) * 17L)
                ^ terminid.getId());
        // PenetrationVfxPayload (-J dark blood / armor sparks) is the sole
        // hit-impact visual channel; legacy green BLOOD_SPLASH / SMALL_FLAME / FLAME / CRIT fallback removed.
        com.myhd2.hd2enemies.network.PenetrationVfxPayload.sendNear(
                level, hit, inDir, normal,
                fullPen, armored, result.broke(), result.gibbed(),
                penetration, result.armor(), seed);
    }
}
