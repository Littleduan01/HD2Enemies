package com.myhd2.hd2enemies.entity.terminid;

import com.myhd2.hd2enemies.entity.MeleeWindup;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.data.TerminidSettings;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.MeleeAttackGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.ai.goal.WaterAvoidingRandomStrollGoal;
import net.minecraft.world.entity.ai.goal.target.HurtByTargetGoal;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import software.bernie.geckolib.animatable.GeoEntity;
import software.bernie.geckolib.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.animation.AnimatableManager;
import software.bernie.geckolib.animation.AnimationController;
import software.bernie.geckolib.animation.AnimationState;
import software.bernie.geckolib.animation.PlayState;
import software.bernie.geckolib.animation.RawAnimation;
import software.bernie.geckolib.util.GeckoLibUtil;

/**
 * Terminid Behemoth Charger - the HEAVY end of the roster, and the first one that is not a
 * quadruped.
 * <p>
 * <b>Thin species.</b> Everything it does not override comes from {@link TerminidEntity}:
 * parts, armour, the damage pipeline, hit resolution, broken-part sync, stagger timers, the
 * death hold, overkill bursting, faction rejection, group membership. Its own behaviour is
 * the locomotion state machine and nothing else - which is the point of the 0005E refactor.
 * <p>
 * <b>Every clip key below comes from {@code BEHEMOTH-CHARGER-CLIP-MAP.md}, not from a guess
 * and not from a name.</b> HD2 ships 143 clips for this unit and 130 of them are unresolved
 * hashes, so there is no name to infer from; the mapping was made by a human watching each
 * one and is validated against measured geometry (see the clip map's section 3: 31 of 32
 * turn labels agree with the computed sign).
 * <p>
 * ⚠️ <b>The species JSON's numbers are POC, not HD2 data.</b> The Behemoth Charger's real
 * stats have not been extracted yet. Nothing here depends on them.
 */
public class BehemothChargerEntity extends TerminidEntity
        implements GeoEntity, com.myhd2.hd2enemies.surface.IRideableCarrier {

    public static final ResourceLocation SPECIES =
            ResourceLocation.fromNamespaceAndPath("hd2enemies", "behemoth_charger");

    /**
     * Base render scale - <b>the starting value, not the authority</b>.
     * <p>
     * The geo measures 2.70 x 2.40 x 3.65 blocks at scale 1.0, so 1.5 puts it at roughly
     * 4.05 x 3.60 x 5.48 blocks: clearly the largest thing on the field (the Hive Guard is
     * 3.20 x 2.56 x 4.25 at its 1.8) without the ratio running away. HD2's own charger is
     * 1.57x the length of its warrior; at 1.5 this one is 1.63x ours, so the relative size
     * matches even though our whole roster is a uniform 1.89x smaller than HD2's absolute
     * scale (measured from matching bone positions - see the source audit).
     * <p>
     * This constant is used for the collision box at registration and for the
     * {@code hitTransform.scale} cross-check. <b>{@code /hd2enemy scale} can move the live
     * scale away from it</b>, which is why the box is no longer fixed at registration: see
     * {@link TerminidEntity#getDimensions}. The JSON should still start equal to this value,
     * so that a fresh world and a tuned one are not mysteriously different sizes.
     */
    public static final double MODEL_SCALE = 1.5D;

    // ------------------------------------------------------------------ clips
    //
    // Keys are `animation.behemoth_charger.<short>` except for the 13 clips whose HD2 names
    // resolved, which keep their whole sanitised path. `sanitise()` maps `/` to `.`; a `/`
    // left in a key makes GeckoLib hold the previous pose and report nothing.

    private static final String P = "animation.behemoth_charger.";

    /** 0x3e8ff0e81b24fc20 - the idle the labeller called out as the good spawn idle. */
    private static final RawAnimation IDLE = RawAnimation.begin().thenLoop(P + "0x3e8ff0e81b24fc20");
    /** 0x44837b21d770c26f - walk. */
    private static final RawAnimation WALK = RawAnimation.begin().thenLoop(P + "0x44837b21d770c26f");
    /** 0x3adeb9ba61b9df32 - run; the largest bone travel of the seven clips labelled 跑. */
    private static final RawAnimation RUN = RawAnimation.begin().thenLoop(P + "0x3adeb9ba61b9df32");
    /** 0xe10087a15b19081c / 0x3b5eb868cbb41ed2 - turn in place. */
    private static final RawAnimation TURN_LEFT =
            RawAnimation.begin().thenLoop(P + "0xe10087a15b19081c");
    private static final RawAnimation TURN_RIGHT =
            RawAnimation.begin().thenLoop(P + "0x3b5eb868cbb41ed2");
    /**
     * 0x15c17f66aa648460 - the charge loop.
     * <p>
     * HD2 does not ship a dedicated charge loop; this is the looping clip out of the five
     * labelled 追击, and using it here is a decision the labeller signed off on. <b>If the
     * charge feels wrong, this is the first line to revisit.</b>
     */
    private static final RawAnimation CHARGE =
            RawAnimation.begin().thenLoop(P + "0x15c17f66aa648460");
    /** 0x234d68d9188429b0 - the stomp; the Charger's melee. */
    private static final RawAnimation ATTACK =
            RawAnimation.begin().thenPlay(P + "0x234d68d9188429b0");
    /** 0x1228f6057b313942 - the 0.63 s flinch. 踉跄 (1.98 s) is the stumble, kept as backup. */
    private static final RawAnimation STAGGER =
            RawAnimation.begin().thenPlay(P + "0x1228f6057b313942");

    // ---------------------------------------------------------------- charge transitions
    //
    // Sections 20 / 50 / 58 / 61 name these as REQUIRED first-version clips, and the clip map
    // nominated one for each - but until now only the charge LOOP was wired, so the telegraph
    // played the idle, the crash played the flinch, and `recovery` and `charge_end` were never
    // played at all. The nominated clips were sitting in the animation file unused.
    //
    // ⚠️ WHICH clips and how they CHAIN is a judgement call and is POC, like the charge
    // numbers themselves - HD2 gives no timing data for this. What is NOT a judgement call is
    // that the slots exist and should be driven by their state; that is sections 20 and 50.
    //
    // The chain is `prepare -> start` because the two nominated clips are 0.47 s each and the
    // telegraph is `prepareTicks` 25 = 1.25 s, so one clip alone would finish and hold for
    // most of the window. If the telegraph reads wrong in game, this line is the first place
    // to change - the same advice the charge loop carries.

    /** 0x1c61925f16cbbabf - charge_prepare (0.47 s), then 0x5a32f4c9defb7fb0 charge_start. */
    private static final RawAnimation CHARGE_PREPARE = RawAnimation.begin()
            .thenPlay(P + "0x1c61925f16cbbabf")
            .thenPlayAndHold(P + "0x5a32f4c9defb7fb0");
    /**
     * 0xa77e0f7711ba0ce7 - the real crash clip, 1.77 s.
     * <p>
     * This replaces the flinch that used to stand in for it. The clip map's `action/crash`
     * slot nominates it and the labeller's note on it is 撞墙/撞击 (wall impact), which is
     * exactly what {@code ChargeState.CRASHED} means - so unlike the charge loop this is not a
     * substitution, it is the clip the slot was always for.
     */
    private static final RawAnimation CRASH = RawAnimation.begin()
            .thenPlayAndHold(P + "0xa77e0f7711ba0ce7");
    /**
     * 0x7ec0e6be11eb776d - charge_brake, 1.48 s, the winded recovery.
     * <p>
     * Nice coincidence worth recording: the clip is 1.48 s and {@code recoveryTicks} is 30
     * ticks = 1.5 s, so the pose and the state end together with no fudging.
     */
    private static final RawAnimation CHARGE_BRAKE = RawAnimation.begin()
            .thenPlayAndHold(P + "0x7ec0e6be11eb776d");

    /**
     * The buck that throws riders off - <b>hand-authored, PROJECT EXTENSION</b> (section 22).
     * <p>
     * HD2 ships no shake / buck / body toss for the Charger, so this clip is authored, not
     * extracted, and it is injected by
     * {@code terminids/tools/pipeline/add_shake_riders_clip.py}. Section 22 requires it be
     * labelled as an extension in the report, and it is.
     * <p>
     * <b>Why the placeholder had to go.</b> This used to reuse {@link #STAGGER}. The trigger
     * was firing correctly the whole time, but the flinch clip's total bone travel is 1.21
     * against 12.0 for the run - and the player is standing ON the back, so the one place
     * the motion is smallest is the one place it has to be read. The report was
     * "没有播放任何甩的动画", which was true from where the player was standing.
     * <p>
     * The authored clip drives {@code spine1}, because every leg hangs off {@code boss} while
     * every shield and butt flap hangs off the {@code spine1..4} chain - so the armoured back
     * and the tail whip while the feet and the head stay put. Its peak is at t=0.60 s, which
     * is exactly {@link #SHAKE_WINDUP_TICKS}, so the eject lands on the same beat as the
     * biggest kick rather than near it (section 106).
     */
    private static final RawAnimation SHAKE_RIDERS = RawAnimation.begin()
            .thenPlay(P + "shake_riders");
    /**
     * The named `death` clip, 0.75 s.
     * <p>
     * ⚠️ {@code thenPlayAndHold}, NOT {@code thenPlay}. A {@code thenPlay} animation that has
     * finished is RESTARTED the next time the controller returns it, so driving the death off
     * {@code isDying()} with {@code thenPlay} made the corpse loop the death forever - which
     * is exactly what it did in game. {@code thenPlayAndHold} plays once and pins the final
     * pose, which is the whole requirement for a corpse that lies there for 60 seconds.
     */
    private static final RawAnimation DEATH = RawAnimation.begin()
            .thenPlayAndHold(P + "cha_charger.animations.idle.death");

    // ------------------------------------------------------------------ locomotion state
    //
    // Synced, and computed SERVER-side, exactly as the Warrior does it. The reason is the
    // turn states: `yRot - yRotO` is this tick's turn and it is server state, so the client
    // cannot disagree with it. Deriving the turn on the client would mean differencing a
    // yaw that arrives in interpolated packets, and the two sides would disagree about which
    // tick a turn started on.

    public static final String[] LOCO_CLIPS = {
            P + "0x3e8ff0e81b24fc20",
            P + "0x44837b21d770c26f",
            P + "0x3adeb9ba61b9df32",
            P + "0xe10087a15b19081c",
            P + "0x3b5eb868cbb41ed2",
            P + "0x15c17f66aa648460",
            P + "0xa77e0f7711ba0ce7",
            P + "0x1c61925f16cbbabf",
            P + "0x7ec0e6be11eb776d"
    };
    public static final String[] LOOP_CLIP_NAMES = {
            LOCO_CLIPS[0], LOCO_CLIPS[1], LOCO_CLIPS[2],
            LOCO_CLIPS[3], LOCO_CLIPS[4], LOCO_CLIPS[5]
    };

    private static final int LOCO_IDLE = 0;
    private static final int LOCO_WALK = 1;
    private static final int LOCO_RUN = 2;
    private static final int LOCO_TURN_LEFT = 3;
    private static final int LOCO_TURN_RIGHT = 4;
    private static final int LOCO_CHARGE = 5;
    /** The crash / winded pose after hitting a wall. A locomotion state, not a trigger. */
    private static final int LOCO_STAGGER = 6;
    /**
     * The telegraph (section 50). A locomotion state rather than a trigger, for the same
     * reason the crash is: it has to last exactly as long as {@code ChargeState.PREPARE}, and a
     * one-shot trigger cannot be told to stop when the state ends.
     */
    private static final int LOCO_CHARGE_PREPARE = 7;
    /** Winded after a charge, hit or miss (section 61). */
    private static final int LOCO_RECOVERY = 8;

    /**
     * Degrees of yaw change in one tick that count as a deliberate turn rather than steering
     * noise. A tick is 50 ms, so 3 deg/tick is a full turn in about two seconds.
     * <p>
     * <b>This number is the one to change if turns look trigger-happy.</b> It is larger than
     * the Warrior's because a Charger turns its whole body to aim and does it slowly - the
     * same threshold would have it playing turn clips constantly while merely walking.
     */
    private static final float TURN_RATE_DEG = 4.0F;

    /**
     * The charge state machine (0005H sections 46-65).
     * <p>
     * A real state machine, not {@code MeleeAttackGoal} with the speed turned up. Section 46
     * is explicit about that, and the reason is that the interesting parts of a charge are
     * all <i>transitions</i>: the telegraph, the moment it commits to a heading, the moment
     * it realises it has hit a wall, and the winded pause afterwards. A goal that just walks
     * at you faster has none of them.
     */
    private enum ChargeState {
        /** Nothing to charge. Also the resting state between charges. */
        IDLE,
        /** Preparing - planted, turned to face the target. This is the telegraph. */
        PREPARE,
        /** Committed. The heading is locked and only steers within the limit. */
        CHARGING,
        /** Ran into something solid. */
        CRASHED,
        /** Winded after a charge, hit or miss. Cannot charge again until it ends. */
        RECOVERY
    }

    private ChargeState chargeState = ChargeState.IDLE;
    private int stateTicks;
    private int chargeCooldown;

    /**
     * The heading the charge is committed to, in degrees.
     * <p>
     * Locked on entering CHARGING and then steered by at most
     * {@code charge.maxYawChangePerTick} per tick. That limit is the whole reason a charge is
     * dodgeable - steering straight at the target every tick makes it a homing missile and
     * the telegraph stops meaning anything.
     */
    private float chargeHeading;

    /**
     * Targets already hit by the CURRENT charge, by UUID.
     * <p>
     * Section 55: a player caught inside the collision box would otherwise take a hit every
     * tick for the whole charge. Cleared when a charge ends, not when it hits, so the same
     * player cannot be hit twice by one charge by leaving and re-entering.
     */
    private final java.util.Set<java.util.UUID> chargeHits = new java.util.HashSet<>();

    /** Position at the end of last tick, for the swept collision and the stall detector. */
    private Vec3 chargeLastPos = Vec3.ZERO;
    /** Consecutive ticks where the charge made almost no progress while not blocked visibly. */
    private int stalledTicks;

    public ChargeState chargeState() {
        return chargeState;
    }

    /** Section 68: the hook part damage uses, so AI code never tests part ids directly. */
    public boolean canCharge() {
        return settings().canCharge() && chargeCooldown <= 0
                && !isDying() && !isStaggered() && chargeState == ChargeState.IDLE;
    }

    public double chargeSpeedMultiplier() {
        return settings().charge().speedMultiplier();
    }

    public double chargeTurnMultiplier() {
        return 1.0D;
    }

    public int chargeCooldownTicks() {
        return chargeCooldown;
    }

    /** Ticks spent in the current charge state. Debug readout (0005H section 197). */
    public int chargeStateTicks() {
        return stateTicks;
    }

    public int chargeHitsThisCharge() {
        return chargeHits.size();
    }

    /** Section 197: force a charge for debugging, ignoring range and cooldown. */
    public void forceCharge() {
        if (isDying() || isStaggered()) {
            return;
        }
        chargeCooldown = 0;
        enterPrepare();
    }

    // ------------------------------------------------------------------ state machine

    private void tickCharge() {
        TerminidSettings.ChargeTuning c = settings().charge();
        if (!c.enabled() || isDying()) {
            if (chargeState != ChargeState.IDLE) {
                endCharge();
            }
            return;
        }
        if (chargeCooldown > 0) {
            chargeCooldown--;
        }
        stateTicks++;

        switch (chargeState) {
            case IDLE -> {
                LivingEntity target = getTarget();
                if (target != null && target.isAlive() && chargeCooldown <= 0
                        && !isStaggered() && c.inRange(distanceTo(target))) {
                    enterPrepare();
                }
            }
            case PREPARE -> {
                // Plant and face the target. The player's window to break line of sight.
                LivingEntity target = getTarget();
                if (target != null) {
                    getLookControl().setLookAt(target, 30.0F, 30.0F);
                }
                setDeltaMovement(getDeltaMovement().multiply(0.2D, 1.0D, 0.2D));
                if (stateTicks >= c.prepareTicks()) {
                    enterCharging(c);
                }
            }
            case CHARGING -> tickCharging(c);
            case CRASHED -> {
                if (stateTicks >= CRASH_TICKS) {
                    chargeState = ChargeState.RECOVERY;
                    stateTicks = 0;
                }
            }
            case RECOVERY -> {
                if (stateTicks >= c.recoveryTicks()) {
                    chargeState = ChargeState.IDLE;
                    stateTicks = 0;
                    chargeCooldown = c.cooldownTicks();
                }
            }
        }
    }

    /** How long it lies there after hitting a wall. */
    private static final int CRASH_TICKS = 25;

    private void enterPrepare() {
        chargeState = ChargeState.PREPARE;
        stateTicks = 0;
        getNavigation().stop();
    }

    private void enterCharging(TerminidSettings.ChargeTuning c) {
        chargeState = ChargeState.CHARGING;
        stateTicks = 0;
        chargeHeading = getYRot();
        chargeHits.clear();
        stalledTicks = 0;
        chargeLastPos = position();
        // Section 53: no navigation for the duration. Repathing every tick is what makes a
        // charge jitter and snap-turn; the heading plus the steering limit replaces it.
        getNavigation().stop();
    }

    private void endCharge() {
        chargeState = ChargeState.IDLE;
        stateTicks = 0;
        chargeHits.clear();
        chargeLastPos = Vec3.ZERO;
    }

    private void tickCharging(TerminidSettings.ChargeTuning c) {
        LivingEntity target = getTarget();

        // ---- steering, limited (sections 51-52) ----
        if (target != null) {
            float want = (float) (Mth.atan2(target.getZ() - getZ(), target.getX() - getX())
                    * (180.0D / Math.PI)) - 90.0F;
            float delta = Mth.wrapDegrees(want - chargeHeading);
            chargeHeading = Mth.wrapDegrees(chargeHeading
                    + Mth.clamp(delta, -(float) c.maxYawChangePerTick(),
                            (float) c.maxYawChangePerTick()) * (float) chargeTurnMultiplier());
        }
        setYRot(chargeHeading);
        this.yBodyRot = chargeHeading;
        this.yHeadRot = chargeHeading;

        // ---- movement (sections 53, 148) ----
        //
        // Through MoveControl, not setDeltaMovement. DashGoal learned this the hard way:
        // writing delta movement looks fine in an open field and goes through walls
        // everywhere else, because collisions, step-up and water are all handled by the
        // engine's move path. Aiming at a point AHEAD along the locked heading (rather than
        // at the target) is what keeps this a charge and not a homing missile.
        Vec3 dir = new Vec3(-Mth.sin(chargeHeading * Mth.DEG_TO_RAD), 0.0D,
                Mth.cos(chargeHeading * Mth.DEG_TO_RAD));
        Vec3 ahead = position().add(dir.scale(CHARGE_LOOKAHEAD));
        getMoveControl().setWantedPosition(ahead.x, ahead.y, ahead.z,
                c.speedMultiplier() * 0.5D);

        // ---- impacts ----
        checkChargeImpacts();
        checkFriendlyImpacts();

        // ---- wall / stall (sections 57-59) ----
        Vec3 now = position();
        double moved = now.distanceTo(chargeLastPos);
        if (moved < 0.02D) {
            stalledTicks++;
        } else {
            stalledTicks = 0;
        }
        chargeLastPos = now;

        boolean blocked = stalledTicks >= 3 || blockedAhead();
        if (blocked) {
            chargeState = ChargeState.CRASHED;
            stateTicks = 0;
            setDeltaMovement(Vec3.ZERO);
            getNavigation().stop();
            // Section 108: a crash throws the riders off. PROJECT DESIGN - HD2 has no opinion
            // on what happens to a Helldiver standing on a Charger that just hit a wall.
            // Throwing them forward is the readable answer; leaving them standing on a
            // creature that has just stopped dead is not.
            if (level() instanceof net.minecraft.server.level.ServerLevel sl) {
                rideableSurface().ejectAll(sl, new Vec3(0.0D, 0.35D, 0.0D));
            }
            return;
        }

        // ---- timeout (section 61) ----
        if (stateTicks >= c.maxChargeTicks()) {
            chargeState = ChargeState.RECOVERY;
            stateTicks = 0;
        }
    }

    /** How far ahead of the body the MoveControl target sits, in blocks. */
    private static final double CHARGE_LOOKAHEAD = 6.0D;

    /**
     * Is there a SOLID block in front?
     * <p>
     * Section 59 is the reason this is not just "did we stop moving": a grass tuft, a
     * flower or a fence post must not concuss a Behemoth. {@code isSolidRender} is the
     * filter - it excludes plants, torches, signs and everything else without a full face.
     */
    private boolean blockedAhead() {
        Vec3 dir = new Vec3(-Mth.sin(chargeHeading * Mth.DEG_TO_RAD), 0.0D,
                Mth.cos(chargeHeading * Mth.DEG_TO_RAD));
        double reach = getBbWidth() * 0.5D + 0.7D;
        for (double up : new double[]{0.2D, 0.6D, 1.0D}) {
            BlockPos p = BlockPos.containing(
                    getX() + dir.x * reach, getY() + getBbHeight() * up, getZ() + dir.z * reach);
            BlockState s = level().getBlockState(p);
            if (!s.isAir() && s.isSolidRender(level(), p)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Players and other mobs caught by this tick's movement.
     * <p>
     * Section 54: the box tested is the SWEPT one - the union of where the body was and
     * where it is now. Testing only the current AABB is how a fast entity tunnels straight
     * through a player between two ticks, and at charge speed that is most of the time.
     */
    private void checkChargeImpacts() {
        AABB swept = getBoundingBox().expandTowards(
                position().subtract(chargeLastPos)).inflate(0.3D);
        for (LivingEntity victim : level().getEntitiesOfClass(LivingEntity.class, swept)) {
            if (victim == this || !victim.isAlive()
                    || (isSameFaction(victim) && !isDebugDuelTarget(victim))) {
                continue;
            }
            // Section 152: never the creature's own rider.
            //
            // A rider stands ON the back, which is INSIDE this box, so without this the
            // creature damages and launches the person it is carrying - and it is not a
            // one-off: the swept box contains them for the whole charge, and the per-charge
            // hit set would only stop the SECOND settlement, not the first. "The thing I am
            // standing on hit me" is not a mechanic, it is a bug.
            if (rideableSurface().supportedPlayerIds().contains(victim.getId())) {
                continue;
            }
            // Section 55: one settlement per target per charge.
            if (!chargeHits.add(victim.getUUID())) {
                continue;
            }
            impact(victim);
        }
    }

    /**
     * Section 150: small Terminids in the way are shoved, not hated.
     * <p>
     * PROJECT DESIGN - HD2 gives no readable rule for what a charging Charger does to its own
     * side. Knockback and no damage keeps the charge readable without turning every group
     * into a friendly-fire incident.
     */
    private void checkFriendlyImpacts() {
        AABB swept = getBoundingBox().expandTowards(
                position().subtract(chargeLastPos)).inflate(0.3D);
        for (TerminidEntity other : level().getEntitiesOfClass(TerminidEntity.class, swept)) {
            if (other == this || !other.isAlive()) {
                continue;
            }
            if (!chargeHits.add(other.getUUID())) {
                continue;
            }
            // Play stagger animation before pushing (tryStagger resets velocity).
            other.tryStagger();
            Vec3 push = other.position().subtract(position()).normalize().scale(1.6D);
            other.push(push.x, 0.35D, push.z);
            other.hurtMarked = true;
        }
    }

    /** Section 56: damage, knockback and vertical lift. Damage value is POC. */
    private void impact(LivingEntity victim) {
        // HD2 wiki.gg: Charger Behemoth Trample = 90 melee damage (matches ATTACK_DAMAGE directly).
        float damage = (float) getAttributeValue(Attributes.ATTACK_DAMAGE);
        victim.hurt(damageSources().mobAttack(this), damage);
        Vec3 push = victim.position().subtract(position());
        Vec3 flat = new Vec3(push.x, 0.0D, push.z);
        if (flat.lengthSqr() > 1.0E-4D) {
            flat = flat.normalize().scale(IMPACT_PUSH);
        } else {
            flat = new Vec3(-Mth.sin(chargeHeading * Mth.DEG_TO_RAD), 0.0D,
                    Mth.cos(chargeHeading * Mth.DEG_TO_RAD)).scale(IMPACT_PUSH);
        }
        victim.push(flat.x, IMPACT_LIFT, flat.z);
        victim.hurtMarked = true;
    }

    /** POC. No HD2 value is readable for what a charging Charger does to a Helldiver. */
    private static final double IMPACT_PUSH = 1.9D;
    private static final double IMPACT_LIFT = 0.6D;

    private final AnimatableInstanceCache cache = GeckoLibUtil.createInstanceCache(this);

    public BehemothChargerEntity(EntityType<? extends Monster> type, Level level) {
        super(type, level);
        // The heaviest thing on the field. More XP than a Hive Guard (8).
        this.xpReward = 12;
    }

    @Override
    public String activeLocomotionClip() {
        int loco = locomotionState();
        return loco >= 0 && loco < LOCO_CLIPS.length ? LOCO_CLIPS[loco] : LOCO_CLIPS[0];
    }

    @Override
    protected MeleeWindup.Strike defaultMeleeStrike() {
        return MeleeWindup.Strike.CHARGER;
    }

    @Override
    protected boolean speciesAllowsMeleeStrike() {
        return !isChargingOrPreparing();
    }

    @Override
    public ResourceLocation speciesId() {
        return SPECIES;
    }

    public boolean isCharging() {
        return chargeState == ChargeState.CHARGING;
    }

    /** True from the telegraph onwards - what the locomotion controller reads. */
    public boolean isChargingOrPreparing() {
        return chargeState == ChargeState.CHARGING || chargeState == ChargeState.PREPARE;
    }

    @Override
    public void tick() {
        super.tick();
        if (!this.level().isClientSide && !isDying()) {
            tickCharge();
            tickShakeRiders();
            // AFTER the charge, so `previous`/`current` bracket this tick's motion and the
            // riders are carried by exactly the movement that just happened. Running it
            // before would carry them by last tick's motion and they would lag the creature.
            rideableSurface().serverTick(this);
            setLocomotionState(computeLocomotion());
        }
    }

    private int computeLocomotion() {
        // Sections 50 / 58 / 61. Every charge phase gets its own pose, and all three are
        // checked BEFORE the speed heuristic: while planted for the telegraph the creature is
        // not moving, so the heuristic would return IDLE and the telegraph would be invisible -
        // which is what it was doing.
        if (chargeState == ChargeState.CHARGING) {
            return LOCO_CHARGE;
        }
        if (chargeState == ChargeState.PREPARE) {
            return LOCO_CHARGE_PREPARE;
        }
        if (chargeState == ChargeState.CRASHED) {
            return LOCO_STAGGER;
        }
        if (chargeState == ChargeState.RECOVERY) {
            return LOCO_RECOVERY;
        }
        double speedSqr = this.getDeltaMovement().horizontalDistanceSqr();
        boolean moving = speedSqr > 0.0016D || this.walkAnimation.speed() > 0.15F;
        if (!moving) {
            // Yaw increases clockwise seen from above, so a positive change is a right turn.
            // `yRotO` is set at the top of each tick before the AI steers, so this is exactly
            // this tick's turn.
            float dyaw = Mth.wrapDegrees(this.getYRot() - this.yRotO);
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

    // ------------------------------------------------------------------ animation

    private PlayState locomotion(AnimationState<BehemothChargerEntity> state) {
        if (locomotionYields()) {
            return PlayState.STOP;
        }
        RawAnimation forced = forcedAnimation();
        if (forced != null) {
            state.getController().transitionLength(4);
            return state.setAndContinue(forced);
        }
        state.getController().transitionLength(LOCOMOTION_TRANSITION);
        return switch (locomotionState()) {
            case LOCO_WALK -> state.setAndContinue(WALK);
            case LOCO_RUN -> state.setAndContinue(RUN);
            case LOCO_TURN_LEFT -> state.setAndContinue(TURN_LEFT);
            case LOCO_TURN_RIGHT -> state.setAndContinue(TURN_RIGHT);
            case LOCO_CHARGE -> state.setAndContinue(CHARGE);
            case LOCO_CHARGE_PREPARE -> state.setAndContinue(CHARGE_PREPARE);
            case LOCO_STAGGER -> state.setAndContinue(CRASH);
            case LOCO_RECOVERY -> state.setAndContinue(CHARGE_BRAKE);
            default -> state.setAndContinue(IDLE);
        };
    }

    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
        controllers.add(new AnimationController<>(this, "locomotion", 5, this::locomotion));
        controllers.add(new AnimationController<>(this, "action", 2, state -> PlayState.STOP)
                .triggerableAnim("attack", ATTACK));
        controllers.add(new MarkedDeathController<>(this, this::damageState)
                .triggerableAnim("stagger", STAGGER)
                // Sections 104-106. `SHAKE_RIDERS` is the hand-authored buck; see its Javadoc
                // for why the flinch placeholder could not be read from the rider's position.
                .triggerableAnim("shake", SHAKE_RIDERS));
    }

    /**
     * The damage layer, and the death is driven by <b>state</b> rather than by a one-shot
     * trigger - which is the difference between a corpse and a creature that falls over and
     * then gets back up.
     * <p>
     * <b>Why not {@code triggerAnim("damage", "death")}.</b> A triggered animation plays once
     * and the controller then returns to STOP. With every controller stopped GeckoLib falls
     * back to the model's bind pose, so after the 0.75 s death clip finished the creature
     * <b>stood back up</b> and held that pose until the corpse timer expired - which reads as
     * the death playing twice, because you see it collapse and then see it upright again.
     * <p>
     * Returning the animation from the test instead keeps the controller applying it for as
     * long as the entity is dying, and GeckoLib does not restart a {@code RawAnimation} that
     * is returned again while it is already the active one - so it plays once and holds its
     * last frame. That is exactly what a 60-second corpse needs.
     */
    private PlayState damageState(AnimationState<BehemothChargerEntity> state) {
        if (isDying()) {
            return state.setAndContinue(DEATH);
        }
        return PlayState.STOP;
    }

    @Override
    protected void playStaggerAnimation() {
        triggerAnim("damage", "stagger");
    }

    /**
     * Deliberately empty: the death clip is driven by {@link #damageState} off
     * {@code isDying()}, not by a trigger.
     * <p>
     * Firing a trigger here <b>as well</b> would start the clip twice - once from the trigger
     * and once from the state - and the two would fight over the rig.
     */
    @Override
    protected void playDeathAnimation() {
        // See the Javadoc - handled by damageState().
    }

    /**
     * How long the corpse stays: <b>60 seconds</b>.
     * <p>
     * A heavy unit's body is meant to be scenery you walk past, not something that evaporates
     * while you are still reloading. The 40-tick default was tuned for the Warrior's 1.8 s
     * clip; this one's death is 0.75 s, so the hold is what decides how long the kill reads
     * as having happened.
     * <p>
     * ⚠️ The cost is real: 1200 ticks per corpse, and they do not despawn early. If a mission
     * piles up bodies, this is the number to lower.
     */
    @Override
    protected int deathHoldTicks() {
        return 20 * 60;
    }

    /**
     * The Charger does not call for reinforcements.
     * <p>
     * {@code reinforcementCallerWeight} is 0 in the JSON (§124), so this should never fire.
     * It is implemented rather than left to throw because the hook is abstract and a heavy
     * armoured unit squatting to call a bug breach is the opposite of its design intent -
     * better to play nothing than to inherit the Warrior's pose by accident.
     */
    @Override
    protected void playReinforcementCallAnimation() {
        // Intentionally empty - see the Javadoc.
    }

    @Override
    public AnimatableInstanceCache getAnimatableInstanceCache() {
        return cache;
    }

    @Override
    public double getTick(Object entity) {
        return this.tickCount;
    }

    // ------------------------------------------------------------------ goals

    @Override
    protected void registerGoals() {
        this.goalSelector.addGoal(0, new com.myhd2.hd2enemies.entity.terminid.goal
                .GroupPatrolGoal(this));
        this.goalSelector.addGoal(1, new MeleeAttackGoal(this, 1.0D, false) {
            @Override
            public boolean canUse() {
                // A charging Charger must not stop to bite mid-run.
                return !isChargingOrPreparing() && super.canUse();
            }

            @Override
            public boolean canContinueToUse() {
                return !isChargingOrPreparing() && super.canContinueToUse();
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

    /**
     * Section 120: the corpse is not a platform.
     * <p>
     * Detach happens on ENTERING the dying state, not when the entity is finally removed.
     * The body is held for 60 seconds (see {@link #deathHoldTicks()}), and a rider left
     * standing on it for that long would be standing on something the game has already
     * decided is dead - and would be dropped abruptly a minute later with no explanation.
     */
    @Override
    public boolean beginDeath() {
        boolean first = super.beginDeath();
        if (first && level() instanceof net.minecraft.server.level.ServerLevel sl) {
            rideableSurface().detachAll(sl);
        }
        return first;
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Monster.createMonsterAttributes();
    }

    // ================================================================== SHAKE RIDERS (104-107)

    /**
     * How long between shakes. Section 105 is explicit that a shake without a cooldown makes it
     * impossible to ever stay on the creature, so the cooldown is part of the feature and not a
     * tuning afterthought.
     */
    private static final int SHAKE_COOLDOWN_TICKS = 160;

    /**
     * The telegraph. Section 105 wants the shake to be visible BEFORE it throws anyone, and
     * section 106 wants the ejection driven off the animation rather than off a timer that
     * happens to be near it.
     * <p>
     * 12 ticks = 0.60 s, and that is <b>not a free number</b>: the authored
     * {@link #SHAKE_RIDERS} clip puts its largest kick at exactly t=0.60 s, so the eject
     * lands on the beat. Changing this constant without moving the clip's peak breaks that
     * alignment, and the failure is subtle - the throw happens, just slightly off the
     * animation, which reads as lag rather than as a bug.
     */
    private static final int SHAKE_WINDUP_TICKS = 12;

    private int shakeCooldown;
    private int shakeWindup;

    /**
     * Sections 104-107: buck the riders off.
     *
     * <p>Only when someone is actually riding - a Behemoth that shakes an empty back is wasted
     * animation and, worse, makes the tell unreadable, because the player learns the clip does
     * not always mean something.
     */
    private void tickShakeRiders() {
        if (shakeCooldown > 0) {
            shakeCooldown--;
        }
        if (isDying() || isStaggered()) {
            return;
        }
        if (shakeWindup > 0) {
            if (--shakeWindup == 0 && level() instanceof net.minecraft.server.level.ServerLevel sl) {
                int thrown = rideableSurface().shakeOff(sl, SHAKE_OUTWARD, SHAKE_UPWARD);
                // Say so when the buck lands on nobody. Without this the only visible symptom
                // of "every rider is in creative" is a creature that appears to shake for no
                // reason, which is the same silent-failure shape as the rest of this file.
                if (thrown == 0) {
                    com.myhd2.hd2enemies.HD2Enemies.logger().debug(
                            "[{}] shake: nobody thrown (all riders creative/spectator)",
                            getUUID());
                }
                shakeCooldown = SHAKE_COOLDOWN_TICKS;
            }
            return;
        }
        if (shakeCooldown > 0 || rideableSurface().supportedCount() == 0) {
            return;
        }
        if (getTarget() == null && getDeltaMovement().horizontalDistanceSqr() > 0.01D) {
            // Mid-charge is not the moment to stop and buck; it would read as a stumble.
            return;
        }
        triggerAnim("damage", "shake");
        shakeWindup = SHAKE_WINDUP_TICKS;
    }

    /** POC. HD2 has no shake; this is a PROJECT EXTENSION and the numbers are ours. */
    private static final double SHAKE_OUTWARD = 0.9D;
    private static final double SHAKE_UPWARD = 0.55D;

    /** Section 197: force a shake, for testing. */
    public void forceShake() {
        shakeCooldown = 0;
        shakeWindup = SHAKE_WINDUP_TICKS;
        triggerAnim("damage", "shake");
    }

    public int shakeCooldownTicks() {
        return shakeCooldown;
    }

    // ================================================================== rideable surface
    //
    // PROJECT EXTENSION (0005H sections 74-123). HD2 does not let Helldivers ride a Charger;
    // this is a MyHD2 feature, and the report must say so.

    /**
     * The standable patches on the back, in carrier-local blocks.
     *
     * <p><b>⚠️ These use {@code SurfaceTransform}'s convention, which is NOT the resolver's.</b>
     * The two look similar and are not:
     * <pre>
     *   TerminidHitResolver.worldToLocal   lz = dx*sin - dz*cos   -> Z FLIPS (Bedrock: -Z forward)
     *   SurfaceTransform.worldToLocal      lz = dx*sin + dz*cos   -> plain rotation, no flip
     * </pre>
     * The ride surface uses {@code SurfaceTransform}, so a point on the visible FRONT of the
     * creature (world +Z at yaw 0, where the head is) has a POSITIVE local Z. Reading the
     * resolver's convention across to here put all three patches behind the creature - and then
     * "fixing" them for a flip that does not exist here moved them there twice.
     *
     * <p>{@code SurfaceTransform} also applies NO scale on any axis, so these are plain world
     * offsets in blocks from the creature's feet.
     *
     * <p>Heights come from the part volumes in the species JSON (which are computed from the
     * real bone geometry), multiplied by {@code hitTransform.scale} for world height:
     * <pre>
     *   torso_armor   top at world Y 3.13, spans world Z -0.96.. 0.77
     *   rear_armor    top at world Y 2.60, spans world Z -2.63..-0.48
     *   head          occupies world Z -0.29.. 2.36   -> patches start behind it
     *   model top     world Y 3.37
     * </pre>
     * So the back slopes down toward the tail and the three patches follow it.
     *
     * <p>Gaps between the patches are deliberate: the player falls through them, which is what
     * stops the surface from covering the spikes and the air beside the body (section 85).
     */
    private static final java.util.List<com.myhd2.hd2enemies.surface.RideSurfacePatch>
            SURFACE_PATCHES = java.util.List.of(
            // Front of the back: over the torso shell, the highest and widest part.
            new com.myhd2.hd2enemies.surface.RideSurfacePatch(
                    0, "back_front", -1.10D, -0.90D, 1.10D, 0.10D,
                    com.myhd2.hd2physicslab.collision.ChargerDeck.ENABLED ? 3.09D : 3.35D),
            // Middle: the shell has started to slope down.
            new com.myhd2.hd2enemies.surface.RideSurfacePatch(
                    1, "back_mid", -1.00D, -1.90D, 1.00D, -0.90D,
                    com.myhd2.hd2physicslab.collision.ChargerDeck.ENABLED ? 2.80D : 3.00D),
            // Rear: over the tail plates, the lowest of the three.
            new com.myhd2.hd2enemies.surface.RideSurfacePatch(
                    2, "back_rear", -0.85D, -2.80D, 0.85D, -1.90D, 2.75D));

    private com.myhd2.hd2enemies.surface.RideableSurfaceComponent surface;

    @Override
    public com.myhd2.hd2enemies.surface.RideableSurfaceComponent rideableSurface() {
        if (surface == null) {
            surface = new com.myhd2.hd2enemies.surface.RideableSurfaceComponent(
                    SURFACE_PATCHES);
        }
        return surface;
    }

    /**
     * The logical back frame: the creature's feet position and body yaw.
     *
     * <p>Position and yaw only, for now (work order section 83). Deliberately NOT read from a
     * render bone - see {@code SurfaceTransform}'s Javadoc for why that is not a shortcut worth
     * taking.
     */
    @Override
    public com.myhd2.hd2enemies.surface.SurfaceTransform getSurfaceTransform() {
        return new com.myhd2.hd2enemies.surface.SurfaceTransform(position(), getYRot());
    }
}
