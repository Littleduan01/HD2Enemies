package com.myhd2.hd2enemies.entity.terminid;

import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.data.TerminidPartDefinition;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.entity.MeleeWindup;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.MeleeAttackGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.ai.goal.WaterAvoidingRandomStrollGoal;
import net.minecraft.world.entity.ai.goal.target.HurtByTargetGoal;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import software.bernie.geckolib.animatable.GeoEntity;
import software.bernie.geckolib.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.animation.AnimatableManager;
import software.bernie.geckolib.animation.AnimationController;
import software.bernie.geckolib.animation.AnimationState;
import software.bernie.geckolib.animation.PlayState;
import software.bernie.geckolib.animation.RawAnimation;
import software.bernie.geckolib.util.GeckoLibUtil;

import java.util.UUID;

/**
 * Terminid Warrior - the first production MyHD2 enemy.
 * <p>
 * <b>What is left in this class after E.</b> Only what is genuinely Warrior:
 * its animation set, its locomotion decision, its crawl variants, its last-stand frenzy,
 * its claw attack (arc, side selection, friendly-fire sweep), its reinforcement call and its
 * gore. Everything generic - body parts, armour, penetration, the durable blend, overkill
 * bursting, stagger timers, the death hold, faction rejection, group membership, hit
 * resolution - now lives in {@link TerminidEntity} and the combat/data packages.
 * <p>
 * The practical measure of whether that split worked: a Scavenger should need a model, an
 * animation set, a JSON file, this class's <i>shape</i> minus the Warrior-specific halves,
 * and nothing else. If it needs a copy of the damage formula, the split failed.
 * <p>
 * Animation is split into three controllers (task section 18) instead of one giant if/else:
 * <ul>
 *     <li>locomotion - idle / walk / run / crawl, continuous</li>
 *     <li>action     - attack_left / attack_right / call_reinforcement, triggered</li>
 *     <li>damage     - stagger / leg or head destroyed / death, triggered</li>
 * </ul>
 * The server is authoritative for everything except pure visuals.
 */
public class WarriorEntity extends TerminidEntity implements GeoEntity {

    // ------------------------------------------------------------------ species identity

    /** Stable id; must match the JSON's {@code speciesId} and the registration in HD2Entities. */
    public static final ResourceLocation SPECIES =
            ResourceLocation.fromNamespaceAndPath("hd2enemies", "warrior");

    /**
     * Part ids this species declares. Strings rather than enum constants because parts are
     * data now - a species that has no claws simply never looks one up, and the compiler no
     * longer has to know about every creature in the roster.
     */
    private static final String HEAD = "head";
    private static final String CLAW_LEFT = "claw_left";
    private static final String CLAW_RIGHT = "claw_right";

    // MOVEMENT_TAG / FRONT_LEG_TAG used to be redeclared here. They are public on
    // TerminidEntity, and the shadowing copies are how the Warrior quietly drifted out of
    // sync with the shared crawl gate.

    @Override
    public ResourceLocation speciesId() {
        return SPECIES;
    }

    // ------------------------------------------------------------------ animation names

    /** Animation names must match warrior.animation.json exactly. */
    private static final RawAnimation IDLE =
            RawAnimation.begin().thenLoop("animation.warrior.idle");
    private static final RawAnimation WALK =
            RawAnimation.begin().thenLoop("animation.warrior.walk");
    private static final RawAnimation RUN =
            RawAnimation.begin().thenLoop("animation.warrior.run");
    /** Used instead of walk/run once any leg is destroyed. */
    private static final RawAnimation CRAWL =
            RawAnimation.begin().thenLoop("animation.warrior.crawl");
    /** Crawl variant for a destroyed FRONT leg - the chest is on the floor. */
    private static final RawAnimation CRAWL_FRONT =
            RawAnimation.begin().thenLoop("animation.warrior.crawl_front");
    /** Last-stand frenzy loop, used while enraged. */
    private static final RawAnimation ENRAGE =
            RawAnimation.begin().thenLoop("animation.warrior.enrage");

    /**
     * Play the IMPORTED Helldivers 2 clips instead of the hand-authored ones.
     * <p>
     * Warrior-only on purpose: the two other species keep their hand-authored set, so this
     * flag is the whole blast radius of the port.
     * <p>
     * The idle is one of the few HD2 clips whose real name survived - filediver's hashlist
     * resolved `cha_warrior.animations.locomotion.idle` but not walk or run, so those were
     * picked out of the hash pile by `tools/pipeline/hd2_clip_features.py` on measured
     * behaviour instead: a clean loop (last frame lands back on the first) plus strongly
     * anti-phase left/right forelegs.
     * <p>
     * It was left off after the first attempt because the imported clips looked wrong in
     * game - a permanently raised rear. That turned out to be the clips being RIGHT: HD2's
     * own idle sits 33.8 deg of root pitch away from the bind pose, nose down, which reads
     * as a raised rear. See the CONVENTIONS comment in hd2_anim_import.py for the four
     * structural checks that settled it. The clips themselves were never the problem and
     * have not been re-imported - only this switch changed.
     */
    public static boolean USE_HD2_ANIMS = true;

    // ------------------------------------------------------------------ slope variants
    //
    // HD2 ships most roles as a FAMILY of clips, one per ground slope - the creature's body
    // rolls to match the terrain. The Warrior's 226 clips are largely these variants, which
    // is why 23 of them are labelled 待機 and 12 走路: they are the same stance at different
    // angles, not 23 different idles.
    //
    // This is what made the ported Warrior look broken. The clips first wired here were
    // picked by eye from the browser, and the eye cannot tell a slope variant from a flat
    // one without a reference - the user spotted it first ("those tilted animations are for
    // the Warrior on slopes"), and the tilt is measurable: the right-left side height
    // difference at rest, which for a bilaterally symmetric creature should be ~0.
    //
    //     hand-authored idle (known good)      -0.5 units
    //     HD2 idle first wired here             -4.5   <- a slope variant
    //     HD2 walk first wired here            +14.2   <- a steep one; this is the "claws
    //                                                     held up" the user reported
    //     HD2 reinforcement call               -23.4   <- and there is only ONE call clip,
    //                                                     so it has no flat version at all
    //
    // Every clip below was re-picked as the flattest of its labelled family. The metric is
    // measured inside our own frame, so unlike the earlier attempts it is comparing like
    // with like. Reproduce with `tools/pipeline` and `hd2_clip_labels/warrior.json`.

    /** 待機. Flattest of 23 candidates (family spans -10.5 to +6.7 units of roll). */
    private static final RawAnimation HD2_IDLE = RawAnimation.begin()
            .thenLoop("animation.warrior.0xeb54f68a7fb21ecf");
    /**
     * 走路. Flattest of 12 (family spans -25.9 to +12.3).
     * <p>
     * The user's selection file picked {@code 0x34dbe04fd16c3e2a} here, which measures +14.2
     * - a steep slope walk, and the cause of "the claws are held up while it walks". The
     * selection file is otherwise still the authority on WHICH ROLE a clip is; it just could
     * not say which member of the family is the flat one.
     */
    private static final RawAnimation HD2_WALK = RawAnimation.begin()
            .thenLoop("animation.warrior.0x3a4c47e510f2e37e");
    /** 跑. Flattest of 11 (family spans -14.1 to +7.1). */
    private static final RawAnimation HD2_RUN = RawAnimation.begin()
            .thenLoop("animation.warrior.0xacd71382fdd3d481");
    /**
     * 冲刺 - the charge used by the dash state.
     * <p>
     * Enrage is a LOCOMOTION state in this mod rather than a triggered one, so this loops.
     * Flattest of 6 (family spans -9.0 to +8.6).
     */
    private static final RawAnimation HD2_CHARGE = RawAnimation.begin()
            .thenLoop("animation.warrior.0x31be59448c3603d2");

    /**
     * 原地转弯 - left and right. Loops, because the entity stays in this state for as long
     * as it keeps turning, which may be longer or shorter than the clip.
     * <p>
     * Left is the flattest of 12 (+0.03). Right has no flat member at all - the best of its
     * 4 is -4.7 - so this is the least-tilted available rather than a good one.
     */
    private static final RawAnimation HD2_TURN_LEFT = RawAnimation.begin()
            .thenLoop("animation.warrior.0x929470c035f9ff4f");
    private static final RawAnimation HD2_TURN_RIGHT = RawAnimation.begin()
            .thenLoop("animation.warrior.0xe953cb51a667ce01");

    /** 出土 - played once when this Warrior arrives as a breach reinforcement (-0.79). */
    private static final RawAnimation HD2_EMERGE = RawAnimation.begin()
            .thenPlay("animation.warrior.0xeb4c689b94bbe675");

    /**
     * 爪击 - three imported swings, cycled so a fight does not read as one looping clip.
     * <p>
     * All three are the user's picks, not a feature score. `hd2_clip_pick.py` scores 25% on
     * this role against the 163 hand labels, and the one time it was trusted it put a
     * turn-in-place in this slot - so the picking is done by eye and this list is DATA.
     * <p>
     * There is no left/right pairing to preserve. Comparing all 14 clips labelled 爪击
     * against each other for a mirrored pair gives a best mirror fit of 42.7 deg against
     * 38.4 deg for the identity reading - no pair is mirrored, they are distinct swings.
     * The side-based choice in the attack code still runs, so a destroyed claw still
     * suppresses the swing; it just no longer selects the clip.
     */
    private static final String[] HD2_ATTACK_KEYS = {
            "0x200b6a13c59f6483", "0x9bb9b664e2e57982", "0x17fbf8b0f1b951a8",
    };
    /**
     * 死亡 - three imported clips, cycled for the same reason.
     * <p>
     * Note these are the three FLATTEST of the six, but the family's best is still +1.7 and
     * the other two are -5.6 and -7.7: the death family has no properly flat member. A death
     * rolls as it falls anyway, so the start-pose tilt is a weaker signal here than for the
     * locomotion roles - but it is worth knowing this one is the least clean.
     */
    private static final String[] HD2_DEATH_KEYS = {
            "0x40714d8f1d88ba5c", "0x107d3a97a0269b08", "0x1d5aefaa00af9dcd",
    };
    /** 硬直. Flattest of 5 (+0.04). */
    private static final String HD2_STAGGER_CLIP = "animation.warrior.0x3d2a246d4b093534";
    private static final String FALLBACK_STAGGER_CLIP = "animation.warrior.stagger";
    /** 呼叫增援. */
    private static final RawAnimation HD2_CALL = RawAnimation.begin()
            .thenPlay("animation.warrior.0x0efbc658c42ac09e");
    /**
     * 爬行.
     * <p>
     * {@link #HD2_CRAWL_FRONT} is deliberately left hand-authored: the base crawl is a
     * general drag, while {@code crawl_front} exists for one specific case - a destroyed
     * FRONT leg, chest on the floor - and HD2 has no clip that says "front leg gone"
     * rather than "dragging". Swapping in the general crawl there would lose the
     * distinction the hand-authored clip was made for.
     */
    private static final RawAnimation HD2_CRAWL = RawAnimation.begin()
            .thenLoop("animation.warrior.0xb8c01c6e33ac5c09");

    /**
     * Trigger names for the cycled imported variants, in the same order as the key arrays.
     * <p>
     * The names are stable and the CLIP behind them is what changes, so nothing outside this
     * file needs to know the port is on. A hand-made fallback is registered for every name so
     * the mapping is never dangling - the unused ones are simply never triggered.
     */
    private static final String[] HD2_DEATH_TRIGGERS = {"death", "death_2", "death_3"};

    /** Cycles the imported variants so repeated swings and deaths do not read as a loop. */
    private int hd2AttackCycle;
    private int hd2DeathCycle;

    public record MeshDamagePose(String clip, long startTick) {}

    private MeshDamagePose meshDamagePose;

    /** A one-shot {@link RawAnimation} for an imported key (no {@code animation.warrior.}). */
    private static RawAnimation hd2OneShot(String key) {
        return RawAnimation.begin().thenPlay("animation.warrior." + key);
    }

    private static String deathClip(int variant) {
        return USE_HD2_ANIMS ? "animation.warrior." + HD2_DEATH_KEYS[variant] : "animation.warrior.death";
    }

    private static String staggerClip() {
        return USE_HD2_ANIMS ? HD2_STAGGER_CLIP : FALLBACK_STAGGER_CLIP;
    }

    /** Movement speed during the last-stand frenzy - a charge, not a walk. */
    private static final double ENRAGE_SPEED = 0.70D;

    /** Attack speed during the frenzy (baseline is 4.0) - a flurry of claw strikes. */
    private static final double ENRAGE_ATTACK_SPEED = 9.0D;

    /**
     * Render scale for the whole rig.
     * <p>
     * The Warrior was reading as too small next to a player. The renderer scales the model
     * by this and {@code hitTransform.scale} in the JSON must agree - the hit resolver
     * divides world offsets by that value, so a mismatch makes every shot read as BODY.
     * {@link #onDefinitionApplied} warns when the two drift apart.
     */
    public static final double MODEL_SCALE = 1.5D;

    // ------------------------------------------------------------------ species state

    public static final String[] HD2_LOCO_CLIPS = {
            "animation.warrior.0xeb54f68a7fb21ecf",
            "animation.warrior.0x3a4c47e510f2e37e",
            "animation.warrior.0xacd71382fdd3d481",
            "animation.warrior.0x929470c035f9ff4f",
            "animation.warrior.0xe953cb51a667ce01",
            "animation.warrior.0x31be59448c3603d2"
    };
    public static final String[] LOOP_CLIP_NAMES = {
            "animation.warrior.0xb8c01c6e33ac5c09",
            "animation.warrior.crawl",
            "animation.warrior.crawl_front",
            HD2_LOCO_CLIPS[0], HD2_LOCO_CLIPS[1], HD2_LOCO_CLIPS[2],
            HD2_LOCO_CLIPS[3], HD2_LOCO_CLIPS[4]
    };

    /** Debug override: 0 = none, 1 = idle, 2 = walk, 3 = run, 4 = crawl, 5 = crawl_front. */
    private static final EntityDataAccessor<Integer> DATA_LOCO_OVERRIDE =
            SynchedEntityData.defineId(WarriorEntity.class, EntityDataSerializers.INT);

    /**
     * True while the last-stand frenzy is running.
     * <p>
     * Synced because the animation controller that picks the frenzy clip runs on the CLIENT;
     * a plain server field would leave the client playing walk/run.
     */
    private static final EntityDataAccessor<Boolean> DATA_ENRAGED =
            SynchedEntityData.defineId(WarriorEntity.class, EntityDataSerializers.BOOLEAN);

    private static final int LOCO_IDLE = 0;
    private static final int LOCO_WALK = 1;
    private static final int LOCO_RUN = 2;
    /** Rotating on the spot without going anywhere - HD2 carries these as their own clips. */
    private static final int LOCO_TURN_LEFT = 3;
    private static final int LOCO_TURN_RIGHT = 4;
    /**
     * The dash lunge. Kept separate from the enrage frenzy on purpose: enrage is a
     * last-stand state that changes speed AND attack rate for as long as it lasts, while a
     * dash is a 0.6 s burst that any healthy Warrior can use to close a gap.
     */
    private static final int LOCO_CHARGE = 5;
    /**
     * Yaw change in degrees within one tick that counts as a deliberate turn rather than
     * steering noise. A tick is 50 ms, so 3 deg/tick is a full turn in about two seconds -
     * below that is a mob adjusting its heading while walking, above it is turning to face
     * something. Tunable; this is the one number to change if turns feel trigger-happy.
     */
    private static final float TURN_RATE_DEG = 3.0F;

    /** Server-side countdown for the forced-locomotion debug override. */
    private int locoOverrideTicks = 0;

    /**
     * MOVEMENT_SPEED captured the first time it is needed.
     * <p>
     * Leg damage scales from this instead of a hardcoded 0.30, so the balance value in
     * {@code HD2Entities} stays the single source of truth.
     */
    private double baseMovementSpeed = -1.0D;

    /** Ticks left in the last-stand frenzy; > 0 means enraged. */
    private int enrageTicks = 0;

    /** Set once per attack so the swing direction does not flip mid-animation. */
    private boolean nextAttackLeft = true;


    private final AnimatableInstanceCache cache = GeckoLibUtil.createInstanceCache(this);

    public WarriorEntity(EntityType<? extends Monster> type, Level level) {
        super(type, level);
        this.xpReward = 5;
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        // The base declares the dying flag, broken-part mask and locomotion state.
        super.defineSynchedData(builder);
        builder.define(DATA_LOCO_OVERRIDE, 0);
        builder.define(DATA_ENRAGED, false);
    }

    @Override
    public String activeLocomotionClip() {
        int loco = locomotionState();
        return loco >= 0 && loco < HD2_LOCO_CLIPS.length ? HD2_LOCO_CLIPS[loco] : HD2_LOCO_CLIPS[0];
    }

    @Override
    protected double collapsedMoveScale() {
        double scale = 0.20D;
        if (isEnraged()) {
            double base = getAttributeBaseValue(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED);
            double walk = net.minecraft.world.entity.ai.attributes.DefaultAttributes
                    .getSupplier(com.myhd2.hd2enemies.registry.HD2Entities.WARRIOR.get())
                    .getBaseValue(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED);
            if (base > walk) {
                double ratio = walk / base;
                scale *= onGround() ? ratio * ratio : ratio;
            }
        }
        return scale;
    }

    @Override
    public net.minecraft.world.entity.SpawnGroupData finalizeSpawn(
            net.minecraft.world.level.ServerLevelAccessor level,
            net.minecraft.world.DifficultyInstance difficulty,
            net.minecraft.world.entity.MobSpawnType spawnType,
            net.minecraft.world.entity.SpawnGroupData spawnGroupData) {
        net.minecraft.world.entity.SpawnGroupData data =
                super.finalizeSpawn(level, difficulty, spawnType, spawnGroupData);
        // Builds the part state (and applies the JSON's max health) before anything can hit us.
        partState();
        return data;
    }

    /**
     * Sanity check that the render scale the collision box was built with still matches the
     * JSON. They are two separate numbers by necessity - the box is fixed at entity-type
     * registration, before any resource reload - and the last time they disagreed, every
     * shot resolved to BODY.
     */
    @Override
    protected void onDefinitionApplied() {
        double jsonScale = hitTransform().scale();
        if (Math.abs(jsonScale - MODEL_SCALE) > 1.0E-6D) {
            HD2Enemies.logger().warn(
                    "[HD2Enemies] Warrior hitTransform.scale={} but MODEL_SCALE={} - the "
                            + "collision box and the hit volumes now disagree; fix the JSON "
                            + "or the constant",
                    jsonScale, MODEL_SCALE);
        }
    }

    // ------------------------------------------------------------------ tick

    @Override
    public void aiStep() {
        if (handleDyingFreeze()) {
            return;
        }
        // Rooted while staggering OR while calling for reinforcements.
        //
        // The call used to rely on setNoAi(true) + getNavigation().stop() alone, which
        // turned out not to be enough: setNoAi stops goals from *starting* and stops the
        // running ones, but anything that writes motion directly - a goal's tail end, a
        // knockback, residual path velocity - still slid the creature away mid-bellow.
        // Killing the horizontal velocity every tick is what the stagger path already does,
        // and it is the only version that actually holds the creature in place.
        boolean rooted = isStaggered();
        if (isCallingReinforcement()) {
            rooted = true;
            getNavigation().stop();
        }
        tickSpawnProtection();
        // The frenzy timer only runs on the server; the client just renders the flag.
        if (enrageTicks > 0 && !this.level().isClientSide && --enrageTicks == 0) {
            endEnrage();
        }
        if (rooted) {
            // Rooted: kill horizontal motion (knockback included) but keep the vertical
            // component, otherwise the entity would hang in the air while staggered.
            Vec3 v = getDeltaMovement();
            setDeltaMovement(0.0D, v.y, 0.0D);
        }
        super.aiStep();
        if (!this.level().isClientSide) {
            turnBodyTowardTarget();
            syncLocomotion();
        }
    }

    /** Degrees per tick the body turns while standing still. 6 deg/tick is ~3 s for a 180. */
    private static final float BODY_TURN_RATE_DEG = 6.0F;

    /**
     * Turn the BODY toward the target while standing still.
     * <p>
     * Without this the turn-in-place state is <b>unreachable</b>, and the reason is not
     * obvious: a vanilla mob standing still only rotates its HEAD. {@code LookControl}
     * writes {@code yHeadRot} and {@code xRot}; the body yaw ({@code yRot}) only moves when
     * something calls {@code setYRot}, which in vanilla is the navigation - i.e. only while
     * walking. So {@code yRot - yRotO} is ~0 for a stationary mob and the turn clips could
     * never fire, no matter how the threshold was tuned.
     * <p>
     * HD2's Terminids do turn their whole body to face a threat, so this is the behaviour the
     * clips were picked for, not an animation workaround.
     */
    private void turnBodyTowardTarget() {
        var target = this.getTarget();
        if (target == null || !target.isAlive()) {
            return;
        }
        if (this.getDeltaMovement().horizontalDistanceSqr() > 0.0016D) {
            return;   // already walking - the navigation owns the yaw
        }
        // MC yaw 0 faces +Z and the forward vector is (-sin, 0, cos), hence atan2(-dx, dz).
        float wanted = (float) Math.toDegrees(Math.atan2(
                -(target.getX() - this.getX()), target.getZ() - this.getZ()));
        float delta = net.minecraft.util.Mth.wrapDegrees(wanted - this.getYRot());
        float step = net.minecraft.util.Mth.clamp(delta,
                -BODY_TURN_RATE_DEG, BODY_TURN_RATE_DEG);
        if (Math.abs(step) < 0.05F) {
            return;
        }
        this.setYRot(this.getYRot() + step);
        // Keep the body and head locked to the new yaw, otherwise tickHeadTurn drags the
        // body back toward the old heading and the turn reads as a head twitch.
        this.yBodyRot = this.getYRot();
        this.setYHeadRot(this.getYRot());
    }

    // ------------------------------------------------------------------ movement penalty

    /**
     * Turns broken legs into an actual speed penalty (task section 44).
     * <p>
     * The attribute is adjusted rather than the per-tick velocity, so pathfinding, knockback
     * and the client's own prediction all agree on the new speed.
     * <p>
     * Called from the base whenever a part breaks; the thresholds come from the species'
     * {@code movementPenalty} table rather than a hardcoded "1 leg / 2+ legs", so a creature
     * with six legs can define its own.
     */
    @Override
    protected void onSpeciesPartDestroyed(TerminidPartDefinition part,
                                          TerminidPartDefinition.OnDestroyed effect) {
        switch (effect) {
            case DISABLE_ATTACK_LEFT, DISABLE_ATTACK_RIGHT -> {
                // Nothing to set: doHurtTarget reads the broken state directly, so a
                // destroyed claw stops swinging the moment the mask updates.
                HD2Enemies.logger().info(
                        "[HD2Enemies] {} attack disabled: {} destroyed",
                        debugName(), part.id());
            }
            case SLOW_MOVEMENT -> applyLegPenalty();
            default -> {
            }
        }
        // The leg-destroyed / head-destroyed clips are NOT triggered here any more.
        // TerminidEntity.onPartBroken calls playPartDestroyedAnimation() before this
        // method runs, and WarriorEntity answers it with legDestroyedTrigger() /
        // headDestroyedTrigger(). Leaving the old block here fired the SAME clip twice -
        // harmless-looking, but a triggered clip restarts on the second trigger, so the
        // pose visibly snapped back to frame 0 a moment after it began.
    }

    private void applyLegPenalty() {
        // A frenzied Warrior ignores leg damage: it is running on adrenaline, and scaling
        // here would overwrite the charge speed with the walking penalty.
        if (isEnraged()) {
            return;
        }
        var speed = this.getAttribute(
                net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED);
        if (speed == null) {
            return;
        }
        if (baseMovementSpeed < 0.0D) {
            baseMovementSpeed = speed.getBaseValue();
        }
        double target = baseMovementSpeed * movementMultiplier(MOVEMENT_TAG);
        if (Math.abs(speed.getBaseValue() - target) > 1.0E-4D) {
            speed.setBaseValue(target);
            HD2Enemies.logger().info(
                    "[HD2Enemies] legs broken={} -> movement speed {} (base {}) on {}",
                    brokenCountWithTag(MOVEMENT_TAG), String.format("%.3f", target),
                    String.format("%.3f", baseMovementSpeed), debugName());
        }
    }

    // ------------------------------------------------------------------ locomotion

    /**
     * Server-side locomotion decision, pushed to the client through entity data.
     * <p>
     * Detection deliberately runs on the SERVER: a client-side mob's
     * {@code getDeltaMovement()} is only refreshed by rare motion packets, so any threshold
     * on it is unreliable there. Chasing means run, wandering means walk, standing still
     * means idle (task section 18).
     */
    private void syncLocomotion() {
        if (dashTicks > 0) {
            dashTicks--;
        }
        if (locoOverrideTicks > 0 && --locoOverrideTicks == 0) {
            this.getEntityData().set(DATA_LOCO_OVERRIDE, 0);
            HD2Enemies.logger().info("[HD2Enemies] locomotion override cleared on {}",
                    debugName());
        }
        int next = computeLocomotion();
        int current = locomotionState();
        if (next != current) {
            setLocomotionState(next);
            // Logged on change only - never per tick (task section 62).
            if (HD2Enemies.logger().isDebugEnabled()) {
                HD2Enemies.logger().debug(
                        "[HD2Enemies] locomotion {} -> {} (speedSqr={} limb={} target={})",
                        LOCO_NAMES[current], LOCO_NAMES[next],
                        String.format("%.4f", this.getDeltaMovement().horizontalDistanceSqr()),
                        String.format("%.3f", this.walkAnimation.speed()),
                        this.getTarget() != null);
            }
        }
    }

    private static final String[] LOCO_NAMES =
            {"idle", "walk", "run", "turn_left", "turn_right", "charge"};

    /** Ticks left of a dash lunge; driven by {@code DashGoal}, counted down server-side. */
    private int dashTicks;

    public boolean isDashing() {
        return dashTicks > 0;
    }

    /** Start a dash for {@code ticks}. Re-entrant calls extend rather than stack. */
    public void beginDash(int ticks) {
        this.dashTicks = Math.max(this.dashTicks, ticks);
    }

    /**
     * End a dash now. Called by {@code DashGoal.stop()}, which also fires when the goal is
     * cancelled early - leaving this to expire would keep the charge clip playing while the
     * creature stands still.
     */
    public void endDash() {
        this.dashTicks = 0;
    }

    private int computeLocomotion() {
        if (com.myhd2.hd2enemies.climb.SurfaceClimb.active(this)) return LOCO_WALK;
        if (dashTicks > 0) {
            return LOCO_CHARGE;
        }
        double speedSqr = this.getDeltaMovement().horizontalDistanceSqr();
        boolean moving = speedSqr > 0.0016D || this.walkAnimation.speed() > 0.15F;
        if (!moving) {
            // Turning on the spot. `yRotO` is set at the top of each tick before the AI
            // steers, so `yRot - yRotO` is this tick's turn - exactly the quantity wanted,
            // and it is server-side state, so the client cannot disagree with it.
            //
            // Yaw increases clockwise seen from above, so a positive change is a right turn.
            float dyaw = net.minecraft.util.Mth.wrapDegrees(this.getYRot() - this.yRotO);
            if (dyaw > TURN_RATE_DEG) {
                return LOCO_TURN_RIGHT;
            }
            if (dyaw < -TURN_RATE_DEG) {
                return LOCO_TURN_LEFT;
            }
            return LOCO_IDLE;
        }
        return this.getTarget() != null ? LOCO_RUN : LOCO_WALK;
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Monster.createMonsterAttributes();
    }

    // ------------------------------------------------------------------ goals

    @Override
    protected void registerGoals() {
        this.goalSelector.addGoal(0, new com.myhd2.hd2enemies.entity.terminid.goal
                .GroupPatrolGoal(this));
        // The melee goal has to refuse while the creature is bellowing for reinforcements.
        //
        // setNoAi(true) was not enough on its own: Mob#setNoAi only flips
        // GoalSelector#canUse, and the selector's tick does not consult that flag for goals
        // that are ALREADY running - it only asks canContinueToUse(). A Warrior that was
        // mid-chase therefore kept pathing straight at the player through the whole 3-second
        // call, which is why "it still chases while calling" was reported.
        // Registered BEFORE the melee goal at the same priority: both claim MOVE, so the one
        // registered first wins while it can run, and the dash should be the thing that
        // interrupts an approach rather than the other way round.
        this.goalSelector.addGoal(1, new com.myhd2.hd2enemies.entity.terminid.goal.DashGoal(this));
        this.goalSelector.addGoal(1, new MeleeAttackGoal(this, 1.2D, false) {
            @Override
            public boolean canUse() {
                return !isCallingReinforcement() && super.canUse();
            }

            @Override
            public boolean canContinueToUse() {
                return !isCallingReinforcement() && super.canContinueToUse();
            }
        });
        this.goalSelector.addGoal(2, new WaterAvoidingRandomStrollGoal(this, 1.0D) {
            @Override
            public boolean canUse() {
                // A grouped Warrior patrols with its squad. Leaving the wander goal on would
                // fight GroupPatrolGoal and smear the formation apart.
                return !isGrouped() && super.canUse();
            }
        });
        this.goalSelector.addGoal(3, new LookAtPlayerGoal(this, Player.class, 8.0F));
        this.goalSelector.addGoal(4, new RandomLookAroundGoal(this));

        this.targetSelector.addGoal(1, new HurtByTargetGoal(this) {
            @Override
            public boolean canUse() {
                // Terminids never retaliate against each other (task section 69). The base
                // class also refuses same-faction targets at setTarget, so this is belt and
                // braces - but it stops the goal from even being selected.
                return !isSameFaction(getLastHurtByMob()) && super.canUse();
            }
        });
        this.targetSelector.addGoal(2, new NearestAttackableTargetGoal<>(this, Player.class, true) {
            @Override
            public boolean canUse() {
                // Target selection belongs to the group (task section 20): a grouped Warrior
                // must NOT pick its own target, or the squad would split across different
                // players. The director pushes the shared target down.
                return !isGrouped() && super.canUse();
            }
        });
    }

    /**
     * True when this Warrior may pick its own target.
     * <p>
     * Grouped Warriors never do - their target arrives from the director.
     */
    public boolean groupAllowsEngagement() {
        return !isGrouped();
    }

    /** The group this Warrior belongs to, or null. Server side only. */
    public com.myhd2.hd2enemies.combat.group.TerminidGroup group() {
        UUID id = groupId();
        if (id == null
                || !(this.level() instanceof net.minecraft.server.level.ServerLevel level)) {
            return null;
        }
        var director = com.myhd2.hd2enemies.combat.director.TerminidCombatDirectors.peek(level);
        return director == null ? null : director.groups().byId(id);
    }

    // ------------------------------------------------------------------ animation

    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
        controllers.add(new AnimationController<>(this, "locomotion", 5, this::locomotionController));
        controllers.add(new AnimationController<>(this, "action", 2, state -> PlayState.STOP)
                // The port cycles three imported swings; the hand-made set has two. The
                // third name therefore only ever resolves to something useful when the port
                // is on - the hand-made fallback is a placeholder, never triggered.
                .triggerableAnim("attack_left",
                        USE_HD2_ANIMS ? hd2OneShot(HD2_ATTACK_KEYS[0])
                                : RawAnimation.begin().thenPlay("animation.warrior.attack_left"))
                .triggerableAnim("attack_right",
                        USE_HD2_ANIMS ? hd2OneShot(HD2_ATTACK_KEYS[1])
                                : RawAnimation.begin().thenPlay("animation.warrior.attack_right"))
                .triggerableAnim("attack_3",
                        USE_HD2_ANIMS ? hd2OneShot(HD2_ATTACK_KEYS[2])
                                : RawAnimation.begin().thenPlay("animation.warrior.attack_left"))
                .triggerableAnim("call_reinforcement",
                        USE_HD2_ANIMS ? HD2_CALL
                                : RawAnimation.begin().thenPlay(
                                        "animation.warrior.call_reinforcement"))
                // Fired once when this Warrior arrives through a breach. The hand-made set
                // has no emergence clip, so the fallback is the call pose - which reads as
                // "it just arrived and is announcing itself", close enough to stand in.
                .triggerableAnim("emerge",
                        USE_HD2_ANIMS ? HD2_EMERGE
                                : RawAnimation.begin().thenPlay(
                                        "animation.warrior.call_reinforcement")));
        controllers.add(new AnimationController<>(this, "damage", 2, state -> PlayState.STOP)
                .triggerableAnim("stagger", RawAnimation.begin().thenPlay(staggerClip()))
                .triggerableAnim("head_destroyed",
                        RawAnimation.begin().thenPlay("animation.warrior.head_destroyed"))
                // One per leg: the hidden destroyed leg means the clip must show the
                // SURVIVING leg compensating, which is side-specific.
                .triggerableAnim("leg_destroyed_fl",
                        RawAnimation.begin().thenPlay("animation.warrior.leg_destroyed_fl"))
                .triggerableAnim("leg_destroyed_fr",
                        RawAnimation.begin().thenPlay("animation.warrior.leg_destroyed_fr"))
                .triggerableAnim("leg_destroyed_rl",
                        RawAnimation.begin().thenPlay("animation.warrior.leg_destroyed_rl"))
                .triggerableAnim("leg_destroyed_rr",
                        RawAnimation.begin().thenPlay("animation.warrior.leg_destroyed_rr"))
                // Hold the last frame while locomotion yields and the corpse remains in view.
                .triggerableAnim("death", RawAnimation.begin().thenPlayAndHold(deathClip(0)))
                .triggerableAnim("death_2", RawAnimation.begin().thenPlayAndHold(deathClip(1)))
                .triggerableAnim("death_3", RawAnimation.begin().thenPlayAndHold(deathClip(2))));
    }

    @Override
    protected void playDeathAnimation() {
        // Cycle the imported deaths. A group killed by one grenade would otherwise all fall
        // in the same pose on the same tick, which is the one time it is most obvious.
        int variant = USE_HD2_ANIMS ? Math.floorMod(this.hd2DeathCycle++, HD2_DEATH_TRIGGERS.length) : 0;
        triggerMeshDamagePose(HD2_DEATH_TRIGGERS[variant], deathClip(variant));
    }

    @Override
    protected void playStaggerAnimation() {
        triggerMeshDamagePose("stagger", staggerClip());
    }

    /** The last server-side death or stagger trigger for this entity. */
    public MeshDamagePose meshDamagePose() {
        return meshDamagePose;
    }

    private void triggerMeshDamagePose(String trigger, String clip) {
        if (!level().isClientSide()) {
            meshDamagePose = new MeshDamagePose(clip, level().getGameTime());
        }
        triggerAnim("damage", trigger);
    }

    /**
     * Locomotion never restarts the same animation - GeckoLib keeps the current one when the
     * same RawAnimation is returned again (task section 19).
     * <p>
     * Reads only synced state, so the client and the server always agree.
     */
    private PlayState locomotionController(AnimationState<WarriorEntity> state) {
        // The locomotion controller must YIELD while a one-shot clip owns the rig.
        //
        // This is why the death animation never appeared: this controller runs every frame
        // and unconditionally returned idle/walk/run, so GeckoLib kept overwriting the death
        // pose with the idle pose. The death clip was playing the whole time - it was just
        // being painted over. Same story for stagger, which is why a staggered Warrior looked
        // like it was simply standing still.
        //
        // Returning STOP leaves the bones to the triggered "damage" controller until it
        // finishes, at which point this controller picks the state back up.
        if (locomotionYields()) {
            return PlayState.STOP;
        }
        // Frenzy wins over everything else: a walk/run clip would cut the charge loop short.
        if (isEnraged()) {
            // Always the hand-authored frenzy clip. The imported 冲刺 belongs to the DASH
            // (LOCO_CHARGE) - the user asked for the two to be separate states rather than
            // the dash squatting in the frenzy slot.
            return state.setAndContinue(ENRAGE);
        }
        int override = this.getEntityData().get(DATA_LOCO_OVERRIDE);
        switch (override) {
            case 1 -> {
                return state.setAndContinue(IDLE);
            }
            case 2 -> {
                return state.setAndContinue(WALK);
            }
            case 3 -> {
                return state.setAndContinue(RUN);
            }
            case 4 -> {
                return state.setAndContinue(CRAWL);
            }
            case 5 -> {
                return state.setAndContinue(CRAWL_FRONT);
            }
            default -> {
            }
        }
        // With a leg shot off it can no longer stand, let alone walk or run - it drags itself
        // along on its claws instead.
        //
        // Delegated to the base helper rather than repeating the choice here: the Warrior
        // used to pick CRAWL / CRAWL_FRONT from its own constants, which meant the shared
        // crawl gate (and every later change to it) silently skipped this species.
        // Debug clip override wins over everything else - see TerminidEntity.DATA_DEBUG_CLIP.
        RawAnimation forced = forcedAnimation();
        if (forced != null) {
            state.getController().transitionLength(4);
            return state.setAndContinue(forced);
        }
        RawAnimation crawl = crawlClip();
        if (crawl != null) {
            state.getController().transitionLength(COLLAPSE_TRANSITION);
            return state.setAndContinue(crawl);
        }
        state.getController().transitionLength(LOCOMOTION_TRANSITION);
        if (USE_HD2_ANIMS) {
            // Walk and run are separate imported clips now that both are identified - the
            // imported set used to collapse run onto walk, which is why the Warrior only
            // ever had one speed of leg movement.
            return switch (locomotionState()) {
                case LOCO_WALK -> state.setAndContinue(HD2_WALK);
                case LOCO_RUN -> state.setAndContinue(HD2_RUN);
                case LOCO_TURN_LEFT -> state.setAndContinue(HD2_TURN_LEFT);
                case LOCO_TURN_RIGHT -> state.setAndContinue(HD2_TURN_RIGHT);
                case LOCO_CHARGE -> state.setAndContinue(HD2_CHARGE);
                default -> state.setAndContinue(HD2_IDLE);
            };
        }
        // The hand-authored set has no turn-in-place clips, so turning falls back to idle
        // rather than to a walk clip that would imply movement the creature is not doing.
        return switch (locomotionState()) {
            case LOCO_WALK -> state.setAndContinue(WALK);
            case LOCO_RUN -> state.setAndContinue(RUN);
            default -> state.setAndContinue(IDLE);
        };
    }

    /**
     * Debug: force a locomotion animation for N ticks.
     * <p>
     * Writes synced data, otherwise the client - which is the side that actually plays the
     * clip - would never hear about it (task section 50).
     */
    public void forceLocomotion(String name, int ticks) {
        int value = switch (name) {
            case "idle" -> 1;
            case "walk" -> 2;
            case "run" -> 3;
            case "crawl" -> 4;
            case "crawl_front" -> 5;
            default -> 0;
        };
        if (value == 0) {
            return;
        }
        this.locoOverrideTicks = ticks;
        this.getEntityData().set(DATA_LOCO_OVERRIDE, value);
    }

    // ------------------------------------------------------------------ melee

    /** Chooses the swing side once, so left/right does not flicker per tick. */
    public boolean pickNextAttackLeft() {
        this.nextAttackLeft = !this.nextAttackLeft;
        return this.nextAttackLeft;
    }

    @Override
    public boolean doHurtTarget(net.minecraft.world.entity.Entity target) {
        if (!meleeReady() || !canFight() || !isInsideClawArc(target)) return false;
        boolean leftGone = isPartBroken(CLAW_LEFT), rightGone = isPartBroken(CLAW_RIGHT);
        boolean alternateLeft = !USE_HD2_ANIMS && !leftGone && !rightGone && pickNextAttackLeft();
        var strike = MeleeWindup.warrior(USE_HD2_ANIMS, hd2AttackCycle, alternateLeft, leftGone, rightGone);
        if (!startMelee(target, strike)) return false;
        if (USE_HD2_ANIMS && !leftGone && !rightGone) hd2AttackCycle++;
        return true;
    }

    @Override
    protected boolean validMeleeTarget(net.minecraft.world.entity.LivingEntity target) {
        return isInsideClawArc(target) && super.validMeleeTarget(target);
    }

    @Override
    protected boolean usableStrike(MeleeWindup.Strike strike) {
        return canFight() && strike.intact(isPartBroken(CLAW_LEFT), isPartBroken(CLAW_RIGHT));
    }

    @Override
    protected void onMeleeContact(net.minecraft.world.entity.LivingEntity original) {
        sweepFriendlyFire(original);
    }

    /**
     * Fraction of the normal melee damage that a clipped squadmate takes.
     * <p>
     * Full damage, same as hitting a player: a Warrior cannot tell friend from foe mid-swing,
     * and a reduced value would make standing in the swarm a viable tactic.
     */
    private static final float FRIENDLY_FIRE_FACTOR = 1.0F;

    /** Half-angle of the claw strike arc, in degrees. */
    private static final double CLAW_ARC_HALF_ANGLE = 70.0D;

    /**
     * Reach of the claw strike, measured from the entity centre.
     * <p>
     * Generous compared to a player's 3 blocks: the Warrior is a large quadruped whose
     * scythes sweep a wide arc, so a tight value would make it look like it cannot reach
     * things it is clearly touching.
     */
    private static final double CLAW_ARC_REACH = 4.0D;

    /**
     * True when the target sits inside the forward cone the claws sweep through.
     * <p>
     * Vertical is deliberately not checked beyond distance: a Warrior on a ledge can
     * legitimately reach a player just below it, and over-constraining the arc makes melee
     * feel broken on uneven ground.
     */
    private boolean isInsideClawArc(net.minecraft.world.entity.Entity target) {
        Vec3 toTarget = target.position().subtract(this.position());
        double distanceSqr = toTarget.lengthSqr();
        if (distanceSqr > CLAW_ARC_REACH * CLAW_ARC_REACH) {
            return false;
        }
        if (distanceSqr < 1.0E-6D) {
            return true; // overlapping - cannot define a direction
        }
        Vec3 flat = new Vec3(toTarget.x, 0.0D, toTarget.z);
        if (flat.lengthSqr() < 1.0E-6D) {
            return true; // directly above/below
        }
        Vec3 look = this.getLookAngle();
        Vec3 lookFlat = new Vec3(look.x, 0.0D, look.z);
        if (lookFlat.lengthSqr() < 1.0E-6D) {
            return true;
        }
        double cos = flat.normalize().dot(lookFlat.normalize());
        return cos >= Math.cos(Math.toRadians(CLAW_ARC_HALF_ANGLE));
    }

    /** Forward arc (degrees, half-angle) swept by the claw strike. */
    private static final double SWEEP_HALF_ANGLE = 55.0D;

    /** Reach of the sweep beyond the Warrior's own bounding box. */
    private static final double SWEEP_REACH = 2.2D;

    /**
     * Friendly fire from the claw sweep.
     * <p>
     * The scythe arms are a wide arc, not a point strike, so a Warrior swinging at a player
     * with a squadmate in the way clips that squadmate too. That is a genuine HD2 hazard - a
     * tightly packed group is dangerous to itself - and it also stops Warriors from being a
     * perfectly safe wall of bodies.
     * <p>
     * This is a species behaviour, not a base-class one: the arc, the reach and the fact that
     * the damage comes from claws are all Warrior properties, and the ticket is explicit that
     * the base must not impose the Warrior's 55 degrees on every future Terminid.
     */
    private void sweepFriendlyFire(Entity primary) {
        if (!(this.level() instanceof ServerLevel level)) {
            return;
        }
        Vec3 look = this.getLookAngle();
        double minDot = Math.cos(Math.toRadians(SWEEP_HALF_ANGLE));
        var box = this.getBoundingBox().inflate(SWEEP_REACH);

        float damage = (float) this.getAttributeValue(
                net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE)
                * FRIENDLY_FIRE_FACTOR;
        if (damage <= 0.0F) {
            return;
        }

        for (com.myhd2.hd2enemies.entity.TerminidEntity other
                : level.getEntitiesOfClass(com.myhd2.hd2enemies.entity.TerminidEntity.class, box)) {
            if (other == this || other == primary || !other.isAlive() || other.isDying()) {
                continue;
            }
            if (!isSameFaction(other)) {
                continue; // only squadmates get clipped by the arc
            }
            Vec3 toOther = other.position().subtract(this.position());
            if (toOther.lengthSqr() < 1.0E-6D) {
                continue;
            }
            if (toOther.normalize().dot(look) < minDot) {
                continue; // outside the forward arc
            }
            if (!hasLineOfSight(other)) continue;
            boolean applied = other.hurt(this.damageSources().mobAttack(this), damage);
            HD2Enemies.logger().info(
                    "[HD2Enemies] friendly fire: {} -> {} for {} (applied={})",
                    debugName(), other.debugName(), String.format("%.1f", damage), applied);
        }
    }

    // ------------------------------------------------------------------ enrage

    public boolean isEnraged() {
        return this.getEntityData().get(DATA_ENRAGED);
    }

    /**
     * A frenzied Warrior shrugs off interruption - otherwise sustained fire could stun-lock
     * it and the last stand would never actually happen.
     */
    @Override
    protected boolean canBeStaggered() {
        return !isEnraged();
    }

    /** Matches the 0.55s {@code animation.warrior.stagger} clip. */
    @Override
    protected int staggerTicks() {
        return 12;
    }

    /** ~1.5s of immunity after a stagger. */
    @Override
    protected int staggerCooldownTicks() {
        return 30;
    }

    /**
     * Last-stand frenzy: rolled when the head is destroyed (task section 42).
     * <p>
     * The creature gets a fresh, smaller health pool and charges the player swinging for
     * {@code enrageTicks}. Emptying that pool ends it early - otherwise it drops on its own
     * when the timer runs out. Either way the frenzy always ends in death.
     * <p>
     * Wired to the base through {@link #trySpeciesLastStand}: losing the head is fatal for a
     * Terminid in general, but a Warrior gets to gamble on one last charge first.
     */
    @Override
    protected boolean trySpeciesLastStand() {
        return tryEnterEnrage();
    }

    public boolean tryEnterEnrage() {
        var s = settings();
        if (isDying() || isEnraged() || !s.enrageEnabled()) {
            return false;
        }
        if (this.getRandom().nextDouble() >= s.enrageChance()) {
            HD2Enemies.logger().info("[HD2Enemies] enrage roll FAILED on {}", debugName());
            return false;
        }
        startEnrage(s.enrageHealth(), s.enrageTicks());
        return true;
    }

    /**
     * Debug entry point - skips the probability roll and the data check so the frenzy can be
     * inspected on demand.
     */
    public boolean forceEnrage() {
        if (isDying() || isEnraged()) {
            return false;
        }
        var s = settings();
        startEnrage(s.enrageHealth() > 0.0F ? s.enrageHealth() : 50.0F,
                s.enrageTicks() > 0 ? s.enrageTicks() : 30);
        return true;
    }

    private void startEnrage(float health, int ticks) {
        enrageTicks = ticks;
        this.getEntityData().set(DATA_ENRAGED, true);
        this.setHealth(health);
        setAttributeBase(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED,
                ENRAGE_SPEED);
        // Faster swings: MeleeAttackGoal spaces attacks by the swing duration, which
        // ATTACK_SPEED drives - this is what makes it a flurry rather than a charge.
        setAttributeBase(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_SPEED,
                ENRAGE_ATTACK_SPEED);
        setNoAi(false);
        HD2Enemies.logger().info("[HD2Enemies] ENRAGE on {} ({} hp, {} ticks)",
                debugName(), health, ticks);
    }

    /**
     * Ends the frenzy. Always lethal: the creature either bled out the temporary pool early
     * (the player's reward for killing it fast) or the timer expired.
     */
    private void endEnrage() {
        enrageTicks = 0;
        this.getEntityData().set(DATA_ENRAGED, false);
        HD2Enemies.logger().info("[HD2Enemies] enrage over on {} (hp={})",
                debugName(), this.getHealth());
        killFromDamage();
    }

    /**
     * Sets an attribute base value, tolerating an entity that does not carry it.
     * <p>
     * {@code getAttribute} returns null for anything not declared in the attribute supplier
     * - and {@code Monster.createMonsterAttributes()} is a very short list. Silently
     * skipping is better than an NPE inside a damage or command path.
     */
    private void setAttributeBase(
            net.minecraft.core.Holder<net.minecraft.world.entity.ai.attributes.Attribute> attribute,
            double value) {
        var instance = this.getAttribute(attribute);
        if (instance != null) {
            instance.setBaseValue(value);
        }
    }

    // ------------------------------------------------------------------ gore


    // ------------------------------------------------------------------ group AI API

    @Override
    protected void playReinforcementCallAnimation() {
        triggerAnim("action", "call_reinforcement");
    }

    @Override
    protected void playEmergenceAnimation() {
        triggerAnim("action", "emerge");
    }

    /**
     * No-op: the Warrior plays {@code attack_left} / {@code attack_right} from its own
     * claw-attack code, which picks a side per swing.
     * <p>
     * Overridden so the base class's generic {@code "attack"} trigger does not fire as
     * well - the Warrior's animation set has no such clip, so it would be a silent no-op,
     * but leaving two competing paths into the same controller is how the next person
     * ends up debugging "why does the claw sometimes not animate".
     */
    @Override
    protected String headDestroyedTrigger() {
        return "head_destroyed";
    }

    @Override
    protected RawAnimation crawlAnimation() {
        return USE_HD2_ANIMS ? HD2_CRAWL : CRAWL;
    }

    @Override
    protected RawAnimation crawlFrontAnimation() {
        // Always hand-authored, even with the port on - see HD2_CRAWL for why.
        return CRAWL_FRONT;
    }

    @Override
    protected String legDestroyedTrigger(String partId) {
        return switch (partId) {
            case "leg_fl" -> "leg_destroyed_fl";
            case "leg_fr" -> "leg_destroyed_fr";
            case "leg_rl" -> "leg_destroyed_rl";
            case "leg_rr" -> "leg_destroyed_rr";
            default -> null;
        };
    }

    @Override
    protected void playAttackAnimation() {
        // handled by clawAttack()
    }

    /** A frenzied Warrior stays on the offensive; the call ending does not un-root it. */
    @Override
    protected boolean canActAfterCall() {
        return !isEnraged();
    }

    /** A last-stand charge is not a patrol. */
    @Override
    public boolean canPatrol() {
        return !isEnraged();
    }

    /**
     * A group member that cannot act (calling, staggered, dying, or still emerging from a
     * breach) must not swing. Returning false here is what makes the call window a real
     * commitment.
     */
    public boolean canFight() {
        return !isDying() && !isStaggered() && !isCallingReinforcement()
                && spawnProtectionTicks() <= 0;
    }

    // ------------------------------------------------------------------ GeckoLib plumbing

    @Override
    public AnimatableInstanceCache getAnimatableInstanceCache() {
        return cache;
    }

    @Override
    public double getTick(Object entity) {
        return this.tickCount;
    }

    @Override
    public boolean canBeAffected(net.minecraft.world.effect.MobEffectInstance effect) {
        return false;
    }
}
