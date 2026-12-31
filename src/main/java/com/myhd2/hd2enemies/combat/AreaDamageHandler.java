package com.myhd2.hd2enemies.combat;

import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.entity.TerminidPartEntity;
import com.myhd2.hd2weapons.combat.BlastEntity;
import com.myhd2.hd2weapons.combat.DirectImpactDamageSource;
import com.myhd2.hd2weapons.combat.GroundFireDamageEvent;
import com.myhd2.hd2weapons.combat.GunMeleeDamageSource;
import com.myhd2.hd2weapons.combat.KillCredit;
import com.myhd2.hd2weapons.combat.KillCreditSource;
import com.myhd2.hd2weapons.combat.KillFeed;
import com.myhd2.hd2weapons.combat.ShrapnelEntity;
import com.tacz.guns.entity.EntityKineticBullet;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;

/**
 * Routes explosions, FLAK fragments, player gun melee and direct impacts through the same body-part pipeline
 * as gunfire.
 * <p>
 * Without this, area damage bypassed the whole armour model: it went straight to vanilla
 * health, so a Warrior's AV2 body would ricochet rifle rounds but take full damage from a
 * nearby grenade. In HD2 both go through the same part system, and explosions in particular
 * are <b>100% durable damage</b> - which is exactly why explosives are the answer to
 * armoured parts.
 * <p>
 * Generic over {@link TerminidEntity} rather than a specific creature. The previous version
 * tested {@code instanceof WarriorEntity}, which meant every future Terminid would silently
 * have been immune to the armour model until somebody remembered to edit this file.
 * <p>
 * Handled as a separate listener rather than folded into the gun handler because the trigger
 * is a different event: gunfire arrives via TaCZ's {@code EntityHurtByGunEvent}, area damage
 * via NeoForge's generic incoming-damage event.
 */
@EventBusSubscriber(modid = HD2Enemies.MOD_ID)
public final class AreaDamageHandler {

    /**
     * Explosion penetration, used for the blast's INNER ring and as the fallback when the
     * blast did not come from one of our own {@code BlastEntity} instances.
     * <p>
     * Set to 4 (heavy armour) by design decision - it exceeds a Warrior's AV2 body, so
     * explosives reliably hurt Terminids, but it is still below the top tiers so dedicated
     * anti-tank weapons remain the answer to the heaviest targets.
     * <p>
     * The outer-ring AP-1 rule <b>is</b> implemented - see {@link #explosionPenetration} and
     * {@link #OUTER_AP_FLOOR}. {@code GAP-EXPLOSION-OUTER-AP-001} is closed. (This comment
     * claimed the opposite for a while after the code landed; it was invisible for the same
     * reason the gap was - the Warrior's AV2 body penetrates either way, so nothing
     * observable changed until the Hive Guard's AV3+ armour existed to test it against.)
     */
    private static final int EXPLOSION_PENETRATION = 4;

    /**
     * Lowest penetration an outer-ring blast may fall to.
     * <p>
     * HD2 drops the outer ring by one level but floors it at 2 (light armour): an explosion
     * never becomes completely unable to scratch armour it was designed to defeat.
     */
    private static final int OUTER_AP_FLOOR = 2;

    /**
     * Fragment penetration.
     * <p>
     * Same 4 as the blast: FLAK is meant to clear a group, and fragments that bounced off the
     * same armour the explosion just penetrated would read as a bug.
     */
    private static final int SHRAPNEL_PENETRATION = 4;

    private AreaDamageHandler() {
    }

    /**
     * Applies one blast to every part it reaches, then zeroes the vanilla damage.
     * <p>
     * <b>Why the whole body and not the nearest part.</b> HD2's explosion damages every hitbox
     * the blast sphere touches, and each one transfers its own share to main health. Applying
     * the whole blast to a single part makes a heavy explosive roughly as effective as a
     * rifle round to that part. Measured on the EAT-411 (2500 centre, AP6) against a Behemoth:
     * one part transfers at most ~1000 to main, while the body as a whole sums to ~10,000
     * against 3000 main HP. The single-part version was reported as
     * "2500 的爆炸只能炸 1 签左右的血"; this is the fix.
     * <p>
     * <b>The centre damage is recovered from {@code amount}, not read from the blast.</b>
     * {@code BlastEntity} already scaled {@code amount} by the falloff to the creature's
     * bounding box, and the falloff is a known function of the radius, so dividing it back out
     * is exact and needs no new accessor on the weapon side. It also keeps the two sides from
     * ever disagreeing about which formula is authoritative - there is only one.
     */
    private static void applyBlastToEveryPartReached(
            LivingIncomingDamageEvent event, TerminidEntity terminid, BlastEntity blast,
            Vec3 origin, float amount, ServerPlayer attacker, KillCredit credit) {
        double r = Math.max(0.5D, blast.radius());
        double inner = blast.innerRadius();
        double entityDistance = TerminidHitResolver.distanceToBox(origin,
                terminid.getBoundingBox());
        float entityMultiplier = entityDistance <= inner ? 1.0F
                : (float) ((r - entityDistance) / (r - inner));
        // The creature is right at the edge of the blast: the per-part detail would be a
        // division by almost nothing. Fall through to the single-part path, which is what the
        // edge case has always done.
        if (entityMultiplier < 0.01F) {
            TerminidDamageContext ctx = TerminidDamageContext.explosion(attacker, amount,
                    explosionPenetration(blast, terminid, origin), origin,
                    credit == null ? null : credit.gunId());
            TerminidHitResolver.PartHitResult hit = terminid.resolveNearest(origin);
            if (hit.part() != null) {
                TerminidDamagePipeline.apply(terminid, hit.part(), ctx);
            }
            event.setCanceled(true);
            // 边缘退化路径也要上报 —— 目标可能正好被这一下打死。
            reportKillIfDied(terminid, attacker, credit, amount);
            return;
        }
        float centreDamage = amount / entityMultiplier;
        event.setCanceled(true);
        settleMultiPartBlast(terminid, origin, centreDamage, amount, r, inner,
                blast.penetration(), attacker, credit, "blast");
    }

    /**
     * Settles stratagem ground-fire DoT directly through the per-part
     * {@link TerminidDamagePipeline} using the patch's penetration and radius, without spawning
     * a {@link BlastEntity} per burning Terminid per second.
     */
    @SubscribeEvent
    public static void onGroundFireDamage(GroundFireDamageEvent event) {
        if (!(event.target() instanceof TerminidEntity terminid)) {
            return;
        }
        if (terminid.level().isClientSide || terminid.isDying() || !terminid.isAlive()) {
            event.markHandled();
            return;
        }
        float damage = event.damage();
        if (damage <= 0.0F) {
            event.markHandled();
            return;
        }
        event.markHandled();
        ServerPlayer attacker = event.owner() instanceof ServerPlayer sp ? sp : null;
        double r = Math.max(0.5D, event.radius());
        settleMultiPartBlast(terminid, event.origin(), damage, damage, r, r,
                event.penetration(), attacker, event.credit(), "ground_fire");
    }

    /**
     * Shared multi-part blast settlement core used by both {@link BlastEntity} impacts and
     * {@link GroundFireDamageEvent} DoT ticks so both follow the exact same AV, durable,
     * explosion-resistance, toMain, director-aggro, and KillFeed accounting rules.
     */
    static float settleMultiPartBlast(
            TerminidEntity terminid, Vec3 origin, float centreDamage, float reportedAmount,
            double r, double inner, int basePenetration, ServerPlayer attacker,
            KillCredit credit, String label) {
        // 内/外半径都要传：ExVM 用"在不在内半径"决定要不要做视线检测
        // （内半径绕过遮挡、外半径被身体挡住）。见 TerminidHitResolver 的长注释。
        var parts = terminid.resolveAllInRadius(origin, r, inner);
        float totalToMain = 0.0F;
        int hits = 0;
        boolean debugEnabled = HD2Enemies.logger().isDebugEnabled();
        StringBuilder detail = debugEnabled ? new StringBuilder() : null;
        for (TerminidHitResolver.PartHitResult hit : parts) {
            // A blast can finish the creature part-way through the list; the rest would be
            // damage applied to a corpse.
            if (terminid.isDying() || !terminid.isAlive()) {
                break;
            }
            double d = hit.distance();
            float m = d <= inner ? 1.0F : (float) ((r - d) / (r - inner));
            if (m <= 0.0F) {
                continue;
            }
            int ap = d <= inner ? basePenetration
                    : Math.max(OUTER_AP_FLOOR, basePenetration - 1);
            TerminidDamageContext ctx = TerminidDamageContext.explosion(attacker,
                    centreDamage * m, ap, origin, credit == null ? null : credit.gunId());
            TerminidDamagePipeline.HitResult res =
                    TerminidDamagePipeline.apply(terminid, hit.part(), ctx);
            if (res.dealt() <= 0.0F) {
                continue;
            }
            hits++;
            totalToMain += res.toMain();
            if (detail != null && detail.length() < 400) {
                detail.append(String.format(" %s d=%.2f m=%.2f ap=%d ->%.0f/+%.0f",
                        hit.part().id(), d, m, ap, res.dealt(), res.toMain()));
            }
        }
        if (debugEnabled) {
            HD2Enemies.logger().debug(
                    "[HD2Enemies] {} on {}: centre={} r={} inner={} -> {} part(s) hit,"
                            + " toMain total={}{}",
                    label, terminid.definition().speciesId().getPath(), String.format("%.0f", centreDamage),
                    String.format("%.1f", r), String.format("%.1f", inner), hits,
                    String.format("%.0f", totalToMain), detail);
        }
        if (attacker != null && totalToMain > 0.0F
                && terminid.level() instanceof ServerLevel level) {
            var director = com.myhd2.hd2enemies.combat.director.TerminidCombatDirectors
                    .peek(level);
            if (director != null) {
                director.onMemberDamaged(terminid.getUUID(), attacker, totalToMain);
            }
        }
        // 这一条爆炸可能就是把目标打死的那一下 —— 上报给击杀计数器。
        reportKillIfDied(terminid, attacker, credit, reportedAmount);
        return totalToMain;
    }

    /**
     * 把一次**已经造成死亡**的结算报给 TaCZ 的击杀计数器。
     * <p>
     * <b>为什么需要这个抽出来的方法。</b> 上报原来只写在"单部位"那条分支上
     * （{@code onIncomingDamage} 的末尾），而 {@link BlastEntity} 的伤害走的是
     * {@link #applyBlastToEveryPartReached} 并且**提前 {@code return}** ——
     * 于是**我们自己的爆炸**（HD2 武器的爆炸段、以及**全部**战备载荷）
     * 打死的东西**一个都不上报**。实测反馈：
     * 「轨道战备的击杀数还是没统计，炸死一堆一个不显示」。
     * <p>
     * 抽成一处是为了让三条出口（爆炸多部位 / 爆炸边缘退化 / 单部位）都经过它 ——
     * 原来就是"每个出口各自记得补一次"，而爆炸那两个出口漏了。
     * <p>
     * <b>为什么"恰好一次"仍然成立。</b> 本 handler 开头对"已经在死的"目标直接
     * {@code return}（见 {@code onIncomingDamage} 的 {@code terminid.isDying()} 检查），
     * 所以只有**致命那一下**会走到这里；同一次爆炸里后面的部位在循环中也会因为
     * {@code isDying()} 提前 break。TaCZ 自己也不会重复计 —— 它只对"弹丸直接命中的
     * 那个实体、在命中的那一 tick"上报。
     *
     * @param amount 上报给计数器显示的伤害数字（与单部位那条路径用的是同一个量）
     */
    private static void reportKillIfDied(TerminidEntity terminid, ServerPlayer attacker,
                                         KillCredit credit, float amount) {
        if (attacker == null || credit == null || credit.isEmpty() || !terminid.isDying()) {
            return;
        }
        if (terminid.level() instanceof ServerLevel level) {
            KillFeed.report(level, terminid, attacker, credit, amount, false);
        }
    }

    /**
     * Penetration for one explosion victim, based on where it sits in the blast.
     * <p>
     * Generic over {@link TerminidEntity} on purpose - the rule is a property of explosions,
     * not of any one species, so it must not be written as a per-creature branch.
     * <p>
     * The inner/outer boundary is taken from the blast itself rather than recomputed, so the
     * penetration break and the damage break always fall at the same distance. If they
     * disagreed, a target could take reduced penetration while still taking full damage,
     * which reads as a bug and is very hard to see.
     *
     * @return the blast's centre AP, or one less when the victim is in the outer ring
     */
    private static int explosionPenetration(BlastEntity blast, TerminidEntity terminid,
                                            Vec3 origin) {
        int base = EXPLOSION_PENETRATION;
        if (blast == null) {
            // Not one of ours (TNT, a creeper, another mod): keep the previous fixed value so
            // behaviour for everything else is unchanged.
            return base;
        }
        base = blast.penetration();
        double innerRadius = blast.innerRadius();
        // Same measurement the damage falloff uses - distance to the victim's BOX, not to its
        // centre. The two MUST agree: the doc comment above promises the penetration break and
        // the damage break fall at the same distance, and measuring one to the centre and the
        // other to the surface would silently break that promise on every creature taller than
        // a player. (It also made the effective blast radius look far smaller than it is - a
        // Hive Guard's box centre is ~1.5 blocks up, which ate most of a 2.5-block radius.)
        double distance = TerminidHitResolver.distanceToBox(origin, terminid.getBoundingBox());
        if (distance <= innerRadius) {
            return base;
        }
        int outer = Math.max(OUTER_AP_FLOOR, base - 1);
        HD2Enemies.logger().debug(
                "[HD2Enemies] explosion outer ring: baseAP={} distance={} inner={} "
                        + "effectiveAP={} targetAV={}",
                base, String.format("%.2f", distance), String.format("%.2f", innerRadius),
                outer, terminid.definition().part("body") == null ? -1
                        : terminid.definition().part("body").armor());
        return outer;
    }

    /**
     * True when this explosion is the GunPack's own blast for a weapon whose HD2 definition
     * carries its own explosion - i.e. a blast our own {@code BlastEntity} already replaces.
     * <p>
     * Both blasts fire on the same hit: TaCZ explodes the round, and
     * {@code ImpactExplosionHandler} arms the HD2 one. Both are tagged {@code IS_EXPLOSION}, so
     * without this the creature takes two explosions - and the one the player notices is the
     * GunPack's, because the HD2 blast used to be the missing one. Reported as "a non-direct
     * hit still does not do 2000+": the EAT-411's GunPack blast (400 damage, 35 blocks) was
     * reaching the creature while the HD2 blast was never armed at all.
     * <p>
     * Only TaCZ ROUND explosions are considered. Our own blast, TNT, creepers and anything from
     * another mod are left alone - for a weapon with no HD2 definition the GunPack blast IS the
     * explosion, and it must keep working.
     */
    private static boolean supersededByHd2Blast(DamageSource source) {
        // TaCZ's ProjectileExplosion is an Explosion, not an Entity, so the damage source's
        // direct entity is the ROUND itself. Our own BlastEntity is an Entity and never a
        // bullet, so the instanceof below already separates the two cases.
        if (!(source.getDirectEntity() instanceof EntityKineticBullet bullet)) {
            return false;
        }
        ResourceLocation gunId = bullet.getGunId();
        if (gunId == null) {
            return false;
        }
        return com.myhd2.hd2weapons.data.HD2WeaponRegistry.get(gunId)
                .map(com.myhd2.hd2weapons.data.HD2WeaponDefinition::explodesOnImpact)
                .orElse(false);
    }

    @SubscribeEvent
    public static void onIncomingDamage(LivingIncomingDamageEvent event) {
        if (!(event.getEntity() instanceof TerminidEntity terminid)) {
            return;
        }
        if (terminid.level().isClientSide || terminid.isDying()) {
            return;
        }

        DamageSource source = event.getSource();
        float amount = event.getAmount();
        if (amount <= 0.0F) {
            return;
        }

        Vec3 origin = source.getSourcePosition();
        if (origin == null && source.getDirectEntity() != null) {
            origin = source.getDirectEntity().position();
        }
        if (origin == null) {
            origin = terminid.position();
        }
        ServerPlayer attacker = source.getEntity() instanceof ServerPlayer sp ? sp : null;

        // A direct impact carries its own contact and credit. Explosions and fragments
        // still read credit from the entity that delivered the damage.
        DirectImpactDamageSource impact = source instanceof DirectImpactDamageSource direct ? direct : null;
        KillCredit credit = impact != null ? impact.killCredit()
                : source.getDirectEntity() instanceof KillCreditSource sourceCredit
                        ? sourceCredit.killCredit() : null;
        BlastEntity blast = source.getDirectEntity() instanceof BlastEntity b ? b : null;

        TerminidDamageContext context;
        TerminidHitResolver.PartHitResult meleeHit = null;
        if (source instanceof GunMeleeDamageSource melee && attacker != null) {
            // TaCZ already confirmed this creature. Aim selects a part, with the nearest
            // exposed part as fallback for a target caught by the edge of the melee cone.
            origin = attacker.getEyePosition();
            meleeHit = terminid.resolveHit(origin, origin, attacker.getLookAngle());
            credit = melee.killCredit();
            context = new TerminidDamageContext(attacker, credit.gunId(), amount,
                    GunMeleeDamageSource.DURABLE, GunMeleeDamageSource.PENETRATION,
                    TerminidDamageContext.Kind.MELEE, origin, null, meleeHit.precision(), "gun_melee");
        } else if (impact != null) {
            context = TerminidDamageContext.impact(attacker, amount, impact.durableDamage(amount),
                    impact.penetration(), origin, credit.gunId());
        } else if (source.is(DamageTypeTags.IS_EXPLOSION)) {
            // An HD2 explosive weapon's GunPack ALSO explodes - the EAT-411's is 400 damage
            // over a THIRTY-FIVE block radius. That blast is not the HD2 one: the HD2 numbers
            // live in the weapon's definition and are delivered by our own BlastEntity, which
            // ImpactExplosionHandler arms for entity AND terrain hits.
            //
            // Letting the GunPack blast through as well would double-count, and worse, the
            // GunPack number is the one the player would actually see - which is exactly what
            // was reported ("a non-direct hit still does not do 2000+"): the 400/35 blast was
            // reaching the creature from across the field while the HD2 blast was not armed.
            if (supersededByHd2Blast(source)) {
                event.setCanceled(true);
                return;
            }
            // HD2: explosion damage is entirely durable damage, and the penetration depends on
            // how far from the centre the target is - full AP inside the inner radius, one
            // less outside it (never below OUTER_AP_FLOOR).
            //
            // GAP-EXPLOSION-OUTER-AP-001. This was invisible until now because the Warrior's
            // body is AV2 and every blast we fire has AP4+: the outer ring still penetrated,
            // so both rings behaved identically. It only becomes observable against AV3+
            // armour, which is what the Hive Guard is for.
            //
            // ⚠️ And a blast hits EVERY part it can reach, not just the nearest one. See
            // applyBlastToEveryPartReached() - picking one part threw away the sum that makes
            // a big explosive lethal, and that was reported as "2500 的爆炸只能炸 1 签左右的血".
            if (blast != null) {
                applyBlastToEveryPartReached(event, terminid, blast, origin, amount, attacker,
                        credit);
                return;
            }
            int penetration = explosionPenetration(null, terminid, origin);
            context = TerminidDamageContext.explosion(attacker, amount, penetration, origin,
                    credit == null ? null : credit.gunId());
        } else if (source.getDirectEntity() instanceof ShrapnelEntity shrapnel) {
            // Fragments carry per-entity penetration (FLAK defaults to AP4; frag grenades set AP3).
            context = TerminidDamageContext.shrapnel(attacker, amount,
                    shrapnel.penetration(), origin);
        } else {
            return;
        }

        // A confirmed contact can name the exact part. Area damage and non-multipart
        // contacts resolve the part nearest to their source position.
        var part = meleeHit != null ? meleeHit.part()
                : impact != null && impact.hitbox() instanceof TerminidPartEntity contacted
                && contacted.getParent() == terminid ? contacted.part() : terminid.resolveNearest(origin).part();
        if (part == null) {
            if (meleeHit != null) event.setCanceled(true);
            return;
        }
        boolean podPlate = context.kind() == TerminidDamageContext.Kind.IMPACT
                && context.weaponId() != null && "hd2mission".equals(context.weaponId().getNamespace())
                && "hellpod_impact".equals(context.weaponId().getPath())
                && ("torso_armor".equals(part.id()) || "rear_armor".equals(part.id()));
        String plateBone = null;
        if (podPlate) {
            // Carry the side through the shared HP pool. A later pod that hits an already
            // depleted shell strikes exposed tissue instead of a zero-HP proxy or the head.
            boolean rear = "rear_armor".equals(part.id());
            double modelX = -terminid.worldToLocal(origin).x;
            String prefix = terminid instanceof com.myhd2.hd2enemies.entity.terminid.BileTitanEntity
                    ? "backplate2" : rear ? "shield4" : "shield1";
            plateBone = prefix + (modelX < 0 ? "_r_shell" : "_l_shell");
            var core = terminid.definition().part("core");
            if (terminid.isPartBroken(part) && core != null) part = core;
            terminid.notePartHit(part);
        }
        TerminidDamagePipeline.HitResult result =
                TerminidDamagePipeline.apply(terminid, part, context, plateBone);
        if (podPlate) {
            HD2Enemies.logger().debug("[pod-plate] id={} surface={} part={} dealt={} mask={} bleeding={} pool={}",
                    terminid.getId(), plateBone, part.id(), result.dealt(),
                    Long.toHexString(terminid.visualMask()), terminid.isBleeding(), terminid.bleedRemaining());
        }

        // The part pipeline owns the number now; letting vanilla apply the original amount
        // as well would double-count.
        if (meleeHit != null || result.dealt() <= 0.0F) {
            // The hit was consumed in full or ricocheted completely: cancel so vanilla never applies knockback.
            event.setCanceled(true);
        } else {
            event.setAmount(0.0F);
        }

        if (terminid.level() instanceof ServerLevel level) {
            if (result.dealt() > 0.0F && attacker != null) {
                var director = com.myhd2.hd2enemies.combat.director.TerminidCombatDirectors
                        .peek(level);
                if (director != null) {
                    director.onMemberDamaged(terminid.getUUID(), attacker, result.dealt());
                }
            }
            // ---- kill credit ------------------------------------------------
            // An explosion that kills used to be invisible to TaCZ's kill counter, and it
            // could not be fixed where kills are normally attributed: the creature dies
            // inside the pipeline above, which ends in TerminidEntity#killFromDamage ->
            // die(damageSources().generic()), so by the time LivingDeathEvent fires the
            // weapon is gone. This is the last point at which both the death and the blast
            // (which carries the weapon) are in hand.
            //
            // Exactly once by construction: this handler returns early for an entity that is
            // already dying, so only the hit that actually caused the death reports - and
            // TaCZ's own attribution cannot double it either, because it only ever fires for
            // the entity its round hit directly, on the tick the round hit it.
            //
            // ⚠️ 这里原来是一段**内联**的判断，而 BlastEntity 那条路提前 return 了，
            // 所以"我们自己的爆炸"根本没走到这儿。现在三条出口都调 reportKillIfDied。
            reportKillIfDied(terminid, attacker, credit, amount);
        }
        // Task section 114 / gated on hot combat trace toggle (default DEBUG).
        if (com.myhd2.hd2core.debug.CombatTrace.combat()) {
            HD2Enemies.logger().info(
                    "[HD2Enemies] {} hit {} part={} src={} amount={} pen={} av={} dist={} "
                            + "mul={} -> {}",
                    meleeHit != null ? "melee" : impact == null ? "area" : "impact",
                    terminid.debugName(), part.id(), context.sourceLabel(), amount,
                    context.penetration(), part.armor(),
                    String.format("%.2f",
                            TerminidHitResolver.distanceToBox(origin, terminid.getBoundingBox())),
                    String.format("%.2f", result.penMultiplier()), result.dealt());
        } else if (HD2Enemies.logger().isDebugEnabled()) {
            HD2Enemies.logger().debug(
                    "[HD2Enemies] {} hit {} part={} src={} amount={} pen={} av={} dist={} "
                            + "mul={} -> {}",
                    meleeHit != null ? "melee" : impact == null ? "area" : "impact",
                    terminid.debugName(), part.id(), context.sourceLabel(), amount,
                    context.penetration(), part.armor(),
                    String.format("%.2f",
                            TerminidHitResolver.distanceToBox(origin, terminid.getBoundingBox())),
                    String.format("%.2f", result.penMultiplier()), result.dealt());
        }
    }
}
