package com.myhd2.hd2enemies.entity.terminid;

import com.myhd2.hd2enemies.entity.MeleeWindup;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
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
import software.bernie.geckolib.animatable.GeoEntity;
import software.bernie.geckolib.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.animation.AnimatableManager;
import software.bernie.geckolib.animation.AnimationController;
import software.bernie.geckolib.animation.AnimationState;
import software.bernie.geckolib.animation.PlayState;
import software.bernie.geckolib.animation.RawAnimation;
import software.bernie.geckolib.util.GeckoLibUtil;

/**
 * Terminid Hive Guard - the ARMORED end of the roster.
 * <p>
 * <b>Thin species.</b> Everything it does not override comes from {@link TerminidEntity}:
 * body parts, armour, the damage pipeline, hit resolution, broken-part sync, stagger timers,
 * the death hold, overkill bursting, faction rejection and group membership.
 * <p>
 * Its identity is almost entirely <i>numeric</i>, which is the point: a Hive Guard is a
 * Warrior that is slower, tougher, and wears front armour that ordinary rifles cannot
 * penetrate. None of that needs code - it needs a JSON file.
 * <p>
 * <b>Why this species matters beyond being a second creature.</b> It is the first Terminid
 * with AV3+ armour, which makes it the only target that can exercise
 * {@code GAP-EXPLOSION-OUTER-AP-001}: with every Warrior part at AV1-2 and our explosions at
 * AP4+, the outer-ring AP-1 penalty is invisible on a Warrior. A plate that shrugs off AP3
 * is what turns that rule from "implemented" into "observable".
 * <p>
 * It is deliberately <b>not</b> a reinforcement caller: a heavy line unit stands and fights.
 * The clip exists so the API is exercised, but {@code reinforcementCallerWeight} is 0.
 */
public class HiveGuardEntity extends TerminidEntity implements GeoEntity {

    public static final ResourceLocation SPECIES =
            ResourceLocation.fromNamespaceAndPath("hd2enemies", "hive_guard");

    private static final RawAnimation IDLE =
            RawAnimation.begin().thenLoop("animation.hive_guard.idle");
    private static final RawAnimation WALK =
            RawAnimation.begin().thenLoop("animation.hive_guard.walk");
    private static final RawAnimation RUN =
            RawAnimation.begin().thenLoop("animation.hive_guard.run");
    /**
     * HD2's own guard stance - {@code idle_guarding} from the imported animation set.
     *
     * <p>A hand-authored brace pose lived here first and did not read right: getting a
     * quadruped to tuck its head and raise its forelimbs needs the rig's actual axis
     * conventions, and guessing them from measurements produced something that was
     * symmetric and legal but not a shield.
     *
     * <p><b>Why an animated clip is safe here when the crawl clips had to be static.</b>
     * The rule is not "clips must be static" - it is "a pose must not stray far from the
     * hit volumes baked for it". Measured on this rig:
     *
     * <pre>
     *   bind -> idle_guarding   top -2.09 px, bottom -1.11 px, max bone travel 14.6 deg
     *   bind -> crawl           top -4.30 px, bottom -8.69 px   (needs its own volumes)
     * </pre>
     *
     * <p>Under half the displacement of the case that needed new volumes, and inside the
     * +/-20 deg motion budget measured for the crawl. So it runs against the bind volumes
     * unchanged, and the creature keeps a real animation instead of a frozen one.
     */
    private static final RawAnimation SHIELD = RawAnimation.begin()
            .thenPlay("animation.hive_guard.shield");

    private static final RawAnimation CRAWL =
            RawAnimation.begin().thenLoop("animation.hive_guard.crawl");
    /**
     * Play the IMPORTED Helldivers 2 clips instead of the hand-authored ones.
     * <p>
     * <b>Locomotion only so far.</b> Idle and walk come from HD2; attack, death, the shield
     * pose, the reinforcement call and the leg-destroyed set are still hand-authored. The
     * Warrior is the reference for what a full port looks like - the Hive Guard can get the
     * same treatment for free, because its clip set is the Warrior's (208/208 name hashes
     * match) and so are the Warrior's hand-watched labels.
     */
    public static boolean USE_HD2_ANIMS = true;

    // ------------------------------------------------------------------ shield stance
    //
    // The Hive Guard braces instead of walking when it is being shot at. Three things move
    // together and all three are needed: the POSE (head down, front legs folded into a
    // shield), the SPEED (0.30 -> 0.22), and the fact that it lets go two seconds after the
    // last hit rather than staying braced forever.
    //
    // The flag is SYNCED because the client draws the pose - the same reason the broken-leg
    // mask is synced. The server owns the timer.

    /** How long the stance is held after the last hit, in ticks. Two seconds. */
    private static final int SHIELD_HOLD_TICKS = 40;

    /** Blend time into and out of the brace. Short - it is a reaction, not a wind-up. */
    private static final int SHIELD_TRANSITION = 3;

    /** Walking pace - the Warrior's. */
    private static final double WALK_SPEED = 0.30D;

    /** Braced pace: what the Hive Guard used to walk at all the time. */
    private static final double SHIELD_SPEED = 0.22D;

    private static final net.minecraft.network.syncher.EntityDataAccessor<Boolean> DATA_SHIELDING =
            net.minecraft.network.syncher.SynchedEntityData.defineId(
                    HiveGuardEntity.class,
                    net.minecraft.network.syncher.EntityDataSerializers.BOOLEAN);

    /** Game tick the stance ends. Server-side only; the client reads DATA_SHIELDING. */
    private long shieldUntilTick = 0L;

    /** True while the shield is up. Read on both sides. */
    public boolean isShielding() {
        return this.entityData.get(DATA_SHIELDING);
    }

    @Override
    protected void defineSynchedData(
            net.minecraft.network.syncher.SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_SHIELDING, false);
    }

    /**
     * Being shot at raises the shield.
     *
     * <p>Only for attacks from a LIVING source - a fall or a cactus should not make it
     * brace, and the request was specifically "when the player attacks it".
     */
    @Override
    public boolean hurt(net.minecraft.world.damagesource.DamageSource source, float amount) {
        boolean hurt = super.hurt(source, amount);
        if (hurt && !this.level().isClientSide()
                && source.getEntity() instanceof net.minecraft.world.entity.LivingEntity) {
            this.shieldUntilTick = this.level().getGameTime() + SHIELD_HOLD_TICKS;
            applyShield(true);
        }
        return hurt;
    }

    @Override
    public void tick() {
        super.tick();
        if (this.level().isClientSide() || isDying()) {
            return;
        }
        // The timer is the only thing that lowers the shield, so a creature that is shot at
        // continuously keeps it up and one that is left alone drops it after two seconds.
        if (this.isShielding() && this.level().getGameTime() >= this.shieldUntilTick) {
            applyShield(false);
        }
        double speedSqr = this.getDeltaMovement().horizontalDistanceSqr();
        boolean moving = com.myhd2.hd2enemies.climb.SurfaceClimb.active(this)
                || speedSqr > 0.0016D || this.walkAnimation.speed() > 0.15F;
        setLocomotionState(!moving ? 0 : (this.getTarget() != null ? 2 : 1));
    }

    @Override
    public String activeLocomotionClip() {
        int loco = locomotionState();
        if (USE_HD2_ANIMS) {
            return loco == 0 ? HD2_IDLE_CLIP : HD2_WALK_CLIP;
        }
        return switch (loco) {
            case 2 -> "animation.hive_guard.run";
            case 1 -> "animation.hive_guard.walk";
            default -> "animation.hive_guard.idle";
        };
    }

    @Override
    protected double collapsedMoveScale() {
        return 0.20D;
    }

    @Override
    protected MeleeWindup.Strike defaultMeleeStrike() {
        return MeleeWindup.Strike.GUARD;
    }

    @Override
    protected boolean speciesAllowsMeleeStrike() {
        return !isShielding();
    }

    /** Sets the synced flag and the matching pace together - they must never disagree. */
    private void applyShield(boolean shielding) {
        if (this.isShielding() == shielding) {
            return;
        }
        this.entityData.set(DATA_SHIELDING, shielding);
        var speed = this.getAttribute(
                net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED);
        if (speed != null) {
            speed.setBaseValue(shielding ? SHIELD_SPEED : WALK_SPEED);
        }
    }

    /** The brace pose, or null when not shielding. */
    private RawAnimation shieldClip() {
        return this.isShielding() ? SHIELD : null;
    }

    // Both keys are the Warrior's, and that is not a copy-paste slip: the Hive Guard's unit
    // is `cha_warrior_plus`, so its 226 imported clips are the SAME clips as the Warrior's -
    // verified by comparing the name hashes, which match 208/208. The Warrior's hand-watched
    // labels therefore transfer verbatim, including which member of each slope family is the
    // flat-ground one. See WarriorEntity for how those were picked.
    public static final String HD2_IDLE_CLIP = "animation.hive_guard.0xeb54f68a7fb21ecf";
    public static final String HD2_WALK_CLIP = "animation.hive_guard.0x3a4c47e510f2e37e";
    private static final RawAnimation HD2_IDLE = RawAnimation.begin().thenLoop(HD2_IDLE_CLIP);
    private static final RawAnimation HD2_WALK = RawAnimation.begin().thenLoop(HD2_WALK_CLIP);

    private static final RawAnimation CRAWL_FRONT =
            RawAnimation.begin().thenLoop("animation.hive_guard.crawl_front");

    /**
     * Render scale, kept in step with {@code hitTransform.scale} in the JSON.
     * <p>
     * Larger than the Warrior (1.5): the Hive Guard is a head taller and visibly bulkier.
     * {@link #onDefinitionApplied} warns if the JSON drifts from this - the collision box is
     * built from this constant at registration, and a mismatch makes every shot read as BODY.
     */
    public static final double MODEL_SCALE = 1.8D;

    private final AnimatableInstanceCache cache = GeckoLibUtil.createInstanceCache(this);

    public HiveGuardEntity(EntityType<? extends Monster> type, Level level) {
        super(type, level);
        // Worth more than a Warrior: it costs more to bring down.
        this.xpReward = 8;
    }

    @Override
    public ResourceLocation speciesId() {
        return SPECIES;
    }

    @Override
    protected void onDefinitionApplied() {
        double jsonScale = hitTransform().scale();
        if (Math.abs(jsonScale - MODEL_SCALE) > 1.0E-6D) {
            com.myhd2.hd2enemies.HD2Enemies.logger().warn(
                    "[HD2Enemies] HiveGuard hitTransform.scale={} but MODEL_SCALE={} - the "
                            + "collision box and the hit volumes now disagree; fix the JSON "
                            + "or the constant",
                    jsonScale, MODEL_SCALE);
        }
    }

    @Override
    protected void playDeathAnimation() {
        triggerAnim("damage", "death");
    }

    @Override
    protected void playStaggerAnimation() {
        triggerAnim("damage", "stagger");
    }

    @Override
    protected void playReinforcementCallAnimation() {
        triggerAnim("action", "call_reinforcement");
    }

    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
        controllers.add(new AnimationController<>(this, "locomotion", 5, this::locomotion));
        controllers.add(new AnimationController<>(this, "action", 2, state -> PlayState.STOP)
                .triggerableAnim("attack",
                        RawAnimation.begin().thenPlay("animation.hive_guard.attack"))
                .triggerableAnim("call_reinforcement",
                        RawAnimation.begin().thenPlay("animation.hive_guard.call_reinforcement")));
        controllers.add(new AnimationController<>(this, "damage", 2, state -> PlayState.STOP)
                .triggerableAnim("stagger",
                        RawAnimation.begin().thenPlay("animation.hive_guard.stagger"))
                // These five were MISSING on this species. headDestroyedTrigger() and
                // legDestroyedTrigger() were implemented and returned exactly these names,
                // so the species looked wired - but GeckoLib only knows a trigger if it was
                // registered with triggerableAnim(), and it ignores an unregistered name
                // silently. The clips existed the whole time and nothing could reach them.
                // The Warrior had them; this species and the Hive Guard did not.
                .triggerableAnim("head_destroyed",
                        RawAnimation.begin().thenPlay("animation.hive_guard.head_destroyed"))
                // One per leg: the hidden destroyed leg means the clip must show the
                // SURVIVING leg compensating, which is side-specific.
                .triggerableAnim("leg_destroyed_fl",
                        RawAnimation.begin().thenPlay("animation.hive_guard.leg_destroyed_fl"))
                .triggerableAnim("leg_destroyed_fr",
                        RawAnimation.begin().thenPlay("animation.hive_guard.leg_destroyed_fr"))
                .triggerableAnim("leg_destroyed_rl",
                        RawAnimation.begin().thenPlay("animation.hive_guard.leg_destroyed_rl"))
                .triggerableAnim("leg_destroyed_rr",
                        RawAnimation.begin().thenPlay("animation.hive_guard.leg_destroyed_rr"))
                .triggerableAnim("death",
                        RawAnimation.begin().thenPlayAndHold("animation.hive_guard.death")));
    }

    /**
     * Locomotion from the walk animation state rather than {@code getDeltaMovement()}.
     * <p>
     * No synced locomotion field is needed: the Hive Guard has no crawl or frenzy variants,
     * so there is nothing the client cannot work out for itself from state both sides have.
     * <p>
     * Yields to one-shot clips for the same reason the Warrior does - a locomotion controller
     * that keeps writing bones every frame paints over the death and stagger poses.
     */
    private PlayState locomotion(AnimationState<HiveGuardEntity> state) {
        if (locomotionYields()) {
            return PlayState.STOP;
        }
        // With a leg shot off it cannot stand, let alone walk - it drags itself along.
        // Read from the SYNCED mask via the base helper: the client's part state is always
        // empty, so testing HP here would drop it back to walk the moment this clip ended.
        // Debug clip override wins over everything else - see TerminidEntity.DATA_DEBUG_CLIP.
        RawAnimation forced = forcedAnimation();
        if (forced != null) {
            state.getController().transitionLength(4);
            return state.setAndContinue(forced);
        }
        // Brace before crawl: a Hive Guard that is still being shot at holds the shield
        // even on three legs. Both are synced reads, so client and server agree.
        RawAnimation shield = shieldClip();
        if (shield != null) {
            state.getController().transitionLength(SHIELD_TRANSITION);
            return state.setAndContinue(shield);
        }
        RawAnimation crawl = crawlClip();
        if (crawl != null) {
            state.getController().transitionLength(COLLAPSE_TRANSITION);
            return state.setAndContinue(crawl);
        }
        state.getController().transitionLength(LOCOMOTION_TRANSITION);
        int loco = locomotionState();
        if (loco == 0) {
            return state.setAndContinue(USE_HD2_ANIMS ? HD2_IDLE : IDLE);
        }
        return state.setAndContinue(USE_HD2_ANIMS ? HD2_WALK
                : (loco == 2 ? RUN : WALK));
    }

    @Override
    protected void registerGoals() {
        this.goalSelector.addGoal(0, new com.myhd2.hd2enemies.entity.terminid.goal
                .GroupPatrolGoal(this));
        // Slower melee speed than the Scavenger (1.2): the Hive Guard closes distance by
        // walking through fire, not by outrunning it.
        this.goalSelector.addGoal(1, new MeleeAttackGoal(this, 1.0D, false) {
            @Override
            public boolean canUse() {
                return !isCallingReinforcement() && super.canUse();
            }

            @Override
            public boolean canContinueToUse() {
                return !isCallingReinforcement() && super.canContinueToUse();
            }
        });
        this.goalSelector.addGoal(2, new WaterAvoidingRandomStrollGoal(this, 0.8D) {
            @Override
            public boolean canUse() {
                return !isGrouped() && super.canUse();
            }
        });
        this.goalSelector.addGoal(3, new LookAtPlayerGoal(this, Player.class, 10.0F));
        this.goalSelector.addGoal(4, new RandomLookAroundGoal(this));

        this.targetSelector.addGoal(1, new HurtByTargetGoal(this) {
            @Override
            public boolean canUse() {
                return !isSameFaction(getLastHurtByMob()) && super.canUse();
            }
        });
        this.targetSelector.addGoal(2, new NearestAttackableTargetGoal<>(this, Player.class, true) {
            @Override
            public boolean canUse() {
                return !isGrouped() && super.canUse();
            }
        });
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Monster.createMonsterAttributes();
    }

    @Override
    public AnimatableInstanceCache getAnimatableInstanceCache() {
        return cache;
    }


    // ---------------------------------------------------------------- shared animation hooks
    //
    // WHEN these play is decided by TerminidEntity; WHICH clip is this species' business.
    // The Warrior had these wired from its own code, so the thin species shipped without
    // them: they lost a leg, and lost the ability to stand, in complete silence.

    @Override
    protected RawAnimation crawlAnimation() {
        return CRAWL;
    }

    @Override
    protected RawAnimation crawlFrontAnimation() {
        return CRAWL_FRONT;
    }

    @Override
    protected String headDestroyedTrigger() {
        return "head_destroyed";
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
    public double getTick(Object entity) {
        return this.tickCount;
    }
}
