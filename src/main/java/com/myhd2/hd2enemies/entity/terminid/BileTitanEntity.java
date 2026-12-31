package com.myhd2.hd2enemies.entity.terminid;

import com.myhd2.hd2enemies.combat.TitanTorsoWound;
import com.myhd2.hd2enemies.combat.bile.BileAcidMath;
import com.myhd2.hd2enemies.combat.bile.BileAcidStream;
import com.myhd2.hd2enemies.combat.bile.BileMouthKinematics;
import com.myhd2.hd2enemies.combat.bile.BileSpitPhase;
import com.myhd2.hd2enemies.data.TerminidPartDefinition;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.network.BileAcidSyncPayload;
import com.myhd2.hd2physicslab.CombatGait;
import com.myhd2.hd2physicslab.M55Pose;
import com.myhd2.hd2physicslab.NativeAction;
import com.myhd2.hd2physicslab.TitanAttackPose;
import com.myhd2.hd2physicslab.TitanAttackRig;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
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
 * Terminid Bile Titan - the SUPER_HEAVY end of the roster.
 *
 * <p><b>HD2's internal name for this unit is {@code cha_strider}, not {@code cha_bile_titan}.</b>
 * The game ships no {@code bile_titan} unit at all - only an audio bank with that name. See
 * section 1.1 for the evidence chain (a bone-name
 * reverse lookup, which is the only method that works when a display name has no file behind it).
 *
 * <p><b>What this class is.</b> Everything the Titan shares with the other four species - body
 * parts, armour, the damage pipeline, hit resolution, broken-part sync, stagger timers, the death
 * hold, group membership - comes from {@link TerminidEntity}. What is here is only what is
 * genuinely the Titan's: its clip set, the sac rule, and its size.
 *
 * <p><b>The clip keys are NOT hand-typed.</b> Every key below was copied out of
 * {@code terminids/tools/hd2_extract/bile_titan.clipmap.json}, which
 * {@code hd2_clip_map_bile_titan.py} generates from the labelled browser export. Typing a 64-bit
 * hash from a report is exactly the transcription that produces a creature playing the wrong
 * animation and reporting nothing. <b>Re-generate the map rather than editing a key here.</b>
 */
public class BileTitanEntity extends TerminidEntity implements GeoEntity {

    public static final ResourceLocation SPECIES =
            ResourceLocation.fromNamespaceAndPath("hd2enemies", "bile_titan");

    /**
     * Render scale, kept in step with {@code hitTransform.scale} in the JSON.
     *
     * <p>1.0, not something larger: the geo already measures 6.81 x 6.28 x 7.58 blocks at scale
     * 1.0, which is the biggest thing on the field by a wide margin (the Behemoth is 4.05 x 3.60 x
     * 5.48 at its 1.5). Scaling this one up as well would make it a landmark rather than a unit.
     *
     * <p>The collision box in {@code HD2Entities} is built from this constant and the hit resolver
     * divides world offsets by it, so the two must agree - a mismatch makes every shot read as BODY.
     */
    public static final double MODEL_SCALE = 1.0D;

    // The navigation box ends below the carapace. The renderer can sample
    // the actual shell once it has applied this frame's animation.
    private boolean bodyFirePending;

    @Override
    protected void spawnBurningParticles() {
        bodyFirePending = true;
    }

    /** At most one visible pass per client tick, with no off-screen backlog. */
    public boolean takeBodyFire() {
        boolean pending = bodyFirePending;
        bodyFirePending = false;
        return pending && isOnFire();
    }

    /**
     * How long the corpse stays before removal, in ticks. 1200 = 60 s, matching the Behemoth: a
     * SUPER_HEAVY is supposed to fall over and STAY, so the body is scenery for a while. The
     * collision box keeps its footprint during the hold, which is why the collision design has to
     * leave the legs walkable - see.
     */
    private static final int DEATH_HOLD_TICKS = 1200;

    // ------------------------------------------------------------------ clips
    //
    // Keys are `animation.bile_titan.<short>`, except for the 18 clips whose HD2 names resolved,
    // which keep their whole sanitised path (`cha_strider.animations.walk`). All of them come from
    // bile_titan.clipmap.json.
    private static final String P = "animation.bile_titan.";

    /** 0x10fff9985c880370 - 待机, 12.48 s, in place. The user labelled two idles; this is the long one. */
    private static final RawAnimation IDLE = RawAnimation.begin().thenLoop(P + "0x10fff9985c880370");
    /** cha_strider/animations/walk - HD2's own name. */
    private static final RawAnimation WALK =
            RawAnimation.begin().thenLoop(P + "cha_strider.animations.walk");
    /** walk_limp - what it does on a broken leg. */
    private static final RawAnimation WALK_LIMP =
            RawAnimation.begin().thenLoop(P + "cha_strider.animations.walk_limp");
    /** walk_slow_limp - two legs gone. */
    private static final RawAnimation WALK_SLOW_LIMP =
            RawAnimation.begin().thenLoop(P + "cha_strider.animations.walk_slow_limp");

    // ---- 转弯（2026-10-01，槽位来自 bile_titan.clipmap.json）----
    //
    // 之前泰坦转弯是**原地瞬间转向** —— 没有转身动作，看起来像被转盘扭过去。
    // HD2 的转弯片段一直都在（`clipmap` 的 locomotion 槽位早标好了），只是没人接。
    //
    // 取 `turn_left` / `turn_right` 这一对（**带半径**的那种，不是 `turn_left_place`）：
    //   turn_left  0x595fc8dbb141b3e2  2.0s  turn −90.2°  disp 18.2
    //   turn_right 0x7fd7571b08944d1d  2.0s  turn +60.1°  disp 14.2
    // 两者的转身角度不同（90 vs 60），但**不影响观感** —— 片段只是"转身时的腿部动作"，
    // 真正的朝向由 `yBodyRot` 驱动，转到目标角就切回 walk/idle。
    // 用 `thenLoop` 而不是 `thenPlay`：转向可能持续好几秒，单次播完会回 bind pose
    // （`hd2_sync_loop.py` 会据此把这两个片段设成 loop: true）。
    private static final RawAnimation TURN_LEFT =
            RawAnimation.begin().thenLoop(P + "0x595fc8dbb141b3e2");
    private static final RawAnimation TURN_RIGHT =
            RawAnimation.begin().thenLoop(P + "0x7fd7571b08944d1d");

    // ---- 踩踏（，2026-10-02 补）----
    //
    // `clipmap` 的 action 槽位早有 `stomp`（`0xcaf04b3ad0568115`，3.0 s），Java 里一直没接。
    // 用 `thenPlay` 而不是 `thenLoop` —— 单次动作，播完回 locomotion
    // （`hd2_sync_loop.py` 会据此把它设成 loop: false）。
    private static final RawAnimation STOMP =
            RawAnimation.begin().thenPlay(P + "0xcaf04b3ad0568115");
    private static final RawAnimation RAPID_STOMP =
            RawAnimation.begin().thenPlay(P + "rapid_stomp");

    // ------------------------------------------------------------------ locomotion state
    //
    // ⚠️⚠️ **为什么"走还是待机"要同步，而不是在客户端现算。**
    //
    // `locomotion` 这个控制器在**客户端**求值（GeckoLib 拿它的结果驱动骨骼）。而这一族
    // 实体上"在不在动"的三个输入在客户端**全都不是真的**：
    //
    //   * `getTarget()`      —— `Mob.target` 是一个普通私有字段，**不在 `defineSynchedData`
    //                           里**（核对 21.1.249 反编译源码 `net.minecraft.world.entity.Mob`：
    //                           那里只同步了 `DATA_MOB_FLAGS_ID`）。⇒ **客户端上它恒为 null。**
    //   * `getDeltaMovement()` —— 客户端不跑实体物理，只有服务端在积分。
    //   * `walkAnimation`      —— 客户端会更新，但那是插值出来的，不能当权威。
    //
    // 2026-09-29 的实测正是被第一条坑掉的：旧代码末行是
    // `getTarget() != null ? WALK : IDLE`，客户端 `getTarget()` 恒 null
    // ⇒ **无论速度闸门怎么判，客户端都播 IDLE**（一个 12.48 秒的原地待机，肉眼看就是
    // "走路完全没有动画"）；而断腿那条路在 `crawlClip()` 就提前返回了，绕过了这个三元式
    // ⇒ "把腿肉打掉反而有动画了"。两个现象同一个根因。
    //
    // 修法照抄本模块已经实机通过的两个物种（`WarriorEntity` / `BehemothChargerEntity`）：
    // **服务端算，同步一个 int，客户端只读它。**
    private static final int LOCO_IDLE = 0;
    private static final int LOCO_WALK = 1;
    private static final int LOCO_TURN_LEFT = 2;
    private static final int LOCO_TURN_RIGHT = 3;
    private static final int LOCO_STOMP = 4;
    private static final int LOCO_RAPID = 5;

    // Tick windows are defined by TitanStomp alongside the retimed double strike.
    /** HD2 wiki.gg: Bile Titan Stomp = 1,000 melee damage. */
    private static final float STOMP_DAMAGE = 1000.0F;
    /** 击退强度（格/tick 的水平速度）。 */
    private static final double STOMP_KNOCKBACK = 1.6D;

    private TitanStomp stomp;
    private int stompAge;
    private java.util.UUID stompTargetId;
    private boolean rightFirst;
    private Vec3 lockedFoot;
    private final TitanAttackPose attackPose = new TitanAttackPose();
    private final java.util.Map<String, M55Pose.Channels> attackJoints = new java.util.HashMap<>(8);
    private final java.util.Map<String, M55Pose.Channels> nextJoints = new java.util.HashMap<>(8);
    private M55Pose.Channels lastSprayHead;
    private Vec3 retractFrom;
    /** 踩踏冷却，避免连续触发。 */
    private int stompCooldown = 0;

    /**
     * 一 tick 内 yaw 变化多少度算"在转身"，而不是走路的微调方向。
     *
     * <p>比巨兽强袭虫的 4.0 小 —— 泰坦是 SUPER_HEAVY，转向更慢，
     * 同样的阈值会让它"明明在转却不播转身片段"。3°/tick = 60°/秒，
     * 对一只十几米高的生物来说已经是明显的转向动作。
     */
    private static final float TURN_RATE_DEG = 3.0F;

    /**
     * 每 tick 允许的最大转身角度 —— **泰坦转身慢，这是实机要求的**。
     *
     * <p>2026-10-02 用户：「有动画但还是秒转」。日志实测 AI 会在**一个 tick 内**把朝向
     * 跳 90°（`peak|dyaw|=90`）—— 动画在播，但身体已经转完了，两者脱节。
     *
     * <p>取值依据：转身片段 `turn_left` 是 **2.0 秒转 90°**（`clipmap` 的 `turn` 字段），
     * 即 45°/秒 = **2.25°/tick**。取 2.5 让实体略快于动画，避免动画播完还没转到位。
     *
     * <p>⇒ 转身 90° 约 1.8 秒，掉头 180° 约 3.6 秒。**慢是有意的** —— 这是 SUPER_HEAVY。
     * 觉得太慢/太快就调这一个数。
     */
    private static final float MAX_TURN_PER_TICK = 2.5F;

    /** 上一次限速后的朝向 —— {@link #clampTurnRate()} 用。 */
    private float lastClampYaw = 0.0F;
    private boolean hasClampYaw = false;

    /**
     * AI **想要**转多少度（限速之前的原始意图）。
     *
     * <p>⚠️ 转向判定必须用这个，不能用"实际转了多少" —— 限速之后实际转向恒定
     * 等于 {@link #MAX_TURN_PER_TICK}，**走路时微调方向和真正掉头长得一模一样**，
     * 判据就废了。意图是限速前的原始值，两者才分得开。
     */
    private float wantTurn = 0.0F;

    /**
     * 把这一 tick 的转身量夹到 {@link #MAX_TURN_PER_TICK} 以内。
     *
     * <p>同时改 `yRot` / `yBodyRot` / `yHeadRot` 三个：`yRot` 决定移动方向，
     * **`yBodyRot` 才是渲染用的那个**（GeckoLib 的渲染器读它），只改一个会出现
     * "身体转了但朝向没转"这类半吊子状态。
     *
     * <p>在 {@code tick()} 里、{@code computeLocomotion()} **之前**调用 ——
     * 后者读的就是这一 tick 实际转了多少。
     */
    private void clampTurnRate() {
        float yaw = this.getYRot();
        if (!hasClampYaw) {
            lastClampYaw = yaw;
            hasClampYaw = true;
            wantTurn = 0.0F;
            return;
        }
        float wanted = (float) net.minecraft.util.Mth.wrapDegrees(yaw - lastClampYaw);
        this.wantTurn = wanted;
        if (Math.abs(wanted) > MAX_TURN_PER_TICK) {
            float limited = lastClampYaw + Math.signum(wanted) * MAX_TURN_PER_TICK;
            this.setYRot(limited);
            this.yBodyRot = limited;
            this.yHeadRot = limited;
            yaw = limited;
        }
        lastClampYaw = yaw;
    }

    /** 诊断窗口内见过的最大 |dyaw| —— 转弯没生效时靠它定位。 */
    private float turnPeak = 0.0F;
    /** 诊断打印间隔（tick）。查完转弯就删掉这个常量和上面那两行。 */
    private static final int TURN_LOG_TICKS = 60;

    /**
     * 转身状态保持多少 tick。
     *
     * <p>⚠️ **这是转弯能不能被看见的关键。** 实测（2026-10-02 服务端日志
     * `[TURNDBG]`）：泰坦的 AI 是**瞬间**改朝向的 —— 一个 tick 内 `dyaw` 就到 90°，
     * 下一 tick 归 0。没有这个保持窗口，转身片段只播 **1 tick = 1/20 秒**，
     * 肉眼完全看不到，看起来就是"直接原地转过去"（用户两次反馈的原话）。
     *
     * <p>20 tick = 1 秒：足够看清四条腿倒步的动作，又不会在转完之后还继续演。
     * 转身片段本身是 2.0 秒的循环，所以 1 秒处切走不会有跳变。
     */
    private static final int TURN_HOLD_TICKS = 20;

    /** 剩余保持 tick 与方向（+1 右 / −1 左）。 */
    private int turnHold = 0;
    private int turnDir = 0;

    public static final String[] LOCO_CLIPS = {
            P + "0x10fff9985c880370",
            P + "cha_strider.animations.walk",
            P + "0x595fc8dbb141b3e2",
            P + "0x7fd7571b08944d1d",
            P + "0xcaf04b3ad0568115",
            P + "rapid_stomp"
    };
    public static final String[] LOOP_CLIP_NAMES = {
            LOCO_CLIPS[0], LOCO_CLIPS[1], LOCO_CLIPS[2], LOCO_CLIPS[3]
    };

    /** Alias to base DATA_LOCOMOTION retained for compat/youer-bridge TitanStateAccess compatibility. */
    @SuppressWarnings("unused")
    private static final EntityDataAccessor<Integer> DATA_LOCOMOTION = TerminidEntity.DATA_LOCOMOTION;
    private static final EntityDataAccessor<Boolean> DATA_TORSO_WOUND =
            SynchedEntityData.defineId(BileTitanEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<CompoundTag> DATA_ATTACK_POSE =
            SynchedEntityData.defineId(BileTitanEntity.class, EntityDataSerializers.COMPOUND_TAG);
    private final TitanTorsoWound torsoWound = new TitanTorsoWound();
    private CompoundTag lastAttackPoseTag;

    /**
     * 速度闸门：平方值，单位是（格/tick）²。
     *
     * <p><b>⚠️ 这个阈值已经被实测数据判过死刑了，留着只作参考。</b>
     * 2026-09-29 19:04 实测（destroyer 日志）：泰坦走路时
     * <b>每 tick 位移 0.0205 格（= 0.41 格/秒），位移² = 0.000418</b>。
     * 也就是说它**正好压在** 0.0004 这条线上 —— 判定每秒在"走/待机"之间来回翻，
     * 而改动前那条 0.0016 则**永远判不出"走"**。这就是"走路完全没有动画"的真因。
     *
     * <p>所以现在不再用单点阈值，改用 {@link #STILL_EPSILON_SQR} + 去抖计数：
     * 只要还动就一直是"走"，连续 {@link #STILL_TICKS_TO_IDLE} tick 几乎没动才回"待机"。
     */
    private static final double WALK_SPEED_SQR = 0.0004D;
    /** 走路动画自身的速度阈值，用来兜住"刚起步那一两 tick"。 */
    private static final float WALK_ANIM_SPEED = 0.15F;

    /**
     * 低于这个位移²就算"这一 tick 没动"。
     *
     * <p>2.5e-5 = 0.005 格/tick ≈ 0.1 格/秒。实测把它和"在走"分得很开：
     * 走路 3.2e-4~4.2e-4，站住 0~1.6e-5 —— 中间隔着一个数量级，所以这条线不敏感。
     */
    private static final double STILL_EPSILON_SQR = 2.5E-5D;
    /** 连续这么多 tick 几乎没动，才判定为"停了"。0.5 秒，足够滤掉寻路抖动。 */
    private static final int STILL_TICKS_TO_IDLE = 10;

    /** 已经连续多少 tick 几乎没动 —— 去抖用，见 {@link #STILL_EPSILON_SQR}。 */
    private int stillTicks = 0;

    private final AnimatableInstanceCache cache = GeckoLibUtil.createInstanceCache(this);

    /** Set once the alert clip has fired for the current target; cleared when it is lost. */
    private boolean alerted = false;
    /** Set once the enrage clip has fired. Never cleared - it is a one-time beat. */
    private boolean enraged = false;

    // ------------------------------------------------------------------ bile attack state
    //
    // Numbers are HD2's (see BILE-TITAN-HD2-DATA-AUDIT.md section 3); ballistic stream physics
    // and swept CCD volumes live in BileAcidStream / BileAcidMath / BileMouthKinematics and are
    // shared identically by server damage settlement and client GLSL rendering.
    //
    /** Aggressive pursuit: 14s ranged bile cooldown so Titan strongly favours closing to stomp. */
    private static final int BILE_COOLDOWN_TICKS = 280;
    /**
     * One damage settlement per target every 5 ticks = 4 per second, which is HD2's stated cap
     * ("no more than 4 times per second" from patch 1.000.400).
     */
    private static final int BILE_PULSE_INTERVAL = 5;
    /** Tighter ranged engagement band (9-21 blocks): forces Titan to chase hard instead of camping at 30m. */
    private static final double BILE_MIN_RANGE = 9.0D;
    private static final double BILE_MAX_RANGE = 21.0D;
    /** HD2 direct damage, and the blast that rides with it. */
    private static final float BILE_DIRECT_DAMAGE = 60.0F;
    private static final float BILE_BLAST_DAMAGE = 85.0F;
    /** POC: how far the aim may drift during the windup, degrees per tick. */
    private static final double BILE_TRACK_DEG_PER_TICK = 1.5D;

    private BileSpitPhase bilePhase = BileSpitPhase.NONE;
    /** Tick counter inside the current phase (resets on phase change). */
    private int bilePhaseTicks = 0;
    /** Elapsed ticks since BURST began (drives BileMouthKinematics ACTIVE_LOCAL lookup). */
    private int bileActiveTicks = 0;
    private int bileCooldownTicks = 0;
    private boolean snapSpray;
    private long bileStartTick;
    /** Monotonic stream identifier distinguishing separate spit arcs on the client. */
    private int bileStreamId = 0;
    /** Aimed world point tracked during BUILDUP and locked at BURST eruption. */
    private Vec3 bileAimPoint = Vec3.ZERO;
    /**
     * Shared deterministic ballistic stream + splash simulator. Continues stepping after spit
     * stops, staggers, or the Titan dies so already-emitted airborne acid finishes its flight.
     */
    private final BileAcidStream bileStream = new BileAcidStream();
    /**
     * Who the spray is aimed at, as a UUID (never a strong Entity reference;).
     */
    private java.util.UUID bileTargetId = null;
    /**
     * Last server game tick each target UUID received bile damage (enforces 5-tick cadence and
     * zero duplicate settlement across multiple overlapping segments in the same tick).
     */
    private final java.util.Map<java.util.UUID, Long> bileHitTick = new java.util.HashMap<>();
    /** Scratch per-tick damage accumulator so overlapping segments settle once at max damage. */
    private final java.util.Map<java.util.UUID, Float> bileTickDamage = new java.util.HashMap<>();

    public BileTitanEntity(EntityType<? extends Monster> type, Level level) {
        super(type, level);
        // The largest unit in the roster: worth more than the Behemoth, and there are far fewer.
        this.xpReward = 40;
    }

    // LivingEntity pushes an overlapping neighbour via other.push(this). Exempt the
    // player/Titan pair in both directions, including client movement prediction.
    // The white navigation box extends down to the ground between the four legs.
    // Directed knockback uses push(x,y,z) and the one-way deck has its own collision.
    @Override
    public void push(net.minecraft.world.entity.Entity other) {
        if (!(other instanceof Player)) super.push(other);
    }

    @Override
    protected void doPush(net.minecraft.world.entity.Entity other) {
        if (!(other instanceof Player)) super.doPush(other);
    }

    /** Render bounds from the  geometry, independent of the small navigation and hit box. */
    @Override
    public net.minecraft.world.phys.AABB getBoundingBoxForCulling() {
        var box = super.getBoundingBoxForCulling();
        double scale = com.myhd2.hd2physicslab.MeshHit.renderScaleOf(this);
        if (!(scale > 0) || !Double.isFinite(scale)) return box;
        // visible_bounds_width 16, height 14, offset [0, 2.4, 0].
        double r = 8 * scale;
        var visible = new net.minecraft.world.phys.AABB(getX() - r, getY() - 4.6 * scale, getZ() - r,
                getX() + r, getY() + 9.4 * scale, getZ() + r);
        if (distanceToSqr(xOld, yOld, zOld) <= 16)
            visible = visible.expandTowards(xOld - getX(), yOld - getY(), zOld - getZ());
        return box.minmax(visible);
    }

    // CombatGait and Collapse can publish a new root after this entity's tick.
    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
        super.onSyncedDataUpdated(key);
        if (key == DATA_ATTACK_POSE) attackPose.accept(entityData.get(DATA_ATTACK_POSE));
        if (this instanceof com.myhd2.hd2physicslab.collision.TitanDeck.Source deck
                && !level().isClientSide() && key == com.myhd2.hd2physicslab.LabPose.POSE) {
            deck.hd2deck$update();
        }
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_TORSO_WOUND, false);
        builder.define(DATA_ATTACK_POSE, new CompoundTag());
    }

    @Override
    public String activeLocomotionClip() {
        int loco = locomotionState();
        return loco >= 0 && loco < LOCO_CLIPS.length ? LOCO_CLIPS[loco] : LOCO_CLIPS[0];
    }

    @Override
    protected boolean canEnterBleedOnZeroHealth() {
        return false;
    }

    @Override
    protected boolean hasActiveInterruptingAction() {
        return isSpittingBile() || getLastHurtByMob() != null;
    }

    @Override
    protected boolean hasAdditionalAiHold() {
        return bileOwnsNoAi;
    }

    public TitanAttackPose attackPose() { return attackPose; }

    public boolean hasAttackPose() { return !entityData.get(DATA_ATTACK_POSE).isEmpty(); }

    // Reuse the art's "core" bit only in the pose. Marking the relay broken in
    // TerminidPartState would disable subsequent hits and change actual gameplay.
    @Override
    public long visualMask() {
        long mask = super.visualMask();
        if (!getEntityData().get(DATA_TORSO_WOUND)) return mask;
        var core = definition().part("core");
        return core == null ? mask : mask | core.bit();
    }

    public float torsoDamage() { return torsoWound.damage(); }

    public void recordTorsoDamage(String part, String bone, float transferred) {
        if (level().isClientSide()) return;
        if (torsoWound.record(isPartBroken("torso_armor"), part, bone, transferred)) {
            getEntityData().set(DATA_TORSO_WOUND, true);
            com.myhd2.hd2enemies.HD2Enemies.logger().info(
                    "[HD2Enemies] Titan {} exposed torso shattered, visualMask=0x{}",
                    debugName(), Long.toHexString(visualMask()));
        }
    }

    @Override
    public void debugResetPart(TerminidPartDefinition part) {
        super.debugResetPart(part);
        if (part != null && ("torso_armor".equals(part.id()) || "core".equals(part.id()))) {
            torsoWound.restore(false, 0);
            getEntityData().set(DATA_TORSO_WOUND, false);
        }
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        if (torsoDamage() > 0) {
            CompoundTag wounds = tag.getCompound("Hd2Wounds");
            wounds.putFloat("scar.torso_core", torsoDamage());
            tag.put("Hd2Wounds", wounds);
        }
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        torsoWound.restore(isPartBroken("torso_armor"), tag.getCompound("Hd2Wounds").getFloat("scar.torso_core"));
        getEntityData().set(DATA_TORSO_WOUND, torsoWound.severe());
    }

    @Override
    public ResourceLocation speciesId() {
        return SPECIES;
    }

    /**
     * Warns when the JSON's render scale drifts from {@link #MODEL_SCALE}.
     *
     * <p>The collision box is fixed at entity-type registration, before any resource reload, so the
     * two numbers cannot be derived from each other. The last time they disagreed on another
     * species, every shot resolved to BODY and it looked like a hit-detection bug.
     */
    @Override
    protected void onDefinitionApplied() {
        double jsonScale = hitTransform().scale();
        if (Math.abs(jsonScale - MODEL_SCALE) > 1.0E-6D) {
            com.myhd2.hd2enemies.HD2Enemies.logger().warn(
                    "[HD2Enemies] BileTitan hitTransform.scale={} but MODEL_SCALE={} - the "
                            + "collision box and the hit volumes now disagree; fix the JSON "
                            + "or the constant",
                    jsonScale, MODEL_SCALE);
        }
    }

    // ---------------------------------------------------------------- species behaviour

    /**
     * Consumes {@code DISABLE_BILE}.
     *
     * <p>The base class routes anything it cannot interpret here, so that it never has to know
     * about bile. {@code DISABLE_BILE} is a separate effect from {@code DISABLE_ATTACK_LEFT} on
     * purpose: that one disables one side of a symmetric pair, this one disables a whole attack
     * mode - killing the left sac must not leave a working half-spray.
     *
     * <p>Both sacs set the same flag. HD2 lists two of them, but the effect it describes is
     * "it can no longer spit", not "it can spit from the remaining half".
     *
     * <p><b>Only {@code DISABLE_BILE} is handled here.</b> {@code SLOW_MOVEMENT} never reaches a
     * species hook at all - {@code TerminidEntity}'s own switch swallows it, because the movement
     * penalty is a lookup table in the definition that is read wherever speed is computed. Adding
     * a case for it here would be dead code.
     */
    /** Either destroyed sac cancels the entire windup or active spray immediately (airborne acid finishes). */
    @Override
    protected void onSpeciesPartDestroyed(TerminidPartDefinition part,
                                          TerminidPartDefinition.OnDestroyed effect) {
        if (effect == TerminidPartDefinition.OnDestroyed.DISABLE_BILE) {
            if (bilePhase != BileSpitPhase.NONE) {
                interruptBileEmission();
                triggerAnim("action", "bile_interrupted");
            }
            com.myhd2.hd2enemies.HD2Enemies.logger().info(
                    "[HD2Enemies] {} bile spray disabled: {} destroyed",
                    debugName(), part.id());
        }
    }

    /** The synchronized damage mask also reflects restored wounds and debug repairs. */
    public boolean canSpitBile() {
        return !isPartBroken("sac_upper") && !isPartBroken("sac_lower");
    }

    /**
     * How many WHOLE legs have lost their plate.
     *
     * <p>The legs are twelve parts (4 legs x 3 segments, matching HD2's "Leg Armor (12)"), so
     * counting parts would report three times the number of legs. A leg counts as gone when
     * all three of its segments are broken - which is also why {@code movementPenalty} in the
     * JSON uses 3 / 6 / 9 rather than 1 / 2 / 3.
     */
    private int brokenLegCount() {
        int n = 0;
        for (String leg : new String[]{"fl", "fr", "bl", "br"}) {
            // ⚠️ **只看第 3 段（`leg_*_3_flesh`），因为那一段就是"看得见的那条腿"。**
            //
            // GMA 每条腿只有 `leg_1/2/3` 三根骨骼，而 `leg_3` 的网格是
            // **Y 1.9~6.5 的整条小腿**（占了腿的绝大部分）；`leg_1/2` 只是上面两个小段。
            // 实测日志（2026-09-29 17:29）：只断了 `leg_fl_3_flesh`，用户就已经
            // **看到整条腿消失了** —— 但当时的判据要求 1/2/3 三段肉全断，所以没触发，
            // 只能流血 10 秒后死。
            //
            // 判据必须挂在**玩家看得见的东西**上。看得见的那条腿 = `leg_3` 的网格，
            // 它的隐藏发生在 `leg_*_3_flesh` 断掉那一刻（hide `__dmg` / show `__gib`）。
            //
            // 肉箱嵌在甲箱里，甲没断时打不到肉，所以数肉就够。
            if (isPartBroken("leg_" + leg + "_3_flesh")) {
                n++;
            }
        }
        return n;
    }

    /**
     * 一条腿整个没了 = 直接死（用户 2026-09-29 决定）。
     *
     * <p><b>为什么挂在 {@code onPartBroken} 而不是改部位的 {@code onDestroyed}。</b>
     * {@code onDestroyed} 是**逐部位**触发的，而"腿断了"是**整条腿**的事 ——
     * 挂在部位上只能得到"任意一段断就死"，那是 48 个部位里任意一个，比现在脆 12 倍。
     * 挂在这里可以数完整条腿。
     *
     * <p>⚠️ <b>连带后果：{@code walk_limp} / {@code walk_slow_limp} 实际上不会播了。</b>
     * 腿全断的瞬间就死，而 limp 动作要活着才看得到。这不是 bug，是这个决定的必然结果 ——
     * 如果哪天想看到它跛行，就得把这里改回 {@code SLOW_MOVEMENT}。
     *
     * <p>共享血池一次带走多个部位时会连续调用本方法；{@code isDying()} 保证只杀一次。
     */
    @Override
    public void onPartBroken(TerminidPartDefinition part) {
        super.onPartBroken(part);
        if (!isDying() && brokenLegCount() >= 1) {
            com.myhd2.hd2enemies.HD2Enemies.logger().info(
                    "[HD2Enemies] {} lost a whole leg ({}) - killing outright",
                    debugName(), part == null ? "?" : part.id());
            killFromDamage();
        }
    }

    // ---------------------------------------------------------------- AI / attacks

    /**
     * Drives the bile attack, the alert beat and the enrage beat.
     *
     * <p><b>Server only, and deliberately not a {@code Goal}.</b> A Goal is re-evaluated from
     * scratch and cannot hold a multi-second state machine across ticks; the spray has a
     * windup, a four-second discharge and a cooldown, and it must not restart because the
     * target stepped behind a rock for one tick. So it is an explicit phase machine here,
     * which is also what the work order asks for (section 17: no booleans pretending to be a
     * state machine).
     */
    /**
     * 挨打 → 进僵直。
     *
     * <p>原来是 {@code HurtByTargetGoal} 负责"谁打我我就打谁"，那个 goal 已经删了，
     * 所以这里自己接管：**反击目标**（记下打你的人）+ **僵直**（重装单位被打要顿一下）。
     */
    @Override
    public boolean hurt(net.minecraft.world.damagesource.DamageSource source, float amount) {
        boolean hit = super.hurt(source, amount);
        if (hit && !this.level().isClientSide) {
            net.minecraft.world.entity.Entity attacker = source.getEntity();
            if (attacker instanceof net.minecraft.world.entity.LivingEntity le
                    && le.isAlive() && !isSameFaction(le)
                    && this.getTarget() == null) {
                if (canSpotTarget(le)) {
                    this.setTarget(le);
                } else {
                    alertFromHitDirection(le.position());
                }
            }
            if (amount >= 10.0F) {
                onTitanHurt();
            }
        }
        return hit;
    }

    @Override
    public void tick() {
        super.tick();
        if (this.level().isClientSide) {
            return;
        }
        // D16: Once dying, stop active AI/locomotion/bile emission; only finish already-airborne acid & clear attack pose once.
        if (isDying()) {
            if (bilePhase != BileSpitPhase.NONE) {
                interruptBileEmission();
            }
            if (!bileStream.isEmpty()) {
                stepBileStreamAndDamage();
            }
            if (lastAttackPoseTag != null || !entityData.get(DATA_ATTACK_POSE).isEmpty()) {
                lastAttackPoseTag = null;
                entityData.set(DATA_ATTACK_POSE, new CompoundTag());
            }
            return;
        }
        // ⚠️ 转向限速**必须在 computeLocomotion() 之前** —— 后者读的就是这一 tick 转过多少。
        clampTurnRate();
        attackJoints.clear();
        nextJoints.clear();
        // 自定义 AI —— 见 registerGoals() 的注释（一个原版 Goal 都不用）。
        tickTitanAi();
        // 选片用的运动状态在**这里**算好并同步出去 —— 客户端拿不到算出它的那三个输入。
        setLocomotionState(computeLocomotion());
        tickAlert();
        tickEnrage();
        tickBile();
        stepBileStreamAndDamage();
        if (isStaggered() || !isAlive()) attackJoints.clear();
        if (!attackJoints.isEmpty()) {
            CompoundTag packed = TitanAttackPose.pack(level().getGameTime(), attackJoints, nextJoints);
            if (!packed.equals(lastAttackPoseTag)) {
                lastAttackPoseTag = packed;
                entityData.set(DATA_ATTACK_POSE, packed);
            }
        } else if (lastAttackPoseTag != null || !entityData.get(DATA_ATTACK_POSE).isEmpty()) {
            lastAttackPoseTag = null;
            entityData.set(DATA_ATTACK_POSE, new CompoundTag());
        }
    }

    @Override
    public void remove(net.minecraft.world.entity.Entity.RemovalReason reason) {
        endStomp();
        attackPose.clear();
        attackJoints.clear();
        nextJoints.clear();
        lastSprayHead = null;
        retractFrom = null;
        bileStream.clear();
        bileHitTick.clear();
        bileTickDamage.clear();
        super.remove(reason);
    }

    @Override
    protected boolean staggerUsesNoAi() {
        return false;
    }

    @Override
    public boolean isEffectiveAi() {
        return super.isEffectiveAi() && !isStaggered();
    }

    /**
     * BUILDUP (30t, 10t after a stomp) -> BURST (8t) -> SUSTAINED (58t)
     * -> DECAY (14t) -> RESIDUAL_DRIP (24t) -> NONE.
     */
    private void tickBile() {
        if (bileCooldownTicks > 0) {
            bileCooldownTicks--;
        }
        if (isDying()) {
            return;
        }
        switch (bilePhase) {
            case NONE -> {
                if (!isStomping() && !isStaggered() && !isNoAi() && !isEmerging() && !isCallingReinforcement()
                        && !terrainNavigation.descending() && !terrainNavigation.detouring()
                        && bileCooldownTicks <= 0 && canSpitBile() && bileWanted()) {
                    startBile(getTarget(), false);
                }
            }
            case BUILDUP -> {
                if (level().getGameTime() == bileStartTick) return;
                if (snapSpray && !canFollowWithBile(bileTargetId)) {
                    interruptBileEmission();
                    triggerAnim("action", "bile_interrupted");
                    return;
                }
                trackTargetDuringWindup();
                int duration = snapSpray ? TitanStomp.SNAP_TICKS : BileSpitPhase.BUILDUP_TICKS;
                int charge = bilePhaseTicks * BileSpitPhase.BUILDUP_TICKS / duration;
                int pose = Math.max(0, bilePhaseTicks - 1);
                Vec3 mouth = mouthWorldPos(BileSpitPhase.BUILDUP, pose);
                var rig = TitanAttackRig.get();
                if (rig != null) {
                    mouth = windupPose(rig, attackJoints, bilePhaseTicks + 1, duration);
                    windupPose(rig, nextJoints, Math.min(duration, bilePhaseTicks + 2), duration);
                }
                float pressure = BileSpitPhase.BUILDUP.pressureAt(charge);
                boolean dripNow = (bilePhaseTicks % 6 == 4);
                Vec3 dripVel = Vec3.ZERO;
                if (dripNow) {
                    dripVel = new Vec3(
                            (getRandom().nextDouble() - 0.5D) * 0.06D,
                            -0.06D - getRandom().nextDouble() * 0.04D,
                            (getRandom().nextDouble() - 0.5D) * 0.06D)
                            .add(getDeltaMovement().scale(0.35D));
                    bileStream.emitResidualDrip(mouth, dripVel, pressure);
                }
                if (dripNow || bilePhaseTicks == 0 || bilePhaseTicks % 4 == 0) {
                    syncBilePacket(BileSpitPhase.BUILDUP, charge, bileStreamId,
                            dripNow ? BileAcidSyncPayload.FLAG_EMIT_DRIP : (byte) 0,
                            mouth, dripVel, pressure, 0.5F);
                }
                bilePhaseTicks++;
                if (bilePhaseTicks >= duration) {
                    beginActiveSpit();
                }
            }
            case BURST, SUSTAINED, DECAY -> {
                BileSpitPhase expected = BileSpitPhase.activeSubPhase(bileActiveTicks);
                if (expected != bilePhase) {
                    bilePhase = expected;
                    bilePhaseTicks = 0;
                }
                emitPressurizedStreamTick();
                bilePhaseTicks++;
                bileActiveTicks++;
                if (bileActiveTicks >= BileSpitPhase.ACTIVE_TOTAL_TICKS) {
                    enterResidualDrip();
                }
            }
            case RESIDUAL_DRIP -> {
                var rig = TitanAttackRig.get();
                TitanAttackRig.Jet settling = null;
                if (lastSprayHead != null && rig != null && bilePhaseTicks < 5 && !isStomping() && !isStaggered()) {
                    settling = rig.settle(lastSprayHead, bilePhaseTicks + 1, position(), yBodyRot, hitTransform().scale());
                    attackJoints.put("head", settling.head());
                    nextJoints.put("head", rig.settle(lastSprayHead, bilePhaseTicks + 2,
                            position(), yBodyRot, hitTransform().scale()).head());
                } else lastSprayHead = null;
                float pressure = BileSpitPhase.RESIDUAL_DRIP.pressureAt(bilePhaseTicks);
                if (bilePhaseTicks % 4 == 0 && pressure > 0.04F) {
                    Vec3 mouth = settling != null ? settling.mouth() : mouthWorldPos(BileSpitPhase.RESIDUAL_DRIP, bilePhaseTicks);
                    Vec3 forward = bodyForward();
                    Vec3 dripVel = forward.scale(0.05D + 0.04D * pressure)
                            .add((getRandom().nextDouble() - 0.5D) * 0.07D,
                                    -0.05D - getRandom().nextDouble() * 0.05D,
                                    (getRandom().nextDouble() - 0.5D) * 0.07D)
                            .add(getDeltaMovement().scale(0.5D));
                    bileStream.emitResidualDrip(mouth, dripVel, Math.max(0.2F, pressure));
                    syncBilePacket(BileSpitPhase.RESIDUAL_DRIP, bilePhaseTicks, -1,
                            BileAcidSyncPayload.FLAG_EMIT_DRIP,
                            mouth, dripVel, Math.max(0.2F, pressure), 0.85F);
                }
                bilePhaseTicks++;
                if (bilePhaseTicks >= BileSpitPhase.RESIDUAL_DRIP_TICKS) {
                    finishResidualDrip();
                }
            }
        }
    }

    private Vec3 windupPose(TitanAttackRig rig, java.util.Map<String, M55Pose.Channels> joints,
                            int age, int duration) {
        var aim = rig.aim(snapSpray ? NativeAction.SNAP : NativeAction.WINDUP, age - 2,
                age / (double) duration, position(), yBodyRot, hitTransform().scale(),
                bileAimPoint, BileAcidStream.BASE_LAUNCH_SPEED, Vec3.ZERO);
        joints.put("head", aim.head());
        if (snapSpray && retractFrom != null) rig.retract(joints, modelPoint(retractFrom), rightFirst, age);
        return aim.mouth();
    }

    private void beginActiveSpit() {
        freezeAim();
        retractFrom = null;
        bileStreamId++;
        bilePhase = BileSpitPhase.BURST;
        bilePhaseTicks = 0;
        bileActiveTicks = 0;
        triggerAnim("action", "bile_active");
    }

    /** Transitions from DECAY into post-spit RESIDUAL_DRIP: releases NoAI and begins cooldown. */
    private void enterResidualDrip() {
        bilePhase = BileSpitPhase.RESIDUAL_DRIP;
        bilePhaseTicks = 0;
        bileCooldownTicks = BILE_COOLDOWN_TICKS;
        bileTargetId = null;
        releaseBileHold();
        Vec3 mouth = mouthWorldPos(BileSpitPhase.RESIDUAL_DRIP, 0);
        lastSprayHead = attackJoints.get("head");
        if (lastSprayHead != null && TitanAttackRig.get() != null) {
            var rig = TitanAttackRig.get();
            mouth = rig.settle(lastSprayHead, 0, position(), yBodyRot, hitTransform().scale()).mouth();
            nextJoints.put("head", rig.settle(lastSprayHead, 1, position(), yBodyRot, hitTransform().scale()).head());
        }
        syncBilePacket(BileSpitPhase.RESIDUAL_DRIP, 0, -1, (byte) 0, mouth, Vec3.ZERO, 0.35F, 0.5F);
    }

    private void finishResidualDrip() {
        bilePhase = BileSpitPhase.NONE;
        bilePhaseTicks = 0;
        bileActiveTicks = 0;
        syncBilePacket(BileSpitPhase.NONE, 0, -1, (byte) 0, position(), Vec3.ZERO, 0.0F, 0.0F);
    }

    /**
     * Immediately interrupts active emission (stagger, death, or sac destruction).
     * Never clears {@link #bileStream}: airborne packets keep flying and dealing damage.
     */
    private void interruptBileEmission() {
        retractFrom = null;
        lastSprayHead = null;
        attackJoints.clear();
        nextJoints.clear();
        bilePhase = BileSpitPhase.NONE;
        bilePhaseTicks = 0;
        bileActiveTicks = 0;
        bileCooldownTicks = BILE_COOLDOWN_TICKS;
        bileTargetId = null;
        releaseBileHold();
        syncBilePacket(BileSpitPhase.NONE, 0, -1, (byte) 0, position(), Vec3.ZERO, 0.0F, 0.0F);
    }

    /**
     * Hands movement back to the AI - unless something else is holding it.
     */
    private void releaseBileHold() {
        if (bileOwnsNoAi) {
            bileOwnsNoAi = false;
            releaseTemporaryAiHold(true);
        }
    }

    private boolean bileOwnsNoAi;

    /** True during any non-NONE bile spit stage (including residual dripping). */
    public boolean isSpittingBile() {
        return bilePhase != BileSpitPhase.NONE;
    }

    /** True while the Titan must remain planted in place (BUILDUP through DECAY). */
    private boolean isHoldingForBile() {
        return bilePhase == BileSpitPhase.BUILDUP || bilePhase.isEmittingStream();
    }

    /** Whether a spray is worth starting: target inside tighter 9..21m band AFTER active pursuit commitment. */
    private boolean bileWanted() {
        net.minecraft.world.entity.LivingEntity target = getTarget();
        if (target == null || !target.isAlive()) {
            return false;
        }
        double d = Math.sqrt(distanceToSqr(target));
        boolean chasedEnough = chaseTicksSinceSpit >= 70 || "HOLD".equals(terrainNavigation.status());
        return chasedEnough && d >= BILE_MIN_RANGE && d <= BILE_MAX_RANGE
                && bodyForward().dot(target.position().subtract(position())) >= 0 && hasLineOfSight(target);
    }

    private void startBile(net.minecraft.world.entity.LivingEntity target, boolean snap) {
        if (target == null) {
            return;
        }
        chaseTicksSinceSpit = 0;
        snapSpray = snap;
        lastSprayHead = null;
        bileStartTick = level().getGameTime();
        bileTargetId = target.getUUID();
        bileAimPoint = targetAimPoint(target);
        bilePhase = BileSpitPhase.BUILDUP;
        bilePhaseTicks = 0;
        bileActiveTicks = 0;
        retractFrom = snap ? lockedFoot : null;
        endStomp();
        getNavigation().stop();
        bileOwnsNoAi = true;
        holdAiTemporarily();
        triggerAnim("action", snap ? "snap_prepare" : "bile_prepare");
        if (snap) com.myhd2.hd2enemies.HD2Enemies.logger().info(
                "[STOMP] follow=bile id={} tick={} buildup={}", getId(), bileStartTick, TitanStomp.SNAP_TICKS);
    }

    /** Debug/test entry point ({@code /hd2enemy bileforce}) to trigger a full 5-phase spit on demand. */
    public boolean forceStartBile(net.minecraft.world.entity.LivingEntity target) {
        if (this.level().isClientSide || isDying() || target == null || !target.isAlive()) {
            return false;
        }
        bileCooldownTicks = 0;
        double dx = target.getX() - getX();
        double dz = target.getZ() - getZ();
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        this.setYRot(yaw);
        this.yBodyRot = yaw;
        this.yHeadRot = yaw;
        this.lastClampYaw = yaw;
        this.hasClampYaw = true;
        startBile(target, false);
        return true;
    }

    /** Concise diagnostic readout for {@code /hd2enemy biledebug}. */
    public String bileDebugStatus() {
        int segs = bileStream.activeDamageSegments().size();
        return String.format(java.util.Locale.ROOT,
                "phase=%s phaseTick=%d activeTick=%d nodes=%d splashes=%d dmgSegs=%d cooldown=%d canSpit=%s",
                bilePhase.name(), bilePhaseTicks, bileActiveTicks,
                bileStream.nodes().size(), bileStream.splashes().size(), segs,
                bileCooldownTicks, canSpitBile());
    }

    /** Concise AI + attack diagnostic readout for the AI debug stick. */
    public String aiDebugStatus() {
        net.minecraft.world.entity.LivingEntity target = getTarget();
        String targetText = target == null ? "none"
                : String.format(java.util.Locale.ROOT, "%s(dist=%.1f)",
                        target.getName().getString(), distanceTo(target));
        return String.format(java.util.Locale.ROOT,
                "ai=%s target=%s stomp=%s(cd=%d) bile=%s(cd=%d) meleeCd=%d hp=%.0f/%.0f",
                aiState.name(), targetText, stomp == null ? "NONE" : stomp.name() + "@" + stompAge, stompCooldown,
                bilePhase.name(), bileCooldownTicks, aiAttackCooldown,
                getHealth(), getMaxHealth());
    }

    private static Vec3 targetAimPoint(net.minecraft.world.entity.Entity target) {
        return new Vec3(target.getX(), target.getY() + target.getBbHeight() * 0.45D, target.getZ());
    }

    /**
     * Turns toward the target during the 1.5s buildup, capped at {@link #BILE_TRACK_DEG_PER_TICK}
     * so lateral movement beats the spray rather than facing a hard lock-on.
     */
    private void trackTargetDuringWindup() {
        if (bileTargetId == null) {
            return;
        }
        net.minecraft.world.entity.Entity target =
                ((net.minecraft.server.level.ServerLevel) this.level()).getEntity(bileTargetId);
        if (target == null || !target.isAlive()) {
            return;
        }
        Vec3 wantPoint = targetAimPoint(target);
        bileAimPoint = bileAimPoint.lerp(wantPoint, 0.25D);
        double dx = wantPoint.x - getX();
        double dz = wantPoint.z - getZ();
        double dy = wantPoint.y - (getY() + 3.5D);
        double wantYaw = Math.toDegrees(Math.atan2(-dx, dz));
        double wantPitch = -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        float nextYaw = approach(getYRot(), wantYaw, (float) BILE_TRACK_DEG_PER_TICK);
        setYRot(nextYaw);
        this.yBodyRot = nextYaw;
        this.yHeadRot = nextYaw;
        this.lastClampYaw = nextYaw;
        this.hasClampYaw = true;
        setXRot(approach(getXRot(), wantPitch, (float) BILE_TRACK_DEG_PER_TICK));
    }

    private static float approach(float from, double to, float maxStep) {
        float delta = (float) net.minecraft.util.Mth.wrapDegrees(to - from);
        return from + net.minecraft.util.Mth.clamp(delta, -maxStep, maxStep);
    }

    private void freezeAim() {
        if (bileTargetId != null) {
            net.minecraft.world.entity.Entity target =
                    ((net.minecraft.server.level.ServerLevel) this.level()).getEntity(bileTargetId);
            if (target != null && target.isAlive()) {
                bileAimPoint = targetAimPoint(target);
            }
        }
        Vec3 mouth = mouthWorldPos(BileSpitPhase.BURST, 0);
        Vec3 toAim = bileAimPoint.subtract(mouth);
        double horiz = Math.hypot(toAim.x, toAim.z);
        if ((!snapSpray && horiz < 4.0D) || horiz > BILE_MAX_RANGE) {
            Vec3 fwd = bodyForward();
            double dist = Math.clamp(horiz < 4.0D ? 18.0D : horiz, 6.0D, BILE_MAX_RANGE);
            bileAimPoint = new Vec3(mouth.x + fwd.x * dist, getY() + 0.35D, mouth.z + fwd.z * dist);
        }
    }

    private Vec3 bodyForward() {
        double rad = Math.toRadians(this.yBodyRot);
        return new Vec3(-Math.sin(rad), 0.0D, Math.cos(rad));
    }

    private Vec3 mouthWorldPos(BileSpitPhase phase, int clipTick) {
        return BileMouthKinematics.mouthWorld(hitTransform(), position(), this.yBodyRot, phase, clipTick, snapSpray);
    }

    /**
     * Emits one pressurized parabolic acid packet from the animated oral cavity bone and
     * synchronizes the exact origin, velocity, phase, intensity, and radius scale to clients.
     */
    private void emitPressurizedStreamTick() {
        float intensity = bilePhase.pressureAt(bilePhaseTicks);
        float radiusScale = bilePhase.radiusScaleAt(bilePhaseTicks);
        var jet = pressureJet(bilePhase, bileActiveTicks, bilePhaseTicks);
        if (jet.head() != null) {
            attackJoints.put("head", jet.head());
            if (bileActiveTicks + 1 < BileSpitPhase.ACTIVE_TOTAL_TICKS) {
                var nextPhase = BileSpitPhase.activeSubPhase(bileActiveTicks + 1);
                var next = pressureJet(nextPhase, bileActiveTicks + 1, nextPhase == bilePhase ? bilePhaseTicks + 1 : 0);
                nextJoints.put("head", next.head());
            }
        }
        bileStream.emitStreamNode(bileStreamId, jet.mouth(), jet.velocity(), intensity, radiusScale);
        syncBilePacket(bilePhase, bilePhaseTicks, bileStreamId, BileAcidSyncPayload.FLAG_EMIT_STREAM,
                jet.mouth(), jet.velocity(), intensity, radiusScale);
    }

    /** The next frame is a preview of the same frozen sweep, never another emission or target lookup. */
    private TitanAttackRig.Jet pressureJet(BileSpitPhase phase, int active, int phaseTick) {
        int pose = Math.max(0, active - 1);
        Vec3 mouth = mouthWorldPos(phase, pose);
        Vec3 target = sweepTarget(mouth, phase, active, phaseTick);
        double speed = BileAcidStream.BASE_LAUNCH_SPEED * phase.speedScaleAt(phaseTick);
        Vec3 drift = getDeltaMovement().scale(.5);
        var rig = TitanAttackRig.get();
        if (rig != null) return rig.aim(NativeAction.SPRAY, pose, 1, position(), yBodyRot,
                hitTransform().scale(), target, speed, drift);
        return new TitanAttackRig.Jet(mouth, BileAcidMath.solveLaunchVelocity(mouth, target, speed,
                BileAcidStream.GRAVITY, BileAcidStream.AIR_DRAG).add(drift), null);
    }

    private Vec3 sweepTarget(Vec3 mouth, BileSpitPhase phase, int active, int phaseTick) {
        // Organic HD2 sweep: starts slightly short on BURST eruption, sweeps through the locked
        // aim point during SUSTAINED, then drops short naturally as DECAY pressure falls.
        double progress = Math.clamp(active / (double) BileSpitPhase.ACTIVE_TOTAL_TICKS, 0.0D, 1.0D);
        double rangeFactor;
        if (phase == BileSpitPhase.BURST) {
            rangeFactor = 0.86D + 0.14D * (phaseTick / (double) BileSpitPhase.BURST_TICKS);
        } else if (phase == BileSpitPhase.DECAY) {
            double u = phaseTick / (double) BileSpitPhase.DECAY_TICKS;
            rangeFactor = 1.08D - 0.56D * u * u;
        } else {
            rangeFactor = 0.98D + 0.12D * Math.sin((progress - 0.10D) * Math.PI * 0.85D);
        }

        Vec3 mouthToAim = bileAimPoint.subtract(mouth);
        Vec3 horizVec = new Vec3(mouthToAim.x, 0.0D, mouthToAim.z);
        double baseDist = Math.clamp(horizVec.length(), snapSpray ? 1.25D : 4.5D, BILE_MAX_RANGE);
        Vec3 fwd = horizVec.lengthSqr() > 1.0E-4D ? horizVec.normalize() : bodyForward();
        Vec3 right = new Vec3(-fwd.z, 0.0D, fwd.x);

        // Subtle fluid head-sway turbulence so the jet curves organically rather than like a laser.
        double lateralSway = Math.sin(active * 0.24D) * (0.42D + 0.025D * baseDist);
        double verticalRipple = Math.cos(active * 0.37D) * 0.24D;
        return new Vec3(
                mouth.x + fwd.x * (baseDist * rangeFactor) + right.x * lateralSway,
                bileAimPoint.y + verticalRipple,
                mouth.z + fwd.z * (baseDist * rangeFactor) + right.z * lateralSway);
    }

    private void syncBilePacket(BileSpitPhase phase, int phaseTick, int streamId, byte flags,
                                Vec3 origin, Vec3 vel, float intensity, float radiusScale) {
        if (this.level().isClientSide) {
            return;
        }
        BileAcidSyncPayload payload = new BileAcidSyncPayload(
                this.getId(), phase.id, phaseTick, streamId, flags,
                origin.x, origin.y, origin.z,
                (float) vel.x, (float) vel.y, (float) vel.z,
                intensity, radiusScale);
        net.neoforged.neoforge.network.PacketDistributor.sendToPlayersTrackingEntity(this, payload);
    }

    /**
     * Advances the shared ballistic acid stream with exact block CCD and settles swept-volume
     * damage against non-Terminid entities without wall penetration or premature hits.
     *
     * <p>Runs every tick while {@code !bileStream.isEmpty()}, even after emission stops or the
     * Titan is staggered/dying, so airborne acid completes its trajectory faithfully.
     */
    private void stepBileStreamAndDamage() {
        if (bileStream.isEmpty()) {
            if (!bileHitTick.isEmpty()) {
                bileHitTick.clear();
            }
            return;
        }
        net.minecraft.server.level.ServerLevel server =
                (net.minecraft.server.level.ServerLevel) this.level();

        bileStream.stepTick((from, to) -> {
            net.minecraft.world.phys.BlockHitResult hit = server.clip(
                    new net.minecraft.world.level.ClipContext(
                            from, to,
                            net.minecraft.world.level.ClipContext.Block.COLLIDER,
                            net.minecraft.world.level.ClipContext.Fluid.NONE, this));
            if (hit.getType() != net.minecraft.world.phys.HitResult.Type.BLOCK) {
                return null;
            }
            return new BileAcidStream.ClipHit(
                    hit.getLocation(),
                    Vec3.atLowerCornerOf(hit.getDirection().getNormal()));
        });

        if (!bileStream.hasActiveDamage()) {
            return;
        }

        long nowTick = server.getGameTime();
        bileTickDamage.clear();

        java.util.List<BileAcidStream.SweptSegment> segments = bileStream.activeDamageSegments();
        if (segments.isEmpty()) {
            return;
        }
        // Compute one union AABB across all active acid segments so we run
        // ONE spatial entity query per tick instead of 60-100+ queries/tick.
        double uMinX = Double.POSITIVE_INFINITY, uMinY = Double.POSITIVE_INFINITY, uMinZ = Double.POSITIVE_INFINITY;
        double uMaxX = Double.NEGATIVE_INFINITY, uMaxY = Double.NEGATIVE_INFINITY, uMaxZ = Double.NEGATIVE_INFINITY;
        for (BileAcidStream.SweptSegment seg : segments) {
            double pad = seg.outerRadius() + 0.15D;
            double sx0 = Math.min(seg.start().x, seg.end().x) - pad;
            double sy0 = Math.min(seg.start().y, seg.end().y) - pad;
            double sz0 = Math.min(seg.start().z, seg.end().z) - pad;
            double sx1 = Math.max(seg.start().x, seg.end().x) + pad;
            double sy1 = Math.max(seg.start().y, seg.end().y) + pad;
            double sz1 = Math.max(seg.start().z, seg.end().z) + pad;
            if (sx0 < uMinX) uMinX = sx0;
            if (sy0 < uMinY) uMinY = sy0;
            if (sz0 < uMinZ) uMinZ = sz0;
            if (sx1 > uMaxX) uMaxX = sx1;
            if (sy1 > uMaxY) uMaxY = sy1;
            if (sz1 > uMaxZ) uMaxZ = sz1;
        }
        net.minecraft.world.phys.AABB unionQuery =
                new net.minecraft.world.phys.AABB(uMinX, uMinY, uMinZ, uMaxX, uMaxY, uMaxZ);
        java.util.List<net.minecraft.world.entity.LivingEntity> victims =
                server.getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class, unionQuery,
                        e -> e.isAlive() && !e.isSpectator() && e != this
                                && !(e instanceof net.minecraft.world.entity.player.Player pl && pl.isCreative()));
        if (victims.isEmpty()) {
            return;
        }

        for (BileAcidStream.SweptSegment seg : segments) {
            double pad = seg.outerRadius() + 0.15D;
            double minX = Math.min(seg.start().x, seg.end().x) - pad;
            double minY = Math.min(seg.start().y, seg.end().y) - pad;
            double minZ = Math.min(seg.start().z, seg.end().z) - pad;
            double maxX = Math.max(seg.start().x, seg.end().x) + pad;
            double maxY = Math.max(seg.start().y, seg.end().y) + pad;
            double maxZ = Math.max(seg.start().z, seg.end().z) + pad;

            for (net.minecraft.world.entity.LivingEntity victim : victims) {
                net.minecraft.world.phys.AABB victimBox = victim.getBoundingBox();
                if (victimBox.maxX < minX || victimBox.minX > maxX
                        || victimBox.maxY < minY || victimBox.minY > maxY
                        || victimBox.maxZ < minZ || victimBox.minZ > maxZ) {
                    continue;
                }
                java.util.UUID id = victim.getUUID();
                Long lastTick = bileHitTick.get(id);
                if (lastTick != null && nowTick - lastTick < BILE_PULSE_INTERVAL) {
                    continue;
                }
                BileAcidMath.ClosestResult closest = seg.splash()
                        ? BileAcidMath.closestPointToAabb(seg.start(), victimBox)
                        : BileAcidMath.closestSegmentToAabb(seg.start(), seg.end(), victimBox);
                double outerSq = seg.outerRadius() * seg.outerRadius();
                if (closest.distanceSq() > outerSq) {
                    continue;
                }
                // Wall/cover occlusion check: if any solid block sits between the closest acid
                // point and the target hitbox, zero damage passes through cover.
                Vec3 occStart = seg.splash() && seg.surfaceNormal() != null
                        ? closest.segPoint().add(seg.surfaceNormal().scale(0.06D))
                        : closest.segPoint();
                if (occStart.distanceToSqr(closest.boxPoint()) > 1.0E-4D) {
                    net.minecraft.world.phys.BlockHitResult occ = server.clip(
                            new net.minecraft.world.level.ClipContext(
                                    occStart, closest.boxPoint(),
                                    net.minecraft.world.level.ClipContext.Block.COLLIDER,
                                    net.minecraft.world.level.ClipContext.Fluid.NONE, this));
                    if (occ.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK) {
                        continue;
                    }
                }
                double dist = Math.sqrt(closest.distanceSq());
                float damage;
                if (!seg.splash() && dist <= seg.coreRadius()) {
                    damage = BILE_DIRECT_DAMAGE + BILE_BLAST_DAMAGE;
                } else if (seg.splash() && dist <= seg.coreRadius()) {
                    damage = BILE_BLAST_DAMAGE;
                } else {
                    double span = Math.max(0.05D, seg.outerRadius() - seg.coreRadius());
                    float falloff = (float) Math.clamp(1.0D - (dist - seg.coreRadius()) / span, 0.0D, 1.0D);
                    damage = BILE_BLAST_DAMAGE * falloff;
                }
                if (damage > 0.0F) {
                    Float prev = bileTickDamage.get(id);
                    if (prev == null || damage > prev) {
                        bileTickDamage.put(id, damage);
                    }
                }
            }
        }

        if (!bileTickDamage.isEmpty()) {
            for (var entry : bileTickDamage.entrySet()) {
                net.minecraft.world.entity.Entity found = server.getEntity(entry.getKey());
                if (found instanceof net.minecraft.world.entity.LivingEntity victim && victim.isAlive()) {
                    bileHitTick.put(entry.getKey(), nowTick);
                    damageFromBile(victim, entry.getValue());
                }
            }
            bileTickDamage.clear();
        }
    }

    private void damageFromBile(net.minecraft.world.entity.LivingEntity victim, float amount) {
        if (amount <= 0.0F) {
            return;
        }
        // HD2 has no 20-tick invulnerability window; clearing invulnerableTime preserves the
        // exact 4 hits/sec cadence enforced by bileHitTick + BILE_PULSE_INTERVAL.
        victim.invulnerableTime = 0;
        victim.hurt(this.damageSources().mobAttack(this), amount);
    }

    /**
     * Melee: the Cataclysmic Slam.
     *
     * <p>HD2 gives it 1,000 melee damage and says the Titan slams with its front legs - the
     * "both front legs" variant when the player is directly underneath. The clip choice
     * reflects that: {@code stomp_combo} when the target is close and low, the single
     * {@code stomp} otherwise.
     *
     * <p>A Titan with both claws destroyed cannot slam, same rule as every other species'
     * attack limb.
     */
    @Override
    public boolean doHurtTarget(net.minecraft.world.entity.Entity target) {
        if (isPartBroken("claw_l") && isPartBroken("claw_r")) {
            return false;
        }
        boolean underneath = target.getY() + target.getBbHeight() * 0.5D < getY() + 1.5D;
        triggerAnim("action", underneath ? "stomp_combo" : "stomp");
        return super.doHurtTarget(target);
    }


    @Override
    protected void playDeathAnimation() {
        triggerAnim("damage", "death");
    }

    /**
     * Picks the stagger clip by which side the hit came from.
     *
     * <p>HD2 ships two directional staggers (hit from the left / hit from the right) and the
     * user labelled both. Which one plays is decided here rather than by the base class,
     * because "which side" is a property of the rig - the same split every other species hook
     * uses.
     *
     * <p>Reads {@code getLastHurtByMob()}; when there is no attacker (falling, fire, a
     * stratagem) it falls back to the generic clip rather than guessing a side.
     */
    @Override
    protected void playStaggerAnimation() {
        // A stagger that lands mid-spray interrupts it. HD2 ships a dedicated clip for exactly
        // this (吐酸被打断) - and the spray must actually STOP, not just look interrupted, or
        // the interrupt is cosmetic and a stagger becomes worthless against the one attack it
        // most needs to beat.
        if (bilePhase.isEmittingStream() || bilePhase == BileSpitPhase.BUILDUP) {
            interruptBileEmission();
            triggerAnim("action", "bile_interrupted");
            return;
        }
        net.minecraft.world.entity.LivingEntity attacker = getLastHurtByMob();
        if (attacker == null) {
            triggerAnim("damage", "stagger");
            return;
        }
        // Cross product of "where it is looking" with "where the hit came from": negative
        // means the attacker is on its left. The same arithmetic the Warrior uses to pick a
        // claw, and it has to be done in the same frame of reference - yaw is degrees clockwise
        // from -Z in Minecraft, so the sign is not the one a diagram suggests.
        double dx = attacker.getX() - getX();
        double dz = attacker.getZ() - getZ();
        double yaw = Math.toRadians(getYRot());
        double rightX = Math.cos(yaw);
        double rightZ = Math.sin(yaw);
        double side = dx * rightZ - dz * rightX;
        triggerAnim("damage", side < 0.0D ? "stagger_from_left" : "stagger_from_right");
    }

    @Override
    protected void playReinforcementCallAnimation() {
        triggerAnim("action", "call_reinforcement");
    }

    @Override
    protected void playEmergenceAnimation() {
        triggerAnim("action", "emerge");
    }

    /**
     * Fires the alert clip the first time this creature acquires a target.
     *
     * <p>Tracked with a local flag rather than by asking the base class: the base has no
     * notion of "has been alerted", and adding one would be state the other four species do
     * not need. Reset when the target is lost, so re-acquiring alerts again.
     */
    private void tickAlert() {
        boolean hasTarget = getTarget() != null && getTarget().isAlive();
        if (hasTarget && !alerted) {
            alerted = true;
            if (!isStomping() && !isHoldingForBile()) triggerAnim("action", "alert");
        } else if (!hasTarget) {
            alerted = false;
        }
    }

    /**
     * Fires the enrage clip once, when main health first drops below half.
     *
     * <p>HD2 gives the Titan a {@code Fire Damage Multiplier} and a roar before it attacks but
     * no rage mechanic, so this is a PROJECT choice, not HD2 data - it exists because a
     * SUPER_HEAVY needs a readable "it noticed" moment that is not just a damage number.
     */
    private void tickEnrage() {
        if (enraged || isStomping() || isHoldingForBile() || getHealth() > getMaxHealth() * 0.5F) {
            return;
        }
        enraged = true;
        triggerAnim("action", "enrage");
    }

    @Override
    protected int deathHoldTicks() {
        return DEATH_HOLD_TICKS;
    }

    // ---------------------------------------------------------------- animations

    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
        controllers.add(new AnimationController<>(this, "locomotion", 5, this::locomotion));

        // `action` carries the one-shots the AI triggers: the bile spray and the stomp. Every name
        // used with triggerAnim() MUST be registered here - GeckoLib ignores an unregistered name
        // silently, which is how three of the other species shipped with clips nothing could reach.
        controllers.add(new AnimationController<>(this, "action", 2, state -> PlayState.STOP)
                .triggerableAnim("alert",
                        RawAnimation.begin().thenPlay(P + "0xf527933b481e1eb7"))
                .triggerableAnim("enrage",
                        RawAnimation.begin().thenPlay(P + "0x8044e38475fab2de"))
                .triggerableAnim("emerge",
                        RawAnimation.begin().thenPlay(P + "cha_strider.animations.spawn_spawner_1"))
                .triggerableAnim("bile_prepare",
                        RawAnimation.begin().thenPlay(P + "0xa5f7eab244e1204f"))
                .triggerableAnim("snap_prepare", RawAnimation.begin().thenPlay(P + "snap_prepare"))
                // HD2 ships the spray's active AND recovery as ONE clip (the user labelled it
                // 吐酸激发+收尾). There is no second clip to find - the split has to be by TIME
                // inside this one. See BILE-TITAN-CLIP-MAP.md section 2.
                .triggerableAnim("bile_active",
                        RawAnimation.begin().thenPlay(P + "0x4d741784542357ee"))
                .triggerableAnim("bile_interrupted",
                        RawAnimation.begin().thenPlay(P + "0x5bd409673d349d1f"))
                .triggerableAnim("stomp",
                        RawAnimation.begin().thenPlay(P + "0xcaf04b3ad0568115"))
                .triggerableAnim("stomp_combo",
                        RawAnimation.begin().thenPlay(P + "0x4ea59ffa14d57157"))
                .triggerableAnim("call_reinforcement",
                        RawAnimation.begin().thenPlay(P + "cha_strider.animations.call_reinforce")));

        // Tracking can begin after the one-shot death trigger has already been sent.
        var death = RawAnimation.begin().thenPlayAndHold(P + "0x5e5d689aa7fe758d");
        controllers.add(new MarkedDeathController<>(this, state ->
                isDying() && impacts().size() > 0 ? state.setAndContinue(death) : PlayState.STOP)
                .triggerableAnim("stagger",
                        RawAnimation.begin().thenPlay(P + "0x5cdb17d5715cd92a"))
                .triggerableAnim("stagger_from_left",
                        RawAnimation.begin().thenPlay(P + "0x57b3dc1144365b5f"))
                .triggerableAnim("stagger_from_right",
                        RawAnimation.begin().thenPlay(P + "0x15bdac3bb45ddab5"))
                .triggerableAnim("death", death));
    }

    /**
     * Locomotion, read from the walk animation state rather than {@code getDeltaMovement()}.
     *
     * <p>Yields to one-shot clips for the same reason every other species does - a locomotion
     * controller that keeps writing bones every frame paints over the death and stagger poses.
     */
    private PlayState locomotion(AnimationState<BileTitanEntity> state) {
        if (locomotionYields()) {
            return PlayState.STOP;
        }
        RawAnimation forced = forcedAnimation();
        if (forced != null) {
            state.getController().transitionLength(4);
            return state.setAndContinue(forced);
        }
        // A SUPER_HEAVY on broken legs does not collapse into a crawl - it limps. Read from the
        // SYNCED mask via the base helper, because the client's part state is always empty.
        RawAnimation crawl = crawlClip();
        if (crawl != null) {
            state.getController().transitionLength(COLLAPSE_TRANSITION);
            return state.setAndContinue(crawl);
        }
        state.getController().transitionLength(LOCOMOTION_TRANSITION);
        // ⚠️⚠️ 这里只许读**已同步**的状态。本方法在客户端求值，而"在不在动"的三个天然
        // 输入（`getTarget()` / `getDeltaMovement()` / `walkAnimation`）在客户端要么恒 null
        // 要么是插值出来的 —— 见 DATA_LOCOMOTION 上方的长注释，2026-09-29 就是这么坏的。
        // 判据的唯一来源是服务端算好同步过来的那个 int，见 computeLocomotion()。
        int loco = this.entityData.get(DATA_LOCOMOTION);
        return switch (loco) {
            case LOCO_WALK -> state.setAndContinue(WALK);
            case LOCO_TURN_LEFT -> state.setAndContinue(TURN_LEFT);
            case LOCO_TURN_RIGHT -> state.setAndContinue(TURN_RIGHT);
            case LOCO_STOMP -> state.setAndContinue(STOMP);
            case LOCO_RAPID -> state.setAndContinue(RAPID_STOMP);
            default -> state.setAndContinue(IDLE);
        };
    }

    /**
     * 这一 tick 该播走 / 转身 / 待机 —— **只在服务端调用**，结果同步给客户端。
     *
     * <p><b>转向优先于走/停。</b>泰坦原地转身时也会被 AI 推着走一点点，所以拿"静止"
     * 当条件是抓不住的 —— 转身判定必须放在去抖之前。巨兽强袭虫那边是把转向塞进
     * "不移动"分支里的，但它的 `speedSqr` 阈值（0.0016）比这里宽松得多，
     * 泰坦的 {@link #STILL_EPSILON_SQR}（2.5E-5）会让转身时的速度直接把它判成"在走"。
     *
     * <p>{@code getYRot() - yRotO} 正好是这一 tick 的转向：{@code yRotO} 在
     * {@code super.tick()} 的开头（AI 转向之前）就被写成上一帧的 yaw。
     *
     * <p>其余输入只有两个：实体这一 tick 的真实位移，和走路动画自身的速度。**刻意不看
     * `getTarget()`**：泰坦只有"待机 / 走"两档，没有追击档，把"有没有攻击目标"混进来
     * 只会让一个正在巡逻的泰坦（暂时没有目标）站着播待机 —— 那正是这次要修的东西。
     *
     * <p>输出是 {@link #LOCO_IDLE} / {@link #LOCO_WALK} / {@link #LOCO_TURN_LEFT} /
     * {@link #LOCO_TURN_RIGHT}，与 {@code locomotion} 里那个 switch 一一对应。
     */
    private int computeLocomotion() {
        // 转向优先，放在最前面 —— 见方法注释。
        //
        // ⚠️ 用 `wantTurn`（AI 的**原始意图**，限速之前的值），**不是实际转向**。
        // 限速之后实际转向恒等于 MAX_TURN_PER_TICK，走路微调和掉头长得一样，判据就废了。
        // yaw 从上往下看是顺时针增大的，所以正的增量 = 向右转。
        // 踩踏优先于一切 locomotion —— 那是一个占满全身的 3 秒动作。
        if (isStomping()) {
            return stomp == TitanStomp.RAPID ? LOCO_RAPID : LOCO_STOMP;
        }
        float dyaw = wantTurn;
        turnPeak = Math.max(turnPeak, Math.abs(dyaw));
        // ⚠️ 必须保持 —— AI 的意图是**瞬间**给出的（实测一个 tick 就要转 90°），
        // 限速之后身体要 36 个 tick 才转完，但意图本身只出现一两次。
        // 不保持的话转身片段只播 1 tick，肉眼看不到。见 TURN_HOLD_TICKS。
        if (dyaw > TURN_RATE_DEG) {
            turnDir = 1;
            turnHold = TURN_HOLD_TICKS;
        } else if (dyaw < -TURN_RATE_DEG) {
            turnDir = -1;
            turnHold = TURN_HOLD_TICKS;
        } else if (turnHold > 0) {
            turnHold--;
        }
        if (this.tickCount % TURN_LOG_TICKS == 0) {
            if (com.myhd2.hd2core.debug.CombatTrace.combat()) {
                com.myhd2.hd2enemies.HD2Enemies.logger().info(
                        "[TURNDBG] peak|want|={} hold={} dir={} yaw={} bodyYaw={} loco={}",
                        String.format("%.2f", turnPeak), turnHold, turnDir,
                        String.format("%.1f", this.getYRot()),
                        String.format("%.1f", this.yBodyRot),
                        this.entityData.get(DATA_LOCOMOTION));
            } else if (com.myhd2.hd2enemies.HD2Enemies.logger().isDebugEnabled()) {
                com.myhd2.hd2enemies.HD2Enemies.logger().debug(
                        "[TURNDBG] peak|want|={} hold={} dir={} yaw={} bodyYaw={} loco={}",
                        String.format("%.2f", turnPeak), turnHold, turnDir,
                        String.format("%.1f", this.getYRot()),
                        String.format("%.1f", this.yBodyRot),
                        this.entityData.get(DATA_LOCOMOTION));
            }
            turnPeak = 0.0F;
        }
        if (turnHold > 0) {
            return turnDir > 0 ? LOCO_TURN_RIGHT : LOCO_TURN_LEFT;
        }
        double speedSqr = this.getDeltaMovement().horizontalDistanceSqr();
        double dx = getX() - xo;
        double dz = getZ() - zo;
        double movedSqr = dx * dx + dz * dz;
        // 去抖：还动就是"走"，连续 STILL_TICKS_TO_IDLE tick 几乎没动才回"待机"。
        // 单点阈值不行 —— 实测泰坦走路时位移² 是 0.000418，正好压在 0.0004 上，
        // 判定会每秒翻好几次，画面就是"动一下停一下"。
        boolean still = movedSqr <= STILL_EPSILON_SQR
                && speedSqr <= STILL_EPSILON_SQR
                && this.walkAnimation.speed() <= 0.05F;
        stillTicks = still ? Math.min(stillTicks + 1, STILL_TICKS_TO_IDLE) : 0;
        return stillTicks >= STILL_TICKS_TO_IDLE ? LOCO_IDLE : LOCO_WALK;
    }

    /**
     * Two legs gone and it drags; one leg gone and it limps.
     *
     * <p>The thresholds match {@code global.movementPenalty} in the JSON (0.9 / 0.7 / 0.45 at
     * 1 / 2 / 3 legs). Four legs, not the Charger's six, so one lost leg registers more than it
     * does on a Charger.
     */
    @Override
    protected RawAnimation crawlAnimation() {
        return brokenLegCount() >= 2 ? WALK_SLOW_LIMP : WALK_LIMP;
    }

    @Override
    protected RawAnimation crawlFrontAnimation() {
        return WALK_LIMP;
    }

    // ---------------------------------------------------------------- goals / attributes

    /**
     * 泰坦的 AI —— **一个原版 Goal 都不用**（2026-10-02 用户要求「完全重新写，完全不走原版 AI」）。
     *
     * <p>原来这里有 7 个 goal，其中 6 个是原版的（{@code MeleeAttackGoal} /
     * {@code WaterAvoidingRandomStrollGoal} / {@code LookAtPlayerGoal} /
     * {@code RandomLookAroundGoal} / {@code HurtByTargetGoal} /
     * {@code NearestAttackableTargetGoal}）。它们的问题不是"不好用"，是**它们不是泰坦**：
     * 原版近战 AI 假设你是一只会小步快跑、会绕圈、会走位的僵尸；而泰坦是
     * **SUPER_HEAVY** —— 转身慢、体型大、攻击是"范围碾压"而不是"贴身挥拳"。
     * 拿原版 goal 拼出来的行为，调参调到死也只是"一个很大的僵尸"。
     *
     * <p>现在决策全部在 {@link #tickTitanAi()} 里，用一个显式状态机驱动。
     * 保留 {@code GroupPatrolGoal}（那是**本项目自己的**编组巡逻，不是原版）。
     *
     * <p><b>为什么不用 goalSelector 也能动：</b>移动层（{@code Navigation} /
     * {@code MoveControl}）和决策层是两件事。这里换掉的是**决策**，
     * 寻路仍然交给 {@code Navigation} —— 它是"怎么绕过这棵树"，不是"要不要追你"。
     */
    @Override
    protected void registerGoals() {
        this.goalSelector.addGoal(0, new com.myhd2.hd2enemies.entity.terminid.goal
                .GroupPatrolGoal(this));
        // ⚠️ 这里**故意**是空的。不要再加回任何原版 goal ——
        // 加回来会和 tickTitanAi() 抢控制权，两边交替下指令，表现是"走两步停一下"。
    }

    // ---------------------------------------------------------------- 自定义 AI

    /** AI 状态。显式枚举，不用一串 boolean 假装状态机。 */
    private enum AiState {
        /** 站着，偶尔转头张望。 */
        IDLE,
        /** 往巡逻点走（编组之外的单体巡逻）。 */
        PATROL,
        /** 被远程击中但尚未发现射手：顺着受击方向搜寻，看到玩家后再锁定。 */
        INVESTIGATE,
        /** 有目标，走过去。 */
        CHASE,
        /** 够得着了，正在打。 */
        ATTACK,
        /** 刚被打，短暂僵直。 */
        RECOIL
    }

    /** 视野半径（格）。HD2 的泰坦在开阔地很远就能发现你。 */
    public static final double AI_SIGHT = 64.0D;
    /** 超过这个距离就放弃（与 FOLLOW_RANGE 104 格一致，防止玩家稍微拉开就脱战停追）。 */
    public static final double AI_LEASH = 104.0D;
    /** 够得着就打的距离（格）。泰坦前肢很长，比原版近战远得多。 */
    private static final double AI_ATTACK_REACH = 6.5D;
    /** 两次攻击之间的最短间隔（tick）。 */
    private static final int AI_ATTACK_COOLDOWN = 30;
    /** 挨打后的短暂顿挫时长（tick），配冷却避免火烧/持续伤害无限硬直断追。 */
    private static final int AI_RECOIL_TICKS = 6;
    private static final int AI_RECOIL_COOLDOWN = 60;
    /** 待机时多久换一次巡逻点。 */
    private static final int AI_IDLE_TICKS = 100;

    private AiState aiState = AiState.IDLE;
    private int aiStateTicks = 0;
    private int aiAttackCooldown = 0;
    private int aiRecoilCooldown = 0;
    private int aiRepathCooldown = 0;
    private int chaseTicksSinceSpit = 0;
    private Vec3 investigatePos = null;
    private int investigateTicks = 0;
    private int aiIdleTicks = 0;
    private double aiPatrolX = 0.0D;
    private double aiPatrolY = 0.0D;
    private double aiPatrolZ = 0.0D;
    private boolean aiHasPatrol = false;
    private final TitanTerrainNavigation terrainNavigation = new TitanTerrainNavigation();

    /** Shared by the Titan's solo patrol and the existing group patrol goal. */
    public void navigateTitanPatrol(Vec3 destination, double speed) {
        if (!terrainNavigation.redirect(this, destination, speed)) {
            if (getNavigation().isDone()) {
                getNavigation().moveTo(destination.x, destination.y, destination.z, speed);
            }
            terrainNavigation.checkInstalledPath(this);
        }
    }

    public String terrainNavigationStatus() {
        return terrainNavigation.status();
    }

    /**
     * 每 tick 跑一次的自定义 AI —— 只在服务端调用。
     *
     * <p>顺序：目标获取 → 状态转移 → 动作。和原版 goal 系统做的事一样，
     * 只是决策规则全部是**为泰坦写的**。
     */
    private void tickTitanAi() {
        // 踩踏状态机先跑 —— 它在 PREPARE/ACTIVE/RECOVERY 期间要压制其它决策。
        tickStomp();
        if (isDying()) {
            this.getNavigation().stop();
            return;
        }
        if (isHoldingForBile() || isNoAi() || isEmerging() || isPassenger()) {
            this.getNavigation().stop();
            return;
        }
        if (isStomping()) {
            return;   // 踩踏进行中，不重新选目标、不重新寻路
        }
        if (isCallingReinforcement()) {
            // 呼叫增援时站定不动 —— 那是一个"仪式"动作，边跑边喊很难看。
            this.getNavigation().stop();
            return;
        }
        if (aiAttackCooldown > 0) {
            aiAttackCooldown--;
        }
        if (aiRecoilCooldown > 0) {
            aiRecoilCooldown--;
        }
        if (aiRepathCooldown > 0) {
            aiRepathCooldown--;
        }

        // ---- 1. 目标获取（自己扫，不用 NearestAttackableTargetGoal）----
        net.minecraft.world.entity.Entity target = this.getTarget();
        if (target != null && (!target.isAlive() || this.distanceTo(target) > AI_LEASH
                || (target instanceof Player p && (p.isSpectator() || p.isCreative()))
                || (isSameFaction(target) && !isDebugDuelTarget(target)))) {
            this.setTarget(null);
            target = null;
        }
        // 每 5 tick（搜寻态）或每 10 tick 扫视野内玩家，真正发现后才锁定。
        if (target == null && (this.tickCount % (aiState == AiState.INVESTIGATE ? 5 : 10) == 0 || aiState == AiState.CHASE)) {
            refreshTarget();
            target = this.getTarget();
            if (target != null) {
                investigatePos = null;
                investigateTicks = 0;
                chaseTicksSinceSpit = 0;
                // Newly spotted target: commit to aggressive pursuit first rather than immediately planting to spit.
                bileCooldownTicks = Math.max(bileCooldownTicks, 60);
            }
        }

        // ---- 2. 挨打僵直（比原版更明显：重装单位被打要有"顿一下"）----
        if (aiState == AiState.RECOIL) {
            if (++aiStateTicks >= AI_RECOIL_TICKS) {
                aiState = target != null
                        ? AiState.CHASE
                        : (investigatePos != null && investigateTicks > 0 ? AiState.INVESTIGATE : AiState.IDLE);
                aiStateTicks = 0;
            }
            this.getNavigation().stop();
            return;
        }
        if (isStaggered()) {
            this.getNavigation().stop();
            return;
        }
        if (terrainNavigation.stepDescent(this)) {
            return;
        }

        if (terrainNavigation.detouring()) {
            if (target != null) {
                terrainNavigation.redirect(this, target.position(), 1.0D);
                return;
            }
            if (aiState == AiState.CHASE) {
                terrainNavigation.cancelDetour(this);
            }
        }

        // ---- 3. 状态转移 ----
        if (target != null) {
            investigatePos = null;
            investigateTicks = 0;
            double d = this.distanceTo(target);
            AiState want = d <= AI_ATTACK_REACH ? AiState.ATTACK : AiState.CHASE;
            if (want != aiState) {
                aiState = want;
                aiStateTicks = 0;
            }
        } else if (investigatePos != null && investigateTicks > 0) {
            if (aiState != AiState.INVESTIGATE) {
                aiState = AiState.INVESTIGATE;
                aiStateTicks = 0;
            }
        } else if (aiState != AiState.IDLE && aiState != AiState.PATROL) {
            aiState = AiState.IDLE;
            aiStateTicks = 0;
            chaseTicksSinceSpit = 0;
        }

        // ---- 4. 动作 ----
        switch (aiState) {
            case INVESTIGATE -> {
                aiStateTicks++;
                investigateTicks--;
                if (investigatePos == null || investigateTicks <= 0
                        || this.position().distanceToSqr(investigatePos) <= 25.0D) {
                    refreshTarget();
                    investigatePos = null;
                    investigateTicks = 0;
                    if (this.getTarget() != null) {
                        aiState = AiState.CHASE;
                        chaseTicksSinceSpit = 0;
                        bileCooldownTicks = Math.max(bileCooldownTicks, 60);
                    } else {
                        aiState = AiState.IDLE;
                        this.getNavigation().stop();
                    }
                    aiStateTicks = 0;
                } else {
                    this.getLookControl().setLookAt(investigatePos.x, investigatePos.y + 1.2D, investigatePos.z, 30.0F, 30.0F);
                    if (!terrainNavigation.redirect(this, investigatePos, 1.05D)) {
                        chasePoint(investigatePos, 1.05D);
                    }
                }
            }
            case CHASE -> {
                aiStateTicks++;
                chaseTicksSinceSpit++;
                this.getLookControl().setLookAt(target, 30.0F, 30.0F);
                if (!terrainNavigation.redirect(this, target.position(), 1.10D)) {
                    chaseTarget(target);
                }
            }
            case ATTACK -> {
                aiStateTicks++;
                this.getLookControl().setLookAt(target, 30.0F, 30.0F);
                this.getNavigation().stop();
                if (aiAttackCooldown <= 0) {
                    // 近距离用踩踏（范围大、有击退），贴脸才用普通近战。
                    // 要求"选择发生在 state transition / attack decision point"，
                    // 不是每 tick weighted random —— 这里就是决策点。
                    double d = this.distanceTo(target);
                    if (stompCooldown <= 0 && d <= AI_ATTACK_REACH && (frontUsable(true) || frontUsable(false))) {
                        beginStomp(target);
                        stompCooldown = 60;      // Both sequences share the original three-second cooldown.
                    } else {
                        this.doHurtTarget(target);
                    }
                    aiAttackCooldown = AI_ATTACK_COOLDOWN;
                }
            }
            case PATROL -> {
                aiStateTicks++;
                Vec3 destination = new Vec3(aiPatrolX, aiPatrolY, aiPatrolZ);
                boolean resuming = terrainNavigation.redirecting();
                if (terrainNavigation.redirect(this, destination, 0.7D)) {
                    return;
                }
                terrainNavigation.checkInstalledPath(this);
                if (resuming && getNavigation().isDone() && position().distanceToSqr(destination) > 4.0) {
                    navigateTitanPatrol(destination, 0.7D);
                }
                if (this.getNavigation().isDone()) {
                    aiState = AiState.IDLE;
                    aiStateTicks = 0;
                    aiHasPatrol = false;
                }
            }
            default -> {
                // IDLE：站一会儿，然后挑一个新点走过去 —— 这就是"巡逻"。
                // 编组状态下让 GroupPatrolGoal 接管，这里不动。
                if (isGrouped()) {
                    return;
                }
                aiStateTicks++;
                if (aiHasPatrol) {
                    aiState = AiState.PATROL;
                    aiStateTicks = 0;
                    navigateTitanPatrol(new Vec3(aiPatrolX, aiPatrolY, aiPatrolZ), 0.7D);
                    return;
                }
                if (aiStateTicks >= AI_IDLE_TICKS) {
                    aiStateTicks = 0;
                    aiIdleTicks++;
                    // 每三次待机才真的走一趟 —— 泰坦是"到达型"单位，不是到处晃的。
                    if (aiIdleTicks % 3 == 0 && this.getRandom().nextFloat() < 0.5F) {
                        net.minecraft.world.phys.Vec3 p = pickPatrolPoint();
                        if (p != null) {
                            aiPatrolX = p.x;
                            aiPatrolY = p.y;
                            aiPatrolZ = p.z;
                            aiHasPatrol = true;
                        }
                    } else {
                        // 不走就转个头，看着不像死的。
                        this.setYRot(this.getYRot() + (this.getRandom().nextFloat() - 0.5F) * 60.0F);
                    }
                }
            }
        }
    }

    /** 在周围挑一个能站的点。失败返回 null（那就继续待机）。 */
    private net.minecraft.world.phys.Vec3 pickPatrolPoint() {
        for (int i = 0; i < 6; i++) {
            double a = this.getRandom().nextDouble() * Math.PI * 2.0D;
            double r = 6.0D + this.getRandom().nextDouble() * 10.0D;
            double x = this.getX() + Math.cos(a) * r;
            double z = this.getZ() + Math.sin(a) * r;
            net.minecraft.core.BlockPos p = net.minecraft.core.BlockPos.containing(x, this.getY(), z);
            // 找该列的地面；找不到就换一个方向。
            for (int dy = 3; dy >= -4; dy--) {
                net.minecraft.core.BlockPos q = p.offset(0, dy, 0);
                if (this.level().getBlockState(q).isSolid()
                        && this.level().getBlockState(q.above()).isAir()
                        && this.level().getBlockState(q.above(2)).isAir()) {
                    return new net.minecraft.world.phys.Vec3(x, q.getY() + 1.0D, z);
                }
            }
        }
        return null;
    }

    /**
     * 目标获取：自己扫，**不用 {@code NearestAttackableTargetGoal}**。
     *
     * <p>规则是泰坦的：优先保住"已经在打我的那个"，否则挑视野内**最近**的玩家。
     * 不看视线（{@code hasLineOfSight}）—— 一只十几米高的生物被一棵树挡住半边身子
     * 仍然看得见你，原版那套"眼睛到脚的中点"的视线检测对它不成立。
     */
    /**
     * 远程受击警觉：不直接锁死射手，而是记下受击方向并朝该方向搜寻，发现玩家后再正式锁定。
     */
    public void alertFromHitDirection(Vec3 shooterPos) {
        if (this.level().isClientSide || shooterPos == null || isDying() || this.getTarget() != null) {
            return;
        }
        Vec3 delta = shooterPos.subtract(this.position());
        double horiz = Math.hypot(delta.x, delta.z);
        if (horiz < 1.0E-4D) {
            return;
        }
        double searchDist = Math.min(48.0D, horiz);
        double ratio = searchDist / horiz;
        this.investigatePos = new Vec3(
                this.getX() + delta.x * ratio,
                shooterPos.y,
                this.getZ() + delta.z * ratio);
        this.investigateTicks = 300;
        if (aiState == AiState.IDLE || aiState == AiState.PATROL) {
            aiState = AiState.INVESTIGATE;
            aiStateTicks = 0;
            aiRepathCooldown = 0;
        }
    }

    /**
     * 泰坦真实发现判据：近距离（20 格内全向感知）或前向视野扇区（64 格内、±78°、高位头部视线无遮挡）。
     */
    public boolean canSpotTarget(net.minecraft.world.entity.LivingEntity candidate) {
        if (candidate == null || !candidate.isAlive() || isSameFaction(candidate)) {
            return false;
        }
        if (candidate instanceof Player p && (p.isSpectator() || p.isCreative())) {
            return false;
        }
        double distSqr = this.distanceToSqr(candidate);
        if (distSqr <= 20.0D * 20.0D) {
            return true;
        }
        if (distSqr > AI_SIGHT * AI_SIGHT) {
            return false;
        }
        Vec3 toTarget = candidate.position().subtract(this.position());
        double horiz = Math.hypot(toTarget.x, toTarget.z);
        if (horiz > 1.0E-4D) {
            Vec3 flatDir = new Vec3(toTarget.x / horiz, 0.0D, toTarget.z / horiz);
            if (bodyForward().dot(flatDir) < 0.20D) {
                return false;
            }
        }
        Vec3 eye = new Vec3(this.getX(), this.getY() + 4.2D * hitTransform().scale(), this.getZ());
        Vec3 targetMid = candidate.position().add(0.0D, candidate.getBbHeight() * 0.65D, 0.0D);
        return this.level().clip(new ClipContext(eye, targetMid,
                ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, this)).getType() == HitResult.Type.MISS;
    }

    private void refreshTarget() {
        if (this.getTarget() != null && this.getTarget().isAlive()) {
            return; // 已经有目标就不抢，避免每 10 tick 换一次人
        }
        net.minecraft.world.entity.LivingEntity best = null;
        double bestD = AI_SIGHT * AI_SIGHT;
        for (net.minecraft.world.entity.player.Player p
                : this.level().getEntitiesOfClass(net.minecraft.world.entity.player.Player.class,
                        this.getBoundingBox().inflate(AI_SIGHT))) {
            if (!canSpotTarget(p)) {
                continue;
            }
            double d = this.distanceToSqr(p);
            if (d < bestD) {
                bestD = d;
                best = p;
            }
        }
        if (best != null) {
            this.setTarget(best);
        }
    }

    /**
     * 持续追击寻路：优先直连目标；当玩家跑远（超单次 A* 节点预算）或隔山丘/树林时，
     * 自动向目标方向取 20 格分段接力航点（含 ±24°/±48° 扇形绕障），避免跑远一点就原地停住。
     */
    private int adaptiveRepathTicks(double distSq, boolean ok) {
        if (distSq < 16.0D * 16.0D) return ok ? 8 : 6;
        if (distSq < 40.0D * 40.0D) return ok ? 15 : 10;
        return ok ? 25 : 14;
    }

    private void chaseTarget(net.minecraft.world.entity.Entity target) {
        boolean needRepath = aiStateTicks == 1 || aiRepathCooldown <= 0 || this.getNavigation().isDone();
        if (needRepath) {
            boolean ok = this.getNavigation().moveTo(target, 1.10D);
            if (!ok) {
                Vec3 wp = pickPursuitWaypoint(target.position());
                if (wp != null) {
                    ok = this.getNavigation().moveTo(wp.x, wp.y, wp.z, 1.10D);
                }
            }
            aiRepathCooldown = adaptiveRepathTicks(this.distanceToSqr(target), ok);
        }
        terrainNavigation.checkInstalledPath(this);
    }

    private void chasePoint(Vec3 goal, double speed) {
        boolean needRepath = aiStateTicks == 1 || aiRepathCooldown <= 0 || this.getNavigation().isDone();
        if (needRepath) {
            boolean ok = this.getNavigation().moveTo(goal.x, goal.y, goal.z, speed);
            if (!ok) {
                Vec3 wp = pickPursuitWaypoint(goal);
                if (wp != null) {
                    ok = this.getNavigation().moveTo(wp.x, wp.y, wp.z, speed);
                }
            }
            aiRepathCooldown = adaptiveRepathTicks(this.position().distanceToSqr(goal), ok);
        }
        terrainNavigation.checkInstalledPath(this);
    }

    private Vec3 pickPursuitWaypoint(Vec3 goal) {
        Vec3 delta = goal.subtract(this.position());
        double horiz = Math.hypot(delta.x, delta.z);
        if (horiz < 2.0D) {
            return null;
        }
        double baseAng = Math.atan2(delta.z, delta.x);
        double step = Math.min(20.0D, Math.max(8.0D, horiz * 0.55D));
        double[] offsets = {0.0D, 0.42D, -0.42D, 0.84D, -0.84D};
        for (double off : offsets) {
            double ang = baseAng + off;
            double wx = this.getX() + Math.cos(ang) * step;
            double wz = this.getZ() + Math.sin(ang) * step;
            net.minecraft.core.BlockPos probe = net.minecraft.core.BlockPos.containing(wx, this.getY(), wz);
            if (!this.level().hasChunkAt(probe)) {
                continue;
            }
            for (int dy = 6; dy >= -8; dy--) {
                net.minecraft.core.BlockPos q = probe.offset(0, dy, 0);
                if (this.level().getBlockState(q).isSolid()
                        && this.level().getBlockState(q.above()).isAir()
                        && this.level().getBlockState(q.above(2)).isAir()) {
                    return new Vec3(wx, q.getY() + 1.0D, wz);
                }
            }
        }
        return null;
    }

    /** 挨打 → 进短暂顿挫（带冷却，防止火焰等持续伤害打断追击）。由 {@code hurt()} 调用。 */
    private void onTitanHurt() {
        if (aiState != AiState.RECOIL && aiRecoilCooldown <= 0) {
            aiState = AiState.RECOIL;
            aiStateTicks = 0;
            aiRecoilCooldown = AI_RECOIL_COOLDOWN;
        }
    }

    // ---------------------------------------------------------------- 踩踏（）

    /** Choose the leading foot once. Each strike locks its own world point later. */
    private void beginStomp(net.minecraft.world.entity.Entity target) {
        stomp = TitanStomp.choose(distanceTo(target), bothFrontFeet());
        stompAge = 0;
        stompTargetId = target.getUUID();
        rightFirst = !frontUsable(false) || (frontUsable(true) && modelPoint(target.position()).x() < 0);
        lockedFoot = null;
        getNavigation().stop();
        if (com.myhd2.hd2core.debug.CombatTrace.combat()) {
            com.myhd2.hd2enemies.HD2Enemies.logger().info("[STOMP] start id={} kind={} tick={} rightFirst={}",
                    getId(), stomp, level().getGameTime(), rightFirst);
        } else if (com.myhd2.hd2enemies.HD2Enemies.logger().isDebugEnabled()) {
            com.myhd2.hd2enemies.HD2Enemies.logger().debug("[STOMP] start id={} kind={} tick={} rightFirst={}",
                    getId(), stomp, level().getGameTime(), rightFirst);
        }
    }

    private boolean frontUsable(boolean right) {
        return !isPartBroken(right ? "leg_fr_3_flesh" : "leg_fl_3_flesh")
                && !isPartBroken(right ? "claw_r" : "claw_l");
    }

    private boolean bothFrontFeet() {
        return frontUsable(false) && frontUsable(true);
    }

    private void endStomp() {
        stomp = null;
        stompAge = 0;
        stompTargetId = null;
        lockedFoot = null;
    }

    /** World to mirrored, scaled GeckoMesh model space. */
    private hd2lab.math.Vec3 modelPoint(Vec3 world) {
        Vec3 p = world.subtract(position()).scale(1.0 / hitTransform().scale());
        return hd2lab.math.Quat.fromYawDegrees(yBodyRot - 180).rotateInverse(new hd2lab.math.Vec3(p.x, p.y, p.z));
    }

    private boolean openLine(Vec3 from, Vec3 to) {
        return level().clip(new ClipContext(from, to, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, this)).getType() == HitResult.Type.MISS;
    }

    private boolean validFoot(Vec3 at) {
        if (at == null || !onGround() || at.distanceToSqr(position()) > 12 * 12) return false;
        double surface = CombatGait.support((ServerLevel) level(), at.x, at.z, getY());
        return Math.abs(at.y - surface) < .10
                && openLine(position().add(0, 2.6 * hitTransform().scale(), 0), at.add(0, .24, 0));
    }

    private Vec3 lockFoot(boolean right) {
        var target = getTarget();
        if (target == null || !target.getUUID().equals(stompTargetId) || !target.isAlive() || target.isRemoved()
                || target.isSpectator() || target.level() != level() || isSameFaction(target)
                || target instanceof Player p && p.isCreative()) return null;
        // Leave the player time to escape. No prediction or further target tracking after this sample.
        var local = modelPoint(target.position());
        double x = right ? Math.min(.45, local.x()) : Math.max(-.45, local.x());
        double z = Math.min(1.35, local.z());
        double scale = hitTransform().scale();
        double reach = scale * Math.min(1, 6.35 / Math.max(.01, Math.hypot(x, z)));
        var offset = hd2lab.math.Quat.fromYawDegrees(yBodyRot - 180).rotate(new hd2lab.math.Vec3(x, 0, z)).scale(reach);
        double worldX = getX() + offset.x(), worldZ = getZ() + offset.z();
        double y = CombatGait.support((ServerLevel) level(), worldX, worldZ, getY());
        if (!Double.isFinite(y)) return null;
        Vec3 at = new Vec3(worldX, y, worldZ);
        return validFoot(at) ? at : null;
    }

    /** Server-side epochs used by the pose clock, including both attack variants. */
    public long stompEpoch() {
        return isStomping() ? level().getGameTime() - stompAge : -1;
    }

    public long sprayEpoch() {
        return isHoldingForBile() && bileOwnsNoAi && isNoAi() ? bileStartTick : -1;
    }

    public boolean isSnapSpray() {
        return snapSpray && isHoldingForBile();
    }

    private boolean canFollowWithBile(java.util.UUID original) {
        var target = getTarget();
        if (target == null || !target.getUUID().equals(original) || !target.isAlive()
                || target.isRemoved() || target.level() != level() || target.isSpectator()
                || target instanceof net.minecraft.world.entity.player.Player p && p.isCreative()
                || isSameFaction(target) || isDying() || isStaggered() || isEmerging() || isPassenger()
                || isCallingReinforcement() || terrainNavigation.descending() || terrainNavigation.detouring()
                || bileCooldownTicks > 0 || !canSpitBile()) return false;
        Vec3 offset = target.position().subtract(position());
        return TitanStomp.inSprayArc(offset.horizontalDistance(), bodyForward().dot(offset))
                && distanceToSqr(target) <= 18 * 18 && hasLineOfSight(target);
    }

    private void tickStomp() {
        if (stompCooldown > 0) stompCooldown--;
        if (!isStomping()) return;
        stompAge++;
        if (!meleeReady() || !frontUsable(rightFirst)
                || (stomp == TitanStomp.RAPID && !bothFrontFeet()) || stompAge >= stomp.duration) {
            endStomp();
            return;
        }
        getNavigation().stop();
        boolean second = stomp == TitanStomp.RAPID && stompAge >= stomp.lockTick(2);
        boolean right = rightFirst != second;
        if (stompAge == stomp.lockTick(second ? 2 : 1)) {
            lockedFoot = lockFoot(right);
            if (com.myhd2.hd2core.debug.CombatTrace.combat()) {
                com.myhd2.hd2enemies.HD2Enemies.logger().info("[STOMP] lock id={} tick={} right={} point={}",
                        getId(), level().getGameTime(), right, lockedFoot);
            } else if (com.myhd2.hd2enemies.HD2Enemies.logger().isDebugEnabled()) {
                com.myhd2.hd2enemies.HD2Enemies.logger().debug("[STOMP] lock id={} tick={} right={} point={}",
                        getId(), level().getGameTime(), right, lockedFoot);
            }
        }
        var rig = TitanAttackRig.get();
        boolean solved = rig != null && rig.stomp(attackJoints, stomp, stompAge, rightFirst,
                lockedFoot == null ? null : modelPoint(lockedFoot));
        if (rig != null && !attackJoints.isEmpty() && stompAge + 1 < stomp.duration) {
            rig.stomp(nextJoints, stomp, stompAge + 1, rightFirst,
                    lockedFoot == null ? null : modelPoint(lockedFoot));
        }
        if (stomp.impact(stompAge)) {
            Vec3 foot = lockedFoot;
            if (rig == null) {
                // The optional combat runtime is disabled. Use the stock clip's actual foot.
                foot = com.myhd2.hd2enemies.combat.TerminidHitResolver.localToWorld(
                        hitTransform(), position(), yBodyRot, new Vec3(second ? 3.44 : -3.44, 0, -3.42));
                solved = true;
            }
            if (solved && validFoot(foot)) {
                com.myhd2.hd2enemies.combat.TitanFootfall.play((ServerLevel) level(), foot, null, true, isSilent());
                stompSweep(foot);
            }
            if (com.myhd2.hd2core.debug.CombatTrace.combat()) {
                com.myhd2.hd2enemies.HD2Enemies.logger().info("[STOMP] contact id={} tick={} point={} solved={}",
                        getId(), level().getGameTime(), foot, solved);
            } else if (com.myhd2.hd2enemies.HD2Enemies.logger().isDebugEnabled()) {
                com.myhd2.hd2enemies.HD2Enemies.logger().debug("[STOMP] contact id={} tick={} point={} solved={}",
                        getId(), level().getGameTime(), foot, solved);
            }
        }
        if (stomp == TitanStomp.SINGLE && stompAge == TitanStomp.FOLLOW_AT
                && bilePhase == BileSpitPhase.NONE && canFollowWithBile(stompTargetId)) {
            startBile(getTarget(), true);
        }
    }

    /** One bounded query per landing. Only entities still at the marked foot can be hit. */
    private void stompSweep(Vec3 foot) {
        double scale = hitTransform().scale();
        double radius = stomp.radius() * scale;
        var reach = new net.minecraft.world.phys.AABB(foot.x - radius, foot.y - .30, foot.z - radius,
                foot.x + radius, foot.y + 1.25 * scale, foot.z + radius);
        for (var victim : level().getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class, reach)) {
            if (victim == this || !victim.isAlive() || victim.isSpectator()) continue;
            if (victim instanceof Player p && (p.isCreative()
                    || com.myhd2.hd2physicslab.collision.TitanDeck.standingOn(this, p))) continue;
            double dx = victim.getX() - foot.x, dz = victim.getZ() - foot.z;
            float falloff = (float) stomp.falloff(dx, dz, victim instanceof Player ? 0 : victim.getBbWidth(), scale);
            if (falloff <= 0 || !openLine(foot.add(0, .32, 0),
                    victim.position().add(0, Math.min(.75, victim.getBbHeight() * .5), 0))) continue;
            victim.invulnerableTime = 0;
            victim.hurt(damageSources().mobAttack(this), STOMP_DAMAGE * falloff);
            Vec3 away = new Vec3(dx, 0, dz);
            if (away.lengthSqr() < 1e-5) away = victim.position().subtract(position()).multiply(1, 0, 1);
            Vec3 k = away.normalize().scale(STOMP_KNOCKBACK * falloff);
            victim.push(k.x, .45 * falloff, k.z);
            victim.hurtMarked = true;
            if (com.myhd2.hd2core.debug.CombatTrace.combat()) {
                com.myhd2.hd2enemies.HD2Enemies.logger().info("[STOMP] hit id={} tick={} target={} footDist={} dmg={}",
                        getId(), level().getGameTime(), victim.getId(), Math.hypot(dx, dz), STOMP_DAMAGE * falloff);
            } else if (com.myhd2.hd2enemies.HD2Enemies.logger().isDebugEnabled()) {
                com.myhd2.hd2enemies.HD2Enemies.logger().debug("[STOMP] hit id={} tick={} target={} footDist={} dmg={}",
                        getId(), level().getGameTime(), victim.getId(), Math.hypot(dx, dz), STOMP_DAMAGE * falloff);
            }
        }
    }

    /** 踩踏是否在播（供 locomotion 选片）。 */
    private boolean isStomping() {
        return stomp != null;
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Monster.createMonsterAttributes();
    }

    @Override
    public AnimatableInstanceCache getAnimatableInstanceCache() {
        return cache;
    }

    @Override
    public double getTick(Object entity) {
        return this.tickCount;
    }
}
