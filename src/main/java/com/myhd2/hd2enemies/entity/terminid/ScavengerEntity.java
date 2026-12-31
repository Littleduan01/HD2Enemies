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
 * Terminid Scavenger - the LIGHT end of the roster.
 * <p>
 * <b>This is a thin species.</b> Everything it does not override comes from
 * {@link TerminidEntity}: body parts, armour, the damage pipeline, hit resolution, broken-part
 * sync, stagger timers, the death hold, overkill bursting, faction rejection and group
 * membership. That is the whole point of the 0005E refactor - a new creature should be a
 * model, an animation set, a JSON file and the handful of behaviours that are genuinely its
 * own, not a copy of the first creature.
 * <p>
 * <b>Scavenger-specific behaviour is deliberately almost nil in this first pass:</b> it walks,
 * it bites, it dies. Its tactical identity comes from its <i>numbers</i> (fast, fragile, cheap)
 * and from being the preferred reinforcement caller - both of which are data, not code.
 */
public class ScavengerEntity extends TerminidEntity implements GeoEntity {

    public static final ResourceLocation SPECIES =
            ResourceLocation.fromNamespaceAndPath("hd2enemies", "scavenger");

    /**
     * Render scale, kept in step with {@code hitTransform.scale} in the JSON.
     * <p>
     * Derived from the real mesh, not guessed: the Scavenger's geo measures
     * 0.61 x 0.65 x 1.15 blocks at scale 1.0 (K = 0.22 px per Source unit, the
     * project constant). At 1.8 it stands about 1.17 blocks tall and 2.07 long -
     * noticeably smaller than the Warrior (1.71 tall, 3.35 long) but still a
     * creature rather than a speck, which is what "numerous, fast, fragile" needs.
     * <p>
     * The collision box in {@code HD2Entities} is built from this constant, and the
     * hit resolver divides world offsets by the same value - a mismatch makes every
     * shot read as BODY.
     */
    public static final double MODEL_SCALE = 1.8D;

    private static final RawAnimation IDLE =
            RawAnimation.begin().thenLoop("animation.scavenger.idle");
    private static final RawAnimation WALK =
            RawAnimation.begin().thenLoop("animation.scavenger.walk");
    private static final RawAnimation RUN =
            RawAnimation.begin().thenLoop("animation.scavenger.run");
    private static final RawAnimation CRAWL =
            RawAnimation.begin().thenLoop("animation.scavenger.crawl");
    private static final RawAnimation CRAWL_FRONT =
            RawAnimation.begin().thenLoop("animation.scavenger.crawl_front");

    /**
     * TEMPORARY debug switch: play the IMPORTED Helldivers 2 clips instead of the
     * hand-authored ones, so the two can be compared in game.
     * <p>
     * These two hashes were picked out of the Scavenger's 167 original clips by
     * `tools/pipeline/hd2_clip_features.py`, which measures what each clip does rather than
     * guessing from its name - HD2's animation names are unresolved hashes, so there is no
     * name to guess from. Selection was: a clean loop (last frame lands back on the first,
     * so it can repeat) plus low amplitude for the idle, and a clean loop plus strongly
     * anti-phase left/right forelegs for the walk.
     * <p>
     * Set false to go back to the hand-authored clips in one edit.
     */
    /**
     * Play the IMPORTED Helldivers 2 clips instead of the hand-authored ones.
     * <p>
     * <b>Locomotion only so far.</b> Idle and walk come from HD2; attack, death, the
     * reinforcement call and the leg-destroyed set are still hand-authored.
     * <p>
     * Unlike the Hive Guard this species does NOT share a rig with the Warrior - its 167
     * clips have zero name-hash overlap with the Warrior's 208 - so the Warrior's labels do
     * not transfer and this set has to be identified on its own. What could be reused is the
     * METHOD: the slope-variant families are found by motion-shape correlation and the flat
     * member of each by the left-right height metric.
     */
    public static boolean USE_HD2_ANIMS = true;

    /** 1.48 s, clean loop, subtle motion on legs/claws/head. */
    public static final String HD2_IDLE_CLIP = "animation.scavenger.0xf10c5e7d21332b82";
    /** 1.60 s, clean loop, left and right forelegs in anti-phase. */
    public static final String HD2_WALK_CLIP = "animation.scavenger.0x7da2fa6a3facd047";
    private static final RawAnimation HD2_IDLE = RawAnimation.begin().thenLoop(HD2_IDLE_CLIP);
    private static final RawAnimation HD2_WALK = RawAnimation.begin().thenLoop(HD2_WALK_CLIP);

    public static final int LOCO_IDLE = 0;
    public static final int LOCO_WALK = 1;
    public static final int LOCO_RUN = 2;

    private final AnimatableInstanceCache cache = GeckoLibUtil.createInstanceCache(this);

    public ScavengerEntity(EntityType<? extends Monster> type, Level level) {
        super(type, level);
        // Cheaper than a Warrior: it is meant to be numerous.
        this.xpReward = 3;
    }

    @Override
    public ResourceLocation speciesId() {
        return SPECIES;
    }

    /**
     * Warns when the JSON's render scale drifts from {@link #MODEL_SCALE}.
     * <p>
     * The collision box is fixed at entity-type registration, before any resource reload, so
     * the two numbers cannot be derived from each other. The last time they disagreed, every
     * shot resolved to BODY and it looked like a hit-detection bug.
     */
    @Override
    protected void onDefinitionApplied() {
        double jsonScale = hitTransform().scale();
        if (Math.abs(jsonScale - MODEL_SCALE) > 1.0E-6D) {
            com.myhd2.hd2enemies.HD2Enemies.logger().warn(
                    "[HD2Enemies] Scavenger hitTransform.scale={} but MODEL_SCALE={} - the "
                            + "collision box and the hit volumes now disagree; fix the JSON "
                            + "or the constant",
                    jsonScale, MODEL_SCALE);
        }
    }

    @Override
    public void tick() {
        super.tick();
        if (!level().isClientSide() && !isDying()) {
            syncLocomotion();
        }
    }

    private void syncLocomotion() {
        double speedSqr = this.getDeltaMovement().horizontalDistanceSqr();
        boolean moving = com.myhd2.hd2enemies.climb.SurfaceClimb.active(this)
                || speedSqr > 0.0016D || this.walkAnimation.speed() > 0.15F;
        setLocomotionState(!moving ? LOCO_IDLE : (this.getTarget() != null ? LOCO_RUN : LOCO_WALK));
    }

    @Override
    public String activeLocomotionClip() {
        int loco = locomotionState();
        if (USE_HD2_ANIMS) {
            return loco == LOCO_IDLE ? HD2_IDLE_CLIP : HD2_WALK_CLIP;
        }
        return switch (loco) {
            case LOCO_RUN -> "animation.scavenger.run";
            case LOCO_WALK -> "animation.scavenger.walk";
            default -> "animation.scavenger.idle";
        };
    }

    @Override
    protected double collapsedMoveScale() {
        return 0.20D;
    }

    @Override
    protected MeleeWindup.Strike defaultMeleeStrike() {
        return MeleeWindup.Strike.SCAVENGER;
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
                        RawAnimation.begin().thenPlay("animation.scavenger.attack"))
                .triggerableAnim("call_reinforcement",
                        RawAnimation.begin().thenPlay("animation.scavenger.call_reinforcement")));
        controllers.add(new AnimationController<>(this, "damage", 2, state -> PlayState.STOP)
                .triggerableAnim("stagger",
                        RawAnimation.begin().thenPlay("animation.scavenger.stagger"))
                // These five were MISSING on this species. headDestroyedTrigger() and
                // legDestroyedTrigger() were implemented and returned exactly these names,
                // so the species looked wired - but GeckoLib only knows a trigger if it was
                // registered with triggerableAnim(), and it ignores an unregistered name
                // silently. The clips existed the whole time and nothing could reach them.
                // The Warrior had them; this species and the Hive Guard did not.
                .triggerableAnim("head_destroyed",
                        RawAnimation.begin().thenPlay("animation.scavenger.head_destroyed"))
                // One per leg: the hidden destroyed leg means the clip must show the
                // SURVIVING leg compensating, which is side-specific.
                .triggerableAnim("leg_destroyed_fl",
                        RawAnimation.begin().thenPlay("animation.scavenger.leg_destroyed_fl"))
                .triggerableAnim("leg_destroyed_fr",
                        RawAnimation.begin().thenPlay("animation.scavenger.leg_destroyed_fr"))
                .triggerableAnim("leg_destroyed_rl",
                        RawAnimation.begin().thenPlay("animation.scavenger.leg_destroyed_rl"))
                .triggerableAnim("leg_destroyed_rr",
                        RawAnimation.begin().thenPlay("animation.scavenger.leg_destroyed_rr"))
                .triggerableAnim("death",
                        RawAnimation.begin().thenPlayAndHold("animation.scavenger.death")));
    }

    /**
     * Locomotion, read from the walk animation state rather than {@code getDeltaMovement()}.
     * <p>
     * Unlike the Warrior this does not need a synced locomotion field: {@code walkAnimation}
     * is updated on both sides, and the Scavenger has no crawl / frenzy variants to
     * distinguish, so there is nothing the client cannot work out for itself.
     * <p>
     * Yields to one-shot clips for the same reason the Warrior does - a locomotion controller
     * that keeps writing bones every frame paints over the death and stagger poses.
     */
    private PlayState locomotion(AnimationState<ScavengerEntity> state) {
        if (locomotionYields()) {
            return PlayState.STOP;
        }
        // With a leg shot off it cannot stand, let alone walk - it drags itself along.
        //
        // This branch was MISSING here: the hooks (crawlAnimation / crawlFrontAnimation)
        // were implemented, so the species looked wired, but nothing ever called them and
        // the Scavenger simply kept walking on three legs.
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
        int loco = locomotionState();
        if (loco == LOCO_IDLE) {
            return state.setAndContinue(USE_HD2_ANIMS ? HD2_IDLE : IDLE);
        }
        return state.setAndContinue(USE_HD2_ANIMS ? HD2_WALK
                : (loco == LOCO_RUN ? RUN : WALK));
    }

    @Override
    protected void registerGoals() {
        this.goalSelector.addGoal(0, new com.myhd2.hd2enemies.entity.terminid.goal
                .GroupPatrolGoal(this));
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
                return !isGrouped() && super.canUse();
            }
        });
        this.goalSelector.addGoal(3, new LookAtPlayerGoal(this, Player.class, 8.0F));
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
