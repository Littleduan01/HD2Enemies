package com.myhd2.hd2enemies.entity;

import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.climb.ClimbController;
import com.myhd2.hd2enemies.climb.SurfaceCarrier;
import com.myhd2.hd2enemies.climb.SurfaceClimb;
import com.myhd2.hd2enemies.combat.CarapaceState;
import com.myhd2.hd2enemies.combat.ImpactMarks;
import com.myhd2.hd2enemies.combat.TerminidDamageContext;
import com.myhd2.hd2enemies.combat.TerminidHitResolver;
import com.myhd2.hd2enemies.combat.TerminidPartState;
import com.myhd2.hd2enemies.combat.director.SpawnSource;
import com.myhd2.hd2enemies.data.TerminidDefinition;
import com.myhd2.hd2enemies.data.TerminidDefinitionRegistry;
import com.myhd2.hd2enemies.data.TerminidHitTransform;
import com.myhd2.hd2enemies.data.TerminidPartDefinition;
import com.myhd2.hd2enemies.data.TerminidSettings;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.attributes.DefaultAttributes;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import software.bernie.geckolib.animatable.GeoEntity;

import java.util.UUID;

/**
 * Shared runtime for every MyHD2 Terminid.
 * <p>
 * <b>What this class is for.</b> The Warrior proved out a lot of machinery - body parts,
 * armour, penetration, the durable-damage blend, overkill bursting, stagger, the death hold,
 * group membership, faction rejection. All of it was written inside a class called
 * {@code WarriorEntity}, which meant the only way to ship a second creature was to copy
 * 1357 lines and rename things. That is the specific failure this base class exists to
 * prevent: a new Terminid should be a model, an animation set, a JSON file and a thin
 * entity, not a fork of the first one.
 * <p>
 * <b>What is deliberately NOT here.</b> Crawl locomotion, the last-stand frenzy, claw
 * attack-side selection, locomotion animation names, movement values and the body-part
 * layout all stay in the species class. The rule used throughout: if a Scavenger could
 * plausibly want a different answer, it does not belong in the base. Enrage is the clearest
 * example - it is a Warrior trait, so the base does not hand every creature a frenzy it was
 * never designed around; it only offers {@link #onMainHealthChanged} as a hook.
 * <p>
 * <b>Dependency direction.</b> This class must stay dedicated-server safe. It references the
 * definition registry and the damage layer, never a renderer or any client class; the
 * client-side view is produced by {@code TerminidRenderer} reading the same definition.
 */
public abstract class TerminidEntity extends Monster implements GeoEntity, SurfaceCarrier,
        com.myhd2.hd2weapons.combat.HD2ExternalTarget {

    // ------------------------------------------------------------------ synced state

    /** True from the moment the death sequence starts, on both sides. */
    protected static final EntityDataAccessor<Boolean> DATA_DYING =
            SynchedEntityData.defineId(TerminidEntity.class, EntityDataSerializers.BOOLEAN);

    /**
     * Bit i set = the part whose <b>local index</b> is i has been destroyed.
     * <p>
     * A {@code long} rather than the old {@code int} + {@code BodyPart.ordinal()}: the index
     * now comes from the species definition, so a 4-part and a 40-part creature can coexist
     * without a shared enum, and 64 parts is far more than any rig needs. The client maps the
     * bits back through its own species definition, which is why the index - not the part
     * name - is what travels over the wire.
     */
    protected static final EntityDataAccessor<Long> DATA_BROKEN_MASK =
            SynchedEntityData.defineId(TerminidEntity.class, EntityDataSerializers.LONG);
    private static final EntityDataAccessor<Byte> DATA_CARAPACE =
            SynchedEntityData.defineId(TerminidEntity.class, EntityDataSerializers.BYTE);

    /**
     * Debug: name of a clip to force on the locomotion controller, or "" for normal
     * behaviour. Synced, because the client is the side that actually plays it.
     * <p>
     * Exists because HD2's animation names are unresolved hashes - all 226 of the Warrior's
     * clips are called 0xc72a61dcccc584d9 and friends. Importing them was the easy half;
     * deciding which hash is "walk" and which is "death" is the other half, and reading a
     * feature table is a poor substitute for watching them. This lets the clips be flipped
     * through in game, which is the only way to name them with confidence.
     */
    protected static final EntityDataAccessor<String> DATA_DEBUG_CLIP =
            SynchedEntityData.defineId(TerminidEntity.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<Integer> DATA_SURFACE =
            SynchedEntityData.defineId(TerminidEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<CompoundTag> DATA_IMPACTS =
            SynchedEntityData.defineId(TerminidEntity.class, EntityDataSerializers.COMPOUND_TAG);
    /**
     * Unified server-authoritative locomotion state shared across all Terminid species
     *. Subclasses interpret the int codes locally.
     */
    protected static final EntityDataAccessor<Integer> DATA_LOCOMOTION =
            SynchedEntityData.defineId(TerminidEntity.class, EntityDataSerializers.INT);

    /** D16: Per-level cap on simultaneous lingering corpses (UUIDs only, no Entity refs). */
    private static final int MAX_CORPSES_PER_LEVEL = 24;
    private static final java.util.Map<net.minecraft.resources.ResourceKey<Level>, java.util.ArrayDeque<UUID>> ACTIVE_CORPSES =
            new java.util.HashMap<>();
    /** D16: Shared parked AABB for inactive/hidden multipart boxes (zero per-tick allocation). */
    private static final net.minecraft.world.phys.AABB PARKED_PART_BOX =
            new net.minecraft.world.phys.AABB(0.0D, -4096.0D, 0.0D, 0.0D, -4095.0D, 0.0D);
    /** D16: Client-side global burning particle budget per game tick across all Terminids. */
    private static long burnParticleTick = Long.MIN_VALUE;
    private static int burnParticleCount = 0;
    private static final int MAX_BURN_PARTICLES_PER_TICK = 48;
    /** D16: Server-side global gib ItemEntity burst cap per game tick. */
    private static long gibChunkTick = Long.MIN_VALUE;
    private static int gibChunkCount = 0;
    private static final int MAX_GIB_CHUNKS_PER_TICK = 20;

    private ImpactMarks impacts = ImpactMarks.EMPTY;
    private ClimbController surfaceController;
    private int previousSurface;
    private int currentSurface;
    private double lastPartX = Double.NaN, lastPartY = Double.NaN, lastPartZ = Double.NaN;
    private float lastPartYaw = Float.NaN;
    private long lastPartBrokenMask = Long.MIN_VALUE;
    private int lastPartSurface = Integer.MIN_VALUE;

    // ------------------------------------------------------------------ runtime state

    /** Definition + per-entity part HP. Both lazily built on first use. */
    private TerminidDefinition definition;
    private TerminidPartState partState;
    private CarapaceState carapace;
    private boolean settingsApplied;

    /** Owning group, or null when not part of one. Persisted - see {@link #readAdditionalSaveData}. */
    private UUID groupId;

    /** How this entity entered the world. Not persisted; debug/diagnostics only. */
    private transient SpawnSource spawnSource = SpawnSource.DEBUG;

    /** Ticks remaining before a freshly spawned creature may attack. */
    private int spawnProtectionTicks;

    private int staggerTicks;
    private int staggerCooldownTicks;
    // Stagger, emergence and a reinforcement call may overlap. Only the first hold
    // that actually turned AI off may release it once all three states are over.
    private boolean ownsTemporaryAiHold;
    private long neutralStaggerStartTick = -1L;
    private long deathStartTick = -1L;
    private com.myhd2.hd2enemies.combat.CorpseCrush crush;

    /** Server timestamps for matching a rendered state to this entity's actual transition. */
    public long neutralStaggerStartTick() { return neutralStaggerStartTick; }
    public long deathStartTick() { return deathStartTick; }
    private boolean gibbed;

    protected TerminidEntity(EntityType<? extends Monster> type, Level level) {
        super(type, level);
    }

    /**
     * Registers the base synced values.
     * <p>
     * Subclasses MUST call {@code super.defineSynchedData(builder)} before adding their own.
     * Forgetting it is not a silent no-op - the first read of the dying flag or the broken
     * mask throws "Entity class ... has not defined synched data value", which is how this
     * was caught.
     */
    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_DYING, false);
        builder.define(DATA_BROKEN_MASK, 0L);
        builder.define(DATA_CARAPACE, (byte) 0);
        builder.define(DATA_DEBUG_CLIP, "");
        builder.define(DATA_SURFACE, 0);
        builder.define(DATA_IMPACTS, new CompoundTag());
        builder.define(DATA_LOCOMOTION, 0);
    }

    public int locomotionState() {
        return this.entityData.get(DATA_LOCOMOTION);
    }

    protected void setLocomotionState(int next) {
        if (this.entityData.get(DATA_LOCOMOTION) != next) {
            this.entityData.set(DATA_LOCOMOTION, next);
        }
    }

    /**
     * O(1) server/client locomotion clip name corresponding to {@link #locomotionState()},
     * eliminating runtime reflection in {@code AnimClock}.
     */
    public String activeLocomotionClip() {
        return null;
    }

    public ImpactMarks impacts() { return impacts; }

    public void recordImpact(ImpactMarks.Contact mark, boolean penetrated, boolean startedBleeding) {
        if (level().isClientSide() || gibbed) return;
        ImpactMarks next = impacts.strike(mark, penetrated, startedBleeding, isDying() || isDeadOrDying());
        if (next != impacts) publishImpacts(next);
    }

    private void publishImpacts(ImpactMarks next) {
        impacts = next;
        CompoundTag value = new CompoundTag();
        if (next.size() != 0) value.putLongArray("m", next.snapshot());
        if (isDying()) value.putLong("d", deathStartTick);
        getEntityData().set(DATA_IMPACTS, value);
    }

    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
        super.onSyncedDataUpdated(key);
        if (key == DATA_IMPACTS && level().isClientSide()) {
            CompoundTag value = getEntityData().get(DATA_IMPACTS);
            impacts = ImpactMarks.restore(value.getLongArray("m"));
            // Only an observer who joined after death seeks into the hold.
            long start = value.getLong("d");
            if (value.contains("d") && level().getGameTime() - start > tickCount + 3L) deathStartTick = start;
        }
    }

    // ------------------------------------------------------------------ species identity

    /**
     * Stable species id, e.g. {@code hd2enemies:warrior}.
     * <p>
     * Abstract on purpose. Deriving it from {@code getClass().getSimpleName()} would break
     * the moment a class is renamed, obfuscated or subclassed, and the id is what ties an
     * entity to its definition, its spawn entry and its group composition.
     * <p>
     * Public rather than protected: the damage layer, the debug commands and the faction
     * test all need to name a creature's species, and none of them should have to be in the
     * entity's package to do it.
     */
    public abstract ResourceLocation speciesId();

    /**
     * Definition for this entity's species.
     * <p>
     * Never null. A missing JSON - a typo in the file name, a species registered before its
     * data was written - must degrade to "this creature has no parts and cannot be damaged",
     * not to a NullPointerException inside a hit handler or a renderer. The empty definition
     * is logged once and behaves like a creature with no hit volumes.
     */
    public TerminidDefinition definition() {
        if (definition == null) {
            definition = TerminidDefinitionRegistry.get(speciesId());
            if (definition == null) {
                definition = TerminidDefinition.empty(speciesId(), "missing");
                reportMissingDefinition(speciesId());
            }
        }
        return definition;
    }

    /**
     * Drops the cached definition so the next read picks up the current registry entry.
     * <p>
     * Needed because {@link #definition()} caches on first use: a registry reload alone
     * changes nothing for an entity that already spawned, which is exactly the case a
     * "resize what I am looking at" command has to handle.
     * <p>
     * Part HP and the broken mask are <b>not</b> touched - the definition supplies armour,
     * durability, toMain and hit volumes, while the entity owns its damage state. Swapping
     * the definition must not heal anything.
     */
    public void refreshDefinition() {
        this.definition = null;
        // Reload immediately and re-apply the scale, so the caller does not have to remember
        // that a definition swap is a two-step operation.
        definition();
        syncCollisionScale();
    }

    /**
     * Brings the collision box in step with the live render scale.
     * <p>
     * <b>Why this is an attribute and not a {@code getDimensions} override.</b> The obvious
     * implementation - override {@code getDimensions(Pose)} and multiply the registered box -
     * does not compile: {@code LivingEntity} declares that method {@code final}. The
     * supported lever is {@code Attributes.SCALE}, which Minecraft multiplies into the
     * entity's dimensions itself.
     * <p>
     * <b>Why it has to happen at all.</b> The box is built in {@code HD2Entities} from each
     * species' {@code MODEL_SCALE} constant, and TaCZ raycasts bullets against that box -
     * geometry outside it can never be hit at all. So when {@code /hd2enemy scale} makes a
     * creature bigger, a box that stayed at its registered size would leave the outer half of
     * the model permanently unhittable, which reads as "the front of it has no hit volume"
     * and is exactly the failure the Hive Guard's sizing comment warns about.
     * <p>
     * The factor is {@code live / base}, where {@code base} is what the species' own JSON
     * declared. The registered box already includes {@code MODEL_SCALE}, so a species that
     * has never been resized gets a factor of exactly 1 and its box is untouched.
     */
    protected void syncCollisionScale() {
        if (!this.getAttributes().hasAttribute(net.minecraft.world.entity.ai.attributes
                .Attributes.SCALE)) {
            return;
        }
        double live = hitTransform().scale();
        double declared = TerminidDefinitionRegistry.baseScaleOf(speciesId());
        double factor = (declared > 0.0D && live > 0.0D) ? live / declared : 1.0D;
        var attr = this.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.SCALE);
        if (attr != null && Math.abs(attr.getBaseValue() - factor) > 1.0E-6D) {
            attr.setBaseValue(factor);
            // Dimensions are cached; without this the new scale only shows up the next time
            // something else happens to recalculate them, which can be much later.
            this.refreshDimensions();
        }
    }

    /** Species already reported, so a 30-creature scene produces one line, not thirty. */
    private static final java.util.Set<ResourceLocation> REPORTED_MISSING =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * Reports a species whose definition could not be found, once per species.
     * <p>
     * This is deliberately loud and deliberately explains itself. A missing definition does
     * not throw - it degrades into "no parts, no hit volumes, default render scale" - and
     * those symptoms (a creature drawn at the wrong size, limbs that never come off) look
     * like a rendering bug rather than a data-loading one. That exact misdirection cost a
     * round trip: the client renderer was reading a registry that was empty because
     * {@code AddReloadListenerEvent} does not fire on a client connected to a remote server.
     * <p>
     * On the client the fix is {@code HD2EnemiesClient#registerClientReloadListeners}; on the
     * server, check that the JSON is actually in {@code data/hd2enemies/enemies/}.
     */
    private static void reportMissingDefinition(ResourceLocation speciesId) {
        if (REPORTED_MISSING.add(speciesId)) {
            HD2Enemies.logger().error(
                    "[HD2Enemies] NO DEFINITION for species {} - running on an empty one. "
                            + "Symptoms: default render scale (wrong size), no hit volumes, "
                            + "limbs never disappear. If this is the CLIENT, the client-side "
                            + "reload listener is missing or did not run (the server-side "
                            + "AddReloadListenerEvent does not fire on a remote client). "
                            + "If this is the SERVER, the JSON is not in "
                            + "data/hd2enemies/enemies/ or failed to parse.",
                    speciesId);
        }
    }

    /** Part state, created on first use so commands and tests work without a spawn event. */
    public TerminidPartState partState() {
        if (partState == null) {
            partState = new TerminidPartState(definition());
            applyDefinitionSettings();
        }
        return partState;
    }

    public TerminidSettings settings() {
        partState();
        return definition().settings();
    }

    public TerminidHitTransform hitTransform() {
        return definition().hitTransform();
    }

    /**
     * Pushes the JSON-driven whole-entity values onto the live entity.
     * <p>
     * Server side only and guarded to run once per entity - never per tick. The main health
     * pool lives in the species JSON rather than only in the attribute registration, because
     * a file that looks authoritative but is ignored is worse than no file at all: the
     * Warrior shipped for several versions with the JSON saying 250 while the attribute said
     * 120, and every "HD2 1:1 health" claim in the meantime was wrong.
     */
    protected void applyDefinitionSettings() {
        if (settingsApplied || this.level().isClientSide()) {
            return;
        }
        settingsApplied = true;
        // Before the health early-return below: the collision box has to follow the scale
        // whether or not the JSON also overrides max health.
        syncCollisionScale();
        TerminidSettings s = definition().settings();
        if (!s.overridesMaxHealth()) {
            return;
        }
        var attribute = this.getAttribute(
                net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH);
        if (attribute == null) {
            return;
        }
        boolean wasFull = this.getHealth() >= attribute.getValue() - 0.01F;
        attribute.setBaseValue(s.maxHealth());
        // A freshly spawned mob is at full health; keep it there instead of leaving it at
        // the registered default while the bar claims the JSON value.
        this.setHealth(wasFull ? s.maxHealth()
                : Math.min(this.getHealth(), s.maxHealth()));
        onDefinitionApplied();
        HD2Enemies.logger().info(
                "[HD2Enemies] {} [{}] applied maxHealth={} stagger={} gib={}",
                this.getUUID().toString().substring(0, 8), speciesId(),
                String.format("%.0f", s.maxHealth()), s.staggerThreshold(),
                s.gibEnabled() ? String.format("%.1fx", s.gibOverkillFactor()) : "off");
    }

    /**
     * Species hook, called once after the definition's global values have been applied.
     * <p>
     * Used for sanity checks that need both the live entity and the JSON - for example
     * comparing the render scale in the definition against the constant the collision box
     * was built with, which is the mismatch that once made every shot read as a body hit.
     */
    protected void onDefinitionApplied() {
    }

    // ------------------------------------------------------------------ parts

    public long brokenMask() {
        return this.getEntityData().get(DATA_BROKEN_MASK);
    }

    /** The renderer and pose snapshots use this. Part damage, death and AI use brokenMask(). */
    public long visualMask() {
        byte flags = getEntityData().get(DATA_CARAPACE);
        return flags == 0 ? brokenMask() : definition().visuals().poseMask(brokenMask(), flags);
    }

    public void recordPlateImpact(TerminidPartDefinition part, TerminidDamageContext context,
                                  String meshBone, float dealt, boolean justBroken) {
        if (!(dealt > 0) || !Float.isFinite(dealt) || level().isClientSide()
                || !definition().visuals().supports(CarapaceState.CHEST_LEFT)) return;
        // GunDamageHandler stores the resolved local point. The legacy volumes use the
        // opposite X from GeckoLib's baked mesh (180 - body yaw). Other sources use world space.
        Vec3 point = context.origin();
        Vec3 local = point == null || context.kind() == TerminidDamageContext.Kind.GUN
                ? point : worldToLocal(point);
        double x = local == null ? 0 : meshBone == null ? -local.x : local.x;
        int zone = CarapaceState.zone(part.id(), meshBone, x);
        if (zone < 0 && meshBone == null && local != null && "core".equals(part.id())
                && (context.kind() == TerminidDamageContext.Kind.GUN
                    || context.kind() == TerminidDamageContext.Kind.IMPACT)) {
            // Legacy ray resolution skips a depleted plate. Only place the cosmetic
            // scar when the contact actually lies within that former volume.
            double best = Double.POSITIVE_INFINITY;
            for (int i = 0; i < CarapaceState.SLOTS; i += 2) {
                if (!definition().visuals().supports(i)) continue;
                var shell = definition().part(CarapaceState.plate(i));
                if (!isPartBroken(shell) || !shell.hasVolume()) continue;
                var bounds = shell.hitVolume();
                if (!bounds.inflate(1.0e-6).contains(local)) continue;
                double distance = bounds.getCenter().distanceToSqr(local);
                if (distance < best) {
                    best = distance;
                    zone = CarapaceState.zone(shell.id(), null, x);
                }
            }
        }
        if (!definition().visuals().supports(zone)) return;
        TerminidPartDefinition plate = definition().part(CarapaceState.plate(zone));
        if (plate == null) return;
        if (carapace == null) carapace = new CarapaceState();
        carapace.strike(zone, dealt, plate.partHp(), justBroken && part.id().equals(plate.id()));
        getEntityData().set(DATA_CARAPACE, carapace.bits());
    }

    /** OP inspection changes only the cosmetic state, never HP or the server's broken mask. */
    public boolean debugPlate(int zone, int tier) {
        if (level().isClientSide() || !definition().visuals().supports(zone) || tier < 0 || tier > 2) {
            return false;
        }
        TerminidPartDefinition plate = definition().part(CarapaceState.plate(zone));
        if (plate == null || !(plate.partHp() > 0)) return false;
        if (carapace == null) carapace = new CarapaceState();
        carapace.reset(zone);
        if (tier != 0) carapace.strike(zone, plate.partHp() * 0.5f, plate.partHp(), tier == 2);
        getEntityData().set(DATA_CARAPACE, carapace.bits());
        return true;
    }

    protected void setBrokenMask(long mask) {
        this.getEntityData().set(DATA_BROKEN_MASK, mask);
    }

    public boolean isPartBroken(TerminidPartDefinition part) {
        return part != null && (brokenMask() & part.bit()) != 0;
    }

    /** Broken test by stable id; false when the species has no such part. */
    public boolean isPartBroken(String partId) {
        return isPartBroken(definition().part(partId));
    }

    public float partHp(String partId) {
        return partState().hpOf(definition().part(partId));
    }

    /**
     * How many destroyed parts carry the tag, e.g. {@code "movement_limb"}.
     * <p>
     * Reads the <b>synced</b> mask, not the part state's copy. That distinction is not
     * academic: the locomotion animation controller runs on the client, whose part state is
     * always empty, so a client-side query against it returned zero and the creature fell
     * back to walk/run the moment its leg-destroyed clip finished - a leg visibly missing
     * while it trotted normally.
     */
    public int brokenCountWithTag(String tag) {
        long mask = brokenMask();
        if (mask == 0L) {
            return 0;
        }
        int n = 0;
        for (TerminidPartDefinition part : definition().parts()) {
            if ((mask & part.bit()) != 0 && part.hasTag(tag)) {
                n++;
            }
        }
        return n;
    }

    /** Movement multiplier for a movement tag, from the species' penalty table. */
    public double movementMultiplier(String movementTag) {
        return definition().settings().movementMultiplier(brokenCountWithTag(movementTag));
    }

    /**
     * Marks a part broken and mirrors the new mask to the client.
     *
     * @return true when this call is what broke it, so the break effect fires exactly once
     */
    protected boolean breakPart(TerminidPartDefinition part) {
        // 共享血池可能一次带走好几个部位，所以这里拿到的是列表而不是布尔值 ——
        // 只给被点名那个部位触发效果的话，同组其它部位的骨骼不会隐藏，
        // 看起来就是"一条腿打掉了，但上面还挂着两个箱子"。
        java.util.List<TerminidPartDefinition> broke = partState().markBroken(part);
        if (broke.isEmpty()) {
            return false;
        }
        for (TerminidPartDefinition brokenPart : broke) {
            onPartBroken(brokenPart);
        }
        return true;
    }

    /**
     * Debug only (0005H section 250): break a part outright, without damage.
     * <p>
     * Section 250 exists because checking every destroyed model variant by actually shooting
     * the part off is slow and ambiguous - armour values, ricochets and the damage pipeline
     * all sit between the command and the visual, so a failure does not say which layer
     * broke. This drives the same path a real break does ({@link #onPartBroken}) with nothing
     * in between, so what you see is the visual system's answer and nothing else's.
     */
    public boolean debugBreakPart(TerminidPartDefinition part) {
        if (part == null || partState().isBroken(part)) {
            return false;
        }
        for (TerminidPartDefinition brokenPart : partState().markBroken(part)) {
            onPartBroken(brokenPart);
        }
        return true;
    }

    /**
     * Debug only (0005H section 250): put a part back and re-sync the mask.
     * <p>
     * Restores the part's HP too. Leaving it at zero would make the next real hit re-break it
     * instantly, which is the opposite of "reset".
     */
    public void debugResetPart(TerminidPartDefinition part) {
        if (part == null) {
            return;
        }
        partState().resetPart(part);
        setBrokenMask(partState().brokenMask());
        if (carapace != null) {
            for (int i = 0; i < CarapaceState.SLOTS; i++) {
                if (CarapaceState.plate(i).equals(part.id())) carapace.reset(i);
            }
            getEntityData().set(DATA_CARAPACE, carapace.bits());
        }
    }

    /**
     * Called exactly once when a part is destroyed, by the damage pipeline.
     * <p>
     * Publishes the new broken mask and then dispatches the part's {@code onDestroyed}
     * effect. The base handles the four effects that mean the same thing on any creature;
     * anything species-specific (which claw stopped working) is forwarded to
     * {@link #onSpeciesPartDestroyed}, so this class never has to know that claws exist.
     */
    public void onPartBroken(TerminidPartDefinition part) {
        syncBrokenMask();
        if (part == null) {
            return;
        }
        // Direct debug breaks may not have a contact point. Use one deterministic side.
        int plateSide = CarapaceState.zone(part.id(), null, 0);
        if (definition().visuals().supports(plateSide)) {
            byte marks = getEntityData().get(DATA_CARAPACE);
            if (CarapaceState.tier(marks, plateSide) == 0 && CarapaceState.tier(marks, plateSide + 1) == 0) {
                debugPlate(plateSide, 2);
            }
        }
        if (com.myhd2.hd2core.debug.CombatTrace.combat()) {
            HD2Enemies.logger().info("[HD2Enemies] PART BROKEN: {} on {} [{}] (effect={})",
                    part.id(), debugName(), speciesId(), part.onDestroyed());
        } else if (HD2Enemies.logger().isDebugEnabled()) {
            HD2Enemies.logger().debug("[HD2Enemies] PART BROKEN: {} on {} [{}] (effect={})",
                    part.id(), debugName(), speciesId(), part.onDestroyed());
        }
        playPartDestroyedAnimation(part);
        if (!this.level().isClientSide() && !isDying()) {
            com.myhd2.hd2physicslab.LegDamageWatch.onPartBroken(this, part);
        }
        switch (part.onDestroyed()) {
            case NONE -> {
            }
            case HIDE_BONE -> {
                // Nothing to do server-side: the broken state is recorded and the renderer
                // hides the bone from the synced mask. Kept as an explicit case so the
                // intent is visible rather than implied by a default branch.
            }
            case SLOW_MOVEMENT -> {
                // Also nothing to do here: the movement penalty is a lookup table in the
                // species definition, read wherever the creature computes its speed.
            }
            case KILL_ENTITY -> {
                // Losing this part is fatal - unless the species gets a last stand out of it.
                // The roll lives in the species (it is a Warrior trait, not a Terminid law).
                if (!trySpeciesLastStand()) {
                    killFromDamage();
                }
            }
            case BLEED -> {
                // Not a kill - a clock. See beginBleeding().
                beginBleeding();
                // A bleeding part is usually also a movement limb, so the species still gets
                // its say. The Warrior has no BLEED parts, so this is a no-op there.
                onSpeciesPartDestroyed(part, part.onDestroyed());
            }
            case DISABLE_ATTACK_LEFT, DISABLE_ATTACK_RIGHT, DISABLE_BILE ->
                    onSpeciesPartDestroyed(part, part.onDestroyed());
        }
    }

    /** Publishes the current broken mask to the client. */
    protected void syncBrokenMask() {
        setBrokenMask(partState().brokenMask());
    }

    /**
     * Species hook for a destroyed part the base cannot interpret.
     * <p>
     * {@code DISABLE_ATTACK_LEFT} / {@code DISABLE_ATTACK_RIGHT} land here because "which
     * attack" is a property of the creature's rig, not of the damage model.
     */
    protected void onSpeciesPartDestroyed(TerminidPartDefinition part,
                                          TerminidPartDefinition.OnDestroyed effect) {
    }

    /**
     * Species hook: a chance to survive a normally fatal part loss.
     *
     * @return true when the species handled it and the creature should not die
     */
    protected boolean trySpeciesLastStand() {
        return false;
    }

    /**
     * Species hook: the visual for an overkill burst.
     * <p>
     * The lifecycle (mark, skip the death animation, remove immediately) is the base's job;
     * what a creature is made of is the species' job.
     *
     * @param part   the part the killing hit landed on
     * @param toMain how much damage the hit carried into the main pool
     */
    /**
     * Overkill gore: green goo, wetness, sparks and thrown body chunks.
     * <p>
     * <b>This belongs to every Terminid, not to the Warrior.</b> It used to be an override
     * on {@code WarriorEntity} with an empty default here, which meant the second and third
     * species gibbed with no visual effect whatsoever - the body simply vanished. The
     * lifecycle was already shared; leaving the effect behind was an oversight of the same
     * shape as the reinforcement-call API and {@code spawnGibEffects} is the third time
     * this pattern has bitten.
     * <p>
     * Three layers so it reads as a burst rather than a puff. A species with different
     * blood overrides this - that is what the hook is for.
     * <p>
     * The counts are scaled by the creature's height against {@link #GORE_REFERENCE_HEIGHT},
     * which is the Warrior's collision height: the numbers below were tuned on the Warrior,
     * so a Warrior still gets exactly what it got before, a Scavenger gets a smaller burst,
     * and a Hive Guard a larger one.
     */
    public void spawnGibEffects(TerminidPartDefinition part, float toMain) {
        if (!(this.level() instanceof ServerLevel level)) {
            return;
        }
        Vec3 centre = this.position().add(0.0D, this.getBbHeight() * 0.5D, 0.0D);
        float size = net.minecraft.util.Mth.clamp(
                this.getBbHeight() / GORE_REFERENCE_HEIGHT, 0.6F, 2.5F);
        double spread = 0.55D * size;

        level.sendParticles(GIB_GOO, centre.x, centre.y, centre.z,
                Math.round(45 * size), spread, spread, spread, 0.18D);
        level.sendParticles(ParticleTypes.ITEM_SLIME, centre.x, centre.y, centre.z,
                Math.round(25 * size), spread * 0.9D, spread * 0.9D, spread * 0.9D, 0.22D);
        level.sendParticles(ParticleTypes.CRIT, centre.x, centre.y, centre.z,
                Math.round(12 * size), spread * 0.8D, spread * 0.8D, spread * 0.8D, 0.12D);

        var random = level.getRandom();
        long now = level.getGameTime();
        if (now != gibChunkTick) {
            gibChunkTick = now;
            gibChunkCount = 0;
        }
        int remainingBudget = MAX_GIB_CHUNKS_PER_TICK - gibChunkCount;
        int chunks = Math.min(remainingBudget, Math.min(5, Math.max(2, Math.round(4 * size))));
        for (int i = 0; i < chunks; i++) {
            gibChunkCount++;
            var chunk = new net.minecraft.world.entity.item.ItemEntity(level,
                    centre.x, centre.y, centre.z,
                    new net.minecraft.world.item.ItemStack(
                            net.minecraft.world.item.Items.ROTTEN_FLESH));
            chunk.setDeltaMovement(
                    (random.nextDouble() - 0.5D) * 0.55D,
                    random.nextDouble() * 0.35D + 0.15D,
                    (random.nextDouble() - 0.5D) * 0.55D);
            level.addFreshEntity(chunk);
        }
    }

    /**
     * The collision height the gore counts were tuned on - the Warrior's, i.e.
     * {@code 1.3 * WarriorEntity.MODEL_SCALE(1.5)}. Kept as a literal because the base
     * class must not depend on a specific species, and documented because a change to the
     * Warrior's box silently rescales every species' burst.
     */
    private static final float GORE_REFERENCE_HEIGHT = 1.95F;

    /** Dust for the original death gib. The gun-hit droplets use the same tint. */
    public static final net.minecraft.core.particles.DustParticleOptions GIB_GOO =
            new net.minecraft.core.particles.DustParticleOptions(
                    new org.joml.Vector3f(0.36F, 0.86F, 0.16F), 2.2F);

    // ------------------------------------------------------------------ geometry

    /**
     * World hit point -> model-local point.
     * <p>
     * Delegates to {@link TerminidHitResolver} so the renderer, the point test and the ray
     * test all read the same {@link TerminidHitTransform}. Splitting that knowledge across
     * three call sites is what produced the "hit volumes sit 30% too far out" bug.
     */
    public Vec3 worldToLocal(Vec3 world) {
        return TerminidHitResolver.worldToLocal(hitTransform(), this.position(),
                this.yBodyRot, SurfaceClimb.pose(this, 1).inverse(world, position()));
    }

    /** World direction -> model-local direction (no translation; scale cancels). */
    public Vec3 worldToLocalDirection(Vec3 dir) {
        return TerminidHitResolver.worldToLocalDirection(hitTransform(), this.yBodyRot,
                SurfaceClimb.pose(this, 1).inverseDirection(dir));
    }

    /**
     * Resolves a hit from a projectile path, falling back to the point test.
     *
     * @param worldHit  where the shot landed, or null
     * @param rayOrigin bullet position at the moment of the hit, or null
     * @param rayDir    bullet direction, or null
     */
    public TerminidHitResolver.PartHitResult resolveHit(Vec3 worldHit, Vec3 rayOrigin,
                                                        Vec3 rayDir) {
        Vec3 localPoint = worldToLocal(worldHit != null ? worldHit : this.position()
                .add(0.0D, this.getBbHeight() * 0.6D, 0.0D));
        Vec3 localFrom = null;
        Vec3 localDir = null;
        if (rayOrigin != null && rayDir != null) {
            Vec3 dir = rayDir;
            if (dir.lengthSqr() < 1.0E-8D) {
                // Stationary or slow projectile: aim at the body centre instead of giving up.
                dir = this.position().add(0.0D, this.getBbHeight() * 0.5D, 0.0D)
                        .subtract(rayOrigin);
            }
            if (dir.lengthSqr() > 1.0E-8D) {
                localFrom = worldToLocal(rayOrigin);
                localDir = worldToLocalDirection(dir.normalize());
            }
        }
        return TerminidHitResolver.resolve(definition(), localFrom, localDir, localPoint,
                brokenMask(), collapsed());
    }

    /** The part nearest a world position - what an explosion asks, since it has no path. */
    public TerminidHitResolver.PartHitResult resolveNearest(Vec3 worldPos) {
        Vec3 local = worldToLocal(worldPos != null ? worldPos : this.position());
        return TerminidHitResolver.resolvePoint(definition(), local, brokenMask(), collapsed());
    }

    /**
     * Every part a blast centred at {@code worldPos} can reach, nearest first.
     * <p>
     * The radius is converted the same way a position is - divided by the hit-transform scale -
     * because {@code worldToLocal} divides by it too. Passing a block radius straight through
     * would make the blast's reach scale-dependent, which is the class of bug the transform
     * comment records (the renderer scaled the rig while the resolver did not, and every hit
     * volume ended up 30% too far out).
     *
     * @param worldRadius blast reach in BLOCKS
     */
    public java.util.List<TerminidHitResolver.PartHitResult> resolveAllInRadius(Vec3 worldPos,
                                                                               double worldRadius) {
        return resolveAllInRadius(worldPos, worldRadius, worldRadius);
    }

    /**
     * 同上，但区分内/外半径 —— HD2 的爆炸遮挡（ExVM）按"在不在内半径"决定要不要视线。
     * 见 {@link TerminidHitResolver#resolveAllInRadius} 的长注释。
     *
     * @param worldInnerRadius 内半径（格）；传等于 {@code worldRadius} 就是不区分
     */
    public java.util.List<TerminidHitResolver.PartHitResult> resolveAllInRadius(Vec3 worldPos,
                                                                               double worldRadius,
                                                                               double worldInnerRadius) {
        Vec3 local = worldToLocal(worldPos != null ? worldPos : this.position());
        double scale = Math.max(1.0E-4D, hitTransform().scale());
        return TerminidHitResolver.resolveAllInRadius(definition(), local,
                worldInnerRadius / scale, worldRadius / scale,
                brokenMask(), collapsed());
    }

    /**
     * Is the creature currently in its collapse pose?
     * <p>
     * <b>Hit volumes do not follow the animation.</b> {@link TerminidHitResolver} applies
     * the entity's yaw and the JSON {@code hitTransform} and nothing else - no bone
     * transform appears anywhere in the hit path. So the boxes describe the bind pose and
     * only the bind pose, and the mesh is the only thing a clip moves.
     * <p>
     * That is fine while the creature stands. It stops being fine the moment it collapses:
     * the sprawled legs no longer sit under their own boxes, and a shot at the leg the
     * player can see lands on a neighbour. Measured on the old crawl, hive_guard leg_rr
     * resolved to itself 36% of the time - 23% of its own aim samples went to leg_rl and
     * another 23% hit nothing at all.
     * <p>
     * {@code hitVolumesCrawl} is the same set re-baked from the collapse pose, and the
     * species JSON carries it whenever the species has a collapse. Both are produced by
     * {@code terminids/tools/pipeline/gen_collapse_poses.py} in one run, from one pose.
     * <p>
     * Read from the synced mask, so both sides agree and a reloaded client does not
     * disagree with the server about which box a shot went into.
     */
    /** Force the locomotion controller to play {@code name}; "" restores normal behaviour. */
    public void forceClip(String name) {
        this.getEntityData().set(DATA_DEBUG_CLIP, name == null ? "" : name);
    }

    /** The forced clip name, or "" when locomotion is running normally. */
    public String debugClip() {
        return this.getEntityData().get(DATA_DEBUG_CLIP);
    }

    /**
     * The forced clip as a GeckoLib animation, or null when nothing is forced.
     * <p>
     * A fresh {@code RawAnimation} per call rather than a cached constant, because the name
     * is arbitrary - caching one per hash would mean a map that never gets evicted.
     */
    public software.bernie.geckolib.animation.RawAnimation forcedAnimation() {
        String name = debugClip();
        if (name == null || name.isEmpty()) {
            return null;
        }
        return software.bernie.geckolib.animation.RawAnimation.begin().thenLoop(name);
    }

    public boolean collapsed() {
        return brokenCountWithTag(MOVEMENT_TAG) > 0;
    }

    // ------------------------------------------------------------------ health

    /**
     * Applies damage to the MAIN health pool (HD2 "main health").
     * <p>
     * Deliberately bypasses {@code hurt()}: that path sets the vanilla 20-tick
     * invulnerability window, which would swallow the very next shot. HD2 has no such
     * window - every round that lands counts - so the damage is applied directly and death
     * is handled explicitly.
     *
     * @return true when this killed the entity
     */
    public boolean applyMainHealthDamage(float amount) {
        if (amount <= 0.0F || isDying()) {
            return false;
        }
        // ---- while bleeding, damage drains the POOL, not just main health ----
        //
        // HD2's chart, 主体 row: "continuing to damage it accelerates the bleed-out". Without
        // this the bleed is a flat ten-second timer that ignores everything the player does -
        // the creature is already committed to dying, so further shooting changes nothing,
        // which is the opposite of what the chart describes and makes the last ten seconds of
        // a fight pointless.
        //
        // Main health still takes the damage too, so a creature that is bleeding but still has
        // health left keeps losing it; it is the POOL that decides when it dies.
        if (bleeding) {
            bleedRemaining -= amount;
            if (bleedRemaining <= 0.0F) {
                bleedRemaining = 0.0F;
                if (com.myhd2.hd2core.debug.CombatTrace.combat()) {
                    HD2Enemies.logger().info("[HD2Enemies] {} [{}] bled out early (damage while "
                            + "bleeding)", debugName(), speciesId());
                } else if (HD2Enemies.logger().isDebugEnabled()) {
                    HD2Enemies.logger().debug("[HD2Enemies] {} [{}] bled out early (damage while "
                            + "bleeding)", debugName(), speciesId());
                }
                killFromDamage();
                return true;
            }
        }
        float remaining = this.getHealth() - amount;
        if (remaining <= 0.0F) {
            // ---- the bleed pool is a SECOND LIFE BAR ----
            //
            // HD2's chart: "beyond the 3000 health bar there is a 1000-point bleed bar, which
            // can be treated as a second life bar. In the bleeding state the creature will not
            // die for the moment, but loses health at 100/s."
            //
            // So the first hit that would empty main health does not kill - it starts the
            // bleed. That is what makes "a recoilless to the back" a wound rather than an
            // instant kill, which is exactly what was reported as missing: the creature died
            // on the spot because main health was the only pool and a 3200 round empties it
            // in one go. The bleed pool is what is left to take off afterwards.
            //
            // Pinned at ONE point, not zero: zero health is a dead entity to vanilla, and
            // something downstream will act on that before the bleed pool gets its turn.
            if (bleeding) {
                this.setHealth(1.0F);
                onMainHealthChanged(1.0F, this.getMaxHealth());
                return false;
            }
            if (canEnterBleedOnZeroHealth() && !isDying()) {
                this.setHealth(1.0F);
                onMainHealthChanged(1.0F, this.getMaxHealth());
                beginBleeding();
                return false;
            }
            this.setHealth(0.0F);
            killFromDamage();
            return true;
        }
        this.setHealth(remaining);
        onMainHealthChanged(remaining, this.getMaxHealth());
        return false;
    }

    // ================================================================== bleeding
    //
    // HD2's chart gives the Behemoth a second health bar: 1000 points that drain at 100/s
    // once the creature is wounded in a way that bleeds. Losing a leg or the tail starts it;
    // main health reaching zero does not end it, the bleed pool does.

    /** True once something has started the bleed. Latched - it never stops once started. */
    private boolean bleeding;

    /** Bleed pool remaining, in HP. Server-side only; the client has no use for the number. */
    private float bleedRemaining;

    public boolean isBleeding() {
        return bleeding;
    }

    public float bleedRemaining() {
        return bleedRemaining;
    }

    /**
     * Starts the bleed. Idempotent - losing a second leg does not refill the pool.
     * <p>
     * Refilling would be worse than pointless: the pool is a countdown, and resetting it on
     * every further wound would make a badly damaged creature immortal.
     */
    public void beginBleeding() {
        if (bleeding || isDying()) {
            return;
        }
        if (!settings().canBleed()) {
            // No pool configured: fall back to the old behaviour rather than leaving the
            // creature alive and unkillable-by-main-health.
            HD2Enemies.logger().warn("[HD2Enemies] {} asked to bleed but has no bleed pool "
                    + "- killing instead", speciesId());
            killFromDamage();
            return;
        }
        bleeding = true;
        bleedRemaining = settings().bleedPool();
        if (com.myhd2.hd2core.debug.CombatTrace.combat()) {
            HD2Enemies.logger().info("[HD2Enemies] {} [{}] is BLEEDING: {} HP over {}s",
                    debugName(), speciesId(), (int) bleedRemaining, (int) settings().bleedSeconds());
        } else if (HD2Enemies.logger().isDebugEnabled()) {
            HD2Enemies.logger().debug("[HD2Enemies] {} [{}] is BLEEDING: {} HP over {}s",
                    debugName(), speciesId(), (int) bleedRemaining, (int) settings().bleedSeconds());
        }
    }

    /** Drains the pool. Called from tick() on the server. */
    private void tickBleeding() {
        if (!bleeding || isDying()) {
            return;
        }
        bleedRemaining -= settings().bleedPerSecond() / 20.0F;
        if (bleedRemaining <= 0.0F) {
            bleedRemaining = 0.0F;
            if (com.myhd2.hd2core.debug.CombatTrace.combat()) {
                HD2Enemies.logger().info("[HD2Enemies] {} [{}] bled out",
                        debugName(), speciesId());
            } else if (HD2Enemies.logger().isDebugEnabled()) {
                HD2Enemies.logger().debug("[HD2Enemies] {} [{}] bled out",
                        debugName(), speciesId());
            }
            killFromDamage();
        }
    }

    /** Species hook fired whenever main health drops without killing. */
    protected void onMainHealthChanged(float health, float maxHealth) {
    }

    /**
     * True when a single hit carrying {@code mainDamage} into the main pool should burst
     * this creature rather than simply kill it.
     * <p>
     * The bar is the entity's <b>whole</b> main health scaled by
     * {@code global.gibOverkillFactor}, not what it has left. Using the remaining pool would
     * make every killing blow burst, which is not the HD2 behaviour: a rifle kill leaves a
     * body, a recoilless rifle does not.
     */
    public boolean shouldGib(float mainDamage) {
        TerminidSettings s = settings();
        return s.gibEnabled() && !gibbed
                && mainDamage > this.getMaxHealth() * s.gibOverkillFactor();
    }

    /** The overkill bar for this entity, or a negative number when bursting is off. */
    public float gibThreshold() {
        return settings().gibThreshold(this.getMaxHealth());
    }

    /**
     * Marks this creature as dying by bursting rather than by falling over.
     * <p>
     * Public because the debug command forces it, and because the damage pipeline sets it
     * before the lethal damage lands.
     */
    public void markGibbed() {
        this.gibbed = true;
    }

    public boolean isGibbed() {
        return this.gibbed;
    }

    /** Species hook: whether emptying main health enters the bleed pool instead of dying outright. */
    protected boolean canEnterBleedOnZeroHealth() {
        return settings().canBleed();
    }

    /** Species hook: whether an active directional/interrupting action suppresses neutral stagger epoch. */
    protected boolean hasActiveInterruptingAction() {
        return false;
    }

    /** Species hook: whether a subclass owns an additional temporary NoAI hold (e.g. Bile Titan spit). */
    protected boolean hasAdditionalAiHold() {
        return false;
    }

    protected void holdAiTemporarily() {
        if (!isNoAi()) {
            ownsTemporaryAiHold = true;
            setNoAi(true);
        }
    }

    protected void releaseTemporaryAiHold(boolean mayResume) {
        if (!ownsTemporaryAiHold || emergeHeld || isCallingReinforcement()
                || hasAdditionalAiHold()
                || (isStaggered() && staggerUsesNoAi())) return;
        ownsTemporaryAiHold = false;
        if (mayResume && !isDying()) setNoAi(false);
    }

    // ------------------------------------------------------------------ stagger

    public int staggerThreshold() {
        return settings().staggerThreshold();
    }

    public boolean isStaggered() {
        return staggerTicks > 0;
    }

    /** Staggers only when the single hit is heavy enough. */
    public boolean tryStaggerIfHit(float damage) {
        return damage >= staggerThreshold() && tryStagger();
    }

    /**
     * Roots the creature and plays its stagger reaction.
     * <p>
     * Refused while enraged is a species concern, so the base only refuses while dying or
     * already staggering; a species that wants frenzy immunity overrides
     * {@link #canBeStaggered}.
     */
    public boolean tryStagger() {
        if (isDying() || staggerTicks > 0 || staggerCooldownTicks > 0 || !canBeStaggered()) {
            return false;
        }
        staggerTicks = staggerTicks();
        staggerCooldownTicks = staggerCooldownTicks();
        if (!level().isClientSide()) {
            // Snapshot the branch before the animation hook can end a species action.
            // A direction-specific or interrupted action has no neutral animation epoch.
            boolean otherAction = hasActiveInterruptingAction();
            neutralStaggerStartTick = otherAction ? -1L : level().getGameTime();
        }
        playStaggerAnimation();
        setDeltaMovement(Vec3.ZERO);
        getNavigation().stop();
        if (staggerUsesNoAi()) {
            holdAiTemporarily();
        }
        if (com.myhd2.hd2core.debug.CombatTrace.combat()) {
            HD2Enemies.logger().info(
                    "[HD2Enemies] STAGGER on {} (threshold={}) tick={}",
                    this.getUUID().toString().substring(0, 8), staggerThreshold(), level().getGameTime());
        } else if (HD2Enemies.logger().isDebugEnabled()) {
            HD2Enemies.logger().debug(
                    "[HD2Enemies] STAGGER on {} (threshold={}) tick={}",
                    this.getUUID().toString().substring(0, 8), staggerThreshold(), level().getGameTime());
        }
        return true;
    }

    /** Species with a dedicated movement gate can leave the shared NoAI flag to other holds. */
    protected boolean staggerUsesNoAi() {
        return true;
    }

    /** Species hook: a frenzied creature may shrug off interruption. */
    protected boolean canBeStaggered() {
        return true;
    }

    /** How long the stagger reaction lasts. Matches the species' clip length. */
    protected int staggerTicks() {
        return 12;
    }

    /** How long before the creature can be staggered again. */
    protected int staggerCooldownTicks() {
        return 30;
    }

    /** Species hook: play the stagger clip. */
    protected abstract void playStaggerAnimation();

    /**
     * Advances the stagger timers once per tick from the species' movement or decision loop.
     * <p>
     * The countdown lives here because "rooted for N ticks, then immune for M" is the same
     * on any creature; only the clip and the durations differ.
     *
     * @return true while the creature is rooted, so the caller can kill its horizontal motion
     */
    protected boolean tickStagger() {
        if (staggerCooldownTicks > 0) {
            staggerCooldownTicks--;
        }
        if (staggerTicks <= 0) {
            return false;
        }
        if (--staggerTicks == 0 && !this.level().isClientSide) {
            if (staggerUsesNoAi()) releaseTemporaryAiHold(true);
            if (com.myhd2.hd2core.debug.CombatTrace.combat()) {
                HD2Enemies.logger().info("[HD2Enemies] stagger over on {} tick={}",
                        debugName(), level().getGameTime());
            } else if (HD2Enemies.logger().isDebugEnabled()) {
                HD2Enemies.logger().debug("[HD2Enemies] stagger over on {} tick={}",
                        debugName(), level().getGameTime());
            }
        }
        return true;
    }

    /**
     * Freezes the creature while its death clip plays.
     *
     * @return true when the caller must skip the rest of its tick
     */
    protected boolean handleDyingFreeze() {
        if (!isDying()) {
            return false;
        }
        setDeltaMovement(Vec3.ZERO);
        return true;
    }

    /** Once dying, nothing may damage us again - the sequence owns the entity. */
    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (isDying()) {
            return false;
        }
        return super.hurt(source, amount);
    }

    /**
     * Reports the entity's departure to the combat director, whatever removed it.
     *
     * <p>🔴 <b>Added after the 2026-10-02 live test, and it is the fix for a real leak.</b>
     * The director's runtime budget used to be released only from {@code LivingDeathEvent}. A
     * Terminid that leaves the world <b>without dying</b> therefore kept its slot forever. The
     * reported symptom was "the bugs chased me off the platform and fell into the void": the
     * void calls {@code Mob.outOfWorld()} → {@code discard()}, which fires <b>no</b> death
     * event, so the mission's counters stayed pinned at 33 live terminids while the world
     * contained none - and every later encounter was refused with
     * {@code mixed spawn refused by budget}.
     *
     * <p>{@code remove()} is the one funnel every removal goes through (death, discard, chunk
     * unload, dimension change), so this cannot be bypassed by adding a new way to delete an
     * entity.
     *
     * <p>Double counting is impossible: {@code onMemberRemoved} looks the member up in the group
     * index and returns immediately when it is already gone, so the death path (which fires the
     * event first and this hook second) releases the budget exactly once.
     */
    @Override
    public void remove(Entity.RemovalReason reason) {
        this.debugDuelTargetId = null;
        boolean alreadyRemoved = this.isRemoved();
        super.remove(reason);
        if (alreadyRemoved || this.level().isClientSide) {
            return;
        }
        if (this.level() instanceof ServerLevel serverLevel) {
            unregisterCorpse(serverLevel);
            com.myhd2.hd2enemies.combat.director.TerminidCombatDirectors
                    .notifyMemberGone(serverLevel, this.getUUID());
        }
    }

    public static void clearCorpses(net.minecraft.resources.ResourceKey<Level> dimension) {
        if (dimension == null) ACTIVE_CORPSES.clear();
        else ACTIVE_CORPSES.remove(dimension);
    }

    private void registerCorpse(ServerLevel level) {
        var queue = ACTIVE_CORPSES.computeIfAbsent(level.dimension(), k -> new java.util.ArrayDeque<>());
        queue.remove(this.getUUID());
        queue.addLast(this.getUUID());
        while (queue.size() > MAX_CORPSES_PER_LEVEL) {
            UUID oldestId = queue.pollFirst();
            if (oldestId == null || oldestId.equals(this.getUUID())) continue;
            Entity old = level.getEntity(oldestId);
            if (old instanceof TerminidEntity oldCorpse && oldCorpse.isDying() && !oldCorpse.isRemoved()) {
                level.broadcastEntityEvent(oldCorpse, (byte) 60);
                oldCorpse.remove(Entity.RemovalReason.KILLED);
            }
        }
    }

    private void unregisterCorpse(ServerLevel level) {
        var queue = ACTIVE_CORPSES.get(level.dimension());
        if (queue != null) {
            queue.remove(this.getUUID());
            if (queue.isEmpty()) ACTIVE_CORPSES.remove(level.dimension());
        }
    }

    // ------------------------------------------------------------------ death

    public boolean isDying() {
        return this.getEntityData().get(DATA_DYING);
    }

    /**
     * Starts the death sequence exactly once.
     * <p>
     * The species' death clip decides how long the corpse must survive, so
     * {@link #deathHoldTicks()} is a species value rather than a hardcoded 1.8s - assuming
     * every Terminid dies at the Warrior's pace is exactly the kind of assumption this
     * refactor exists to remove.
     * <p>
     * Deliberately does NOT set invulnerable: {@code hurt} already refuses damage once
     * dying, and invulnerability would block the real {@code die} call that still has to
     * happen for XP, loot and LivingDeathEvent.
     */
    public boolean beginDeath() {
        if (isDying()) {
            return false;
        }
        if (!level().isClientSide()) {
            deathStartTick = level().getGameTime();
            if (!gibbed) {
                crush = com.myhd2.hd2enemies.combat.CorpseCrush.start(this);
                if (level() instanceof ServerLevel sl) registerCorpse(sl);
            }
            // D16: clear transient reaction overlay on the death tick so corpses never freeze crooked.
            if (!getEntityData().get(com.myhd2.hd2physicslab.LabPose.REACTION).isEmpty()) {
                getEntityData().set(com.myhd2.hd2physicslab.LabPose.REACTION, new CompoundTag());
            }
        }
        this.getEntityData().set(DATA_DYING, true);
        if (!level().isClientSide() && !gibbed && impacts.size() != 0) publishImpacts(impacts);
        playDeathAnimation();
        setDeltaMovement(Vec3.ZERO);
        setNoAi(true);
        getNavigation().stop();
        // Freeze part boxes once at death position so corpse ticks skip updatePartPositions().
        lastPartX = Double.NaN;
        updatePartPositions();
        return true;
    }

    /** Species hook: play the death clip. */
    protected abstract void playDeathAnimation();

    /** How long the corpse is held before removal, to fit the species' death clip. */
    protected int deathHoldTicks() {
        return 30 * 20; // Ordinary corpses. Heavy carriers override with their existing 60 seconds.
    }

    /**
     * Lethal damage still goes through vanilla so the death is a real death (kill credit,
     * XP, LivingDeathEvent), but the clip is triggered first.
     */
    @Override
    public void die(DamageSource cause) {
        beginDeath();
        super.die(cause);
    }

    /**
     * Replaces vanilla's 20-tick removal with the species' own hold.
     * <p>
     * Vanilla {@code tickDeath()} deletes the entity 1s after death, which cut the Warrior's
     * 1.8s death clip in half.
     * <p>
     * A burst body skips the hold entirely: it came apart, so there is nothing left to fall
     * over. The gore is spawned by the damage pipeline before the lethal damage lands.
     */
    @Override
    protected void tickDeath() {
        if (!isDying()) {
            super.tickDeath();
            return;
        }
        if (this.gibbed) {
            if (!this.level().isClientSide && !this.isRemoved()) {
                this.level().broadcastEntityEvent(this, (byte) 60);
                this.remove(Entity.RemovalReason.KILLED);
            }
            return;
        }
        ++this.deathTime;
        if (crush != null && !crush.tick(this, deathTime)) crush = null;
        if (this.deathTime >= deathHoldTicks() && !this.level().isClientSide
                && !this.isRemoved()) {
            this.level().broadcastEntityEvent(this, (byte) 60);
            this.remove(Entity.RemovalReason.KILLED);
        }
    }

    /**
     * Deterministic lethal blow for paths that are not a normal damage source
     * (head destroyed, debug command).
     * <p>
     * Still runs the real death path, so the corpse is removed by {@link #tickDeath()} and
     * LivingDeathEvent / XP still fire - unlike calling {@code discard()}, which would
     * silently skip both.
     */
    public void killFromDamage() {
        if (isDying()) {
            return;
        }
        this.setHealth(0.0F);
        this.die(this.damageSources().generic());
    }

    // ------------------------------------------------------------------ reinforcement call

    /**
     * True while this creature is standing still and bellowing for reinforcements.
     * <p>
     * <b>This belongs on the base class, not on the Warrior.</b> 0005E left it on
     * {@code WarriorEntity}, which meant any second species that wanted to be a caller had to
     * either copy it or go without - and {@code GroupPatrolGoal}, which is generic, could not
     * be typed to {@code TerminidEntity} because it needed to ask about this. Found the moment
     * a second species was attempted.
     */
    private boolean callingReinforcement;

    public boolean isCallingReinforcement() {
        return callingReinforcement;
    }

    /**
     * Starts the call. The entity's only job is to stand still and play the clip - whether the
     * call actually produces reinforcements is decided by the ReinforcementManager.
     */
    public void beginReinforcementCall() {
        if (isDying()) {
            return;
        }
        callingReinforcement = true;
        playReinforcementCallAnimation();
        setDeltaMovement(Vec3.ZERO);
        getNavigation().stop();
        holdAiTemporarily();
    }

    /** Ends the call, whether it completed or was interrupted. */
    public void endReinforcementCall() {
        if (!callingReinforcement) {
            return;
        }
        callingReinforcement = false;
        releaseTemporaryAiHold(canActAfterCall());
    }

    /**
     * Should the locomotion controller hand the bones over this frame?
     * <p>
     * Every species' locomotion predicate starts with this. Returning {@code PlayState.STOP}
     * makes GeckoLib drop the locomotion pose entirely, so <b>only</b> clips that cover the
     * whole rig may be yielded to - a partial clip (the {@code leg_destroyed} family drives
     * 16 of 33-35 bones) leaves the rest snapped back to the model's standing pose, which
     * reads as the creature briefly standing up.
     * <p>
     * That is why the part-destruction window was removed: the crawl pose is now static, so
     * the locomotion controller can simply keep owning the rig while the damage clip fires
     * underneath it, and there is nothing to yield to.
     */
    protected boolean locomotionYields() {
        return isDying() || isStaggered() || isEmerging();
    }

    /** Ticks left of the breach-emergence window; 0 when not emerging. */
    private int emergeTicks;
    /** True while this entity itself put the AI on hold for an emergence. */
    private boolean emergeHeld;

    /**
     * HD2's 出土 clip is 2.00 s. The breach window used to be 0.6 s
     * ({@code spawnProtectionTicks}), which would cut the animation off two thirds of the
     * way through - and because that window only mutes ATTACKS it would not stop the
     * creature walking while it played. So the emergence takes whichever is longer.
     */
    private static final int EMERGENCE_MIN_TICKS = 40;

    /**
     * Begin emerging from a breach: play the species' emergence clip, hold the AI, and hand
     * the rig over for the duration.
     * <p>
     * {@code locomotionYields()} returns true while emerging. Without that the locomotion
     * controller keeps owning the rig and paints idle over the emergence - the exact failure
     * this codebase already hit once with the death clip.
     * <p>
     * The AI hold is released in {@link #tick()} and is guarded, so it cannot re-enable a mob
     * that something else deliberately parked (the reinforcement call does the same thing).
     */
    public void beginEmergence(int ticks) {
        this.emergeTicks = Math.max(EMERGENCE_MIN_TICKS, ticks);
        this.emergeHeld = true;
        holdAiTemporarily();
        playEmergenceAnimation();
    }

    public boolean isEmerging() {
        return emergeTicks > 0;
    }

    /** Species hook: play the emergence clip. Default is nothing - not every species has one. */
    protected void playEmergenceAnimation() {
    }

    /** Species hook: play the call clip. */
    protected abstract void playReinforcementCallAnimation();

    /**
     * Plays this species' melee clip.
     * <p>
     * <b>Lives on the base class because "attacking plays an attack animation" is true of
     * every Terminid.</b> It was not, and that is the fifth time this pattern has bitten:
     * the Warrior triggers {@code attack_left}/{@code attack_right} from its own bespoke
     * claw-attack code, so a thin species - which has no such code - registered its
     * {@code triggerableAnim("attack", ...)} and then never called it. Both new creatures
     * swung in complete silence with a perfectly valid animation file sitting unused.
     * <p>
     * Wired through {@link #doHurtTarget} so it fires exactly when a melee hit lands, on
     * both sides (GeckoLib replicates triggered animations).
     */
    protected void playAttackAnimation() {
        triggerAnim("action", "attack");
    }

    // ------------------------------------------------------------------ shared animation hooks
    //
    // Everything below is "true of every Terminid" behaviour whose CLIP NAME is species
    // specific. The base decides WHEN, the species decides WHICH - the same split that
    // already worked for the reinforcement call. All hooks default to null, meaning "this
    // species has no such clip", so a creature with a minimal animation set still works.

    /** Tag marking a part as load-bearing for movement. */
    public static final String MOVEMENT_TAG = "movement_limb";

    /**
     * Blend length for ordinary locomotion changes (idle/walk/run). Short: a gait change
     * should be invisible.
     */
    public static final int LOCOMOTION_TRANSITION = 5;

    /**
     * Blend length used when handing over to the collapse pose.
     * <p>
     * <b>This is the whole difference between "it went down" and "every leg spun".</b> The
     * collapse splays each leg 90 deg out of the vertical plane (LEG_SPLAY_DEG in
     * gen_collapse_poses.py) and drops the body onto the floor. Blended over the normal 5
     * ticks that is a quarter of a second of every limb rotating at once, and the eye
     * follows the motion instead of noticing which limb is missing - reported as "all the
     * legs turned and the one I shot vanished". Over 20 ticks it reads as a fall.
     */
    public static final int COLLAPSE_TRANSITION = 20;

    /** Tag marking a front leg - the crawl variant depends on which pair is gone. */
    public static final String FRONT_LEG_TAG = "front_leg";

    /** Tag marking a part whose loss kills the creature. */
    public static final String FATAL_TAG = "fatal";

    /**
     * Species hook: the collapse pose used once a leg is gone. Null when this species has none.
     * <p>
     * Static by construction - see {@link #crawlClip()}.
     */
    protected software.bernie.geckolib.animation.RawAnimation crawlAnimation() {
        return null;
    }

    /** Species hook: the collapse pose used when a FRONT leg is gone. Null to reuse {@link #crawlAnimation()}. */
    protected software.bernie.geckolib.animation.RawAnimation crawlFrontAnimation() {
        return null;
    }

    /**
     * Which collapse clip applies right now, or null when the creature can still stand.
     * <p>
     * <b>Reads the SYNCED broken mask, not the server-side part state.</b> The client's
     * part state is always empty, so testing HP here made the client fall straight back to
     * walk/run the moment the one-shot clip finished - which is exactly the bug the Warrior
     * hit. {@code brokenCountWithTag} reads the synced mask for this reason.
     * <p>
     * <b>The clips this returns are STATIC - one constant keyframe per channel.</b> That is
     * load-bearing, not laziness. The server resolves gun hits by pushing each part's hit
     * volume through the creature's current animation pose; the client draws the pose from
     * its own clock. The two clocks are not locked, so on a looping clip the server's
     * left-leg volume sits a few degrees away from the leg the player can see and the shot
     * lands on a neighbour - aim at one leg, a different one comes off. A static pose has no
     * phase to disagree about.
     * <p>
     * Measured on the old stride cycles: 29 moving channels (warrior / hive_guard) and 23
     * (scavenger), legs sweeping +/-28 deg and claws 68-88 deg. After the rewrite: 0.
     */
    protected software.bernie.geckolib.animation.RawAnimation crawlClip() {
        if (brokenCountWithTag(MOVEMENT_TAG) <= 0) {
            return null;
        }
        // A destroyed FRONT leg drops the chest to the floor, which reads very differently
        // from losing a rear leg - so pick the variant from the same synced mask.
        if (anyBrokenTag(FRONT_LEG_TAG)) {
            var front = crawlFrontAnimation();
            if (front != null) {
                return front;
            }
        }
        return crawlAnimation();
    }

    /**
     * Species hook: the TRIGGER NAME for a specific destroyed leg, keyed by part id.
     * <p>
     * A trigger name, not a {@code RawAnimation}: {@code triggerAnim(controller, trigger)}
     * takes the name the controller was registered with. Returning a RawAnimation here
     * would not compile, which is how this was caught.
     */
    protected String legDestroyedTrigger(String partId) {
        return null;
    }

    /** Species hook: the TRIGGER NAME for a destroyed head. Null if none. */
    protected String headDestroyedTrigger() {
        return null;
    }

    /**
     * No fire overlay.
     *
     * <p>The vanilla burning texture is a flat sheet of flame wrapped around the bounding
     * box - on a long, low quadruped it reads as a rectangular slab of fire that has
     * nothing to do with the creature's shape. Replaced with particles placed inside the
     * actual body volume (see {@link #spawnBurningParticles()}), so the flames sit on the
     * creature instead of around it.
     */
    @Override
    public boolean displayFireAnimation() {
        return false;
    }

    /**
     * Wraps the creature in flame while it burns.
     *
     * <p>Spawned from points INSIDE the bounding box rather than on its surface, which is
     * what makes it hug the body: the box is a loose fit for a creature this shape, so
     * anything placed on the box floats a visible distance off the legs and the head.
     *
     * <p>Client-side and local: this runs from the entity's own tick, so there is no packet
     * per particle and no reason for the server to be involved in a purely visual choice.
     */
    protected void spawnBurningParticles() {
        long now = this.level().getGameTime();
        if (now != burnParticleTick) {
            burnParticleTick = now;
            burnParticleCount = 0;
        }
        int remaining = MAX_BURN_PARTICLES_PER_TICK - burnParticleCount;
        if (remaining <= 0) {
            return;
        }
        int count = Math.min(remaining, 3);
        burnParticleCount += count;
        var rnd = this.getRandom();
        var box = this.getBoundingBox();
        for (int i = 0; i < count; i++) {
            double x = net.minecraft.util.Mth.lerp(rnd.nextDouble(), box.minX, box.maxX);
            double y = net.minecraft.util.Mth.lerp(rnd.nextDouble(), box.minY, box.maxY);
            double z = net.minecraft.util.Mth.lerp(rnd.nextDouble(), box.minZ, box.maxZ);
            this.level().addParticle(
                    rnd.nextInt(3) == 0
                            ? ParticleTypes.LARGE_SMOKE
                            : ParticleTypes.FLAME,
                    x, y, z,
                    0.0D, 0.012D, 0.0D);
        }
    }

    /**
     * Called every tick; the burning particles hang off it.
     *
     * <p>Added as its own override rather than folded into an existing one because the base
     * had no {@code tick()} of its own - subclasses that do have one call {@code super.tick()},
     * so this still runs for all of them.
     */
    @Override
    public void tick() {
        previousSurface = currentSurface;
        super.tick();
        if (this.level().isClientSide() && this.isOnFire()) {
            spawnBurningParticles();
        }
        // D16: Corpses freeze in place; skip alive-only combat, stagger, bleeding, climb and part box loops.
        if (isDying()) {
            return;
        }
        boolean sample = !level().isClientSide() && ((tickCount + getId()) & 15) == 0;
        long started = sample ? System.nanoTime() : 0;
        currentSurface = surfaceFrame();
        ClimbController.afterTick(this);
        long syncNanos = sample ? System.nanoTime() - started : 0;
        // The emergence window is counted down here rather than in a tick() of its own:
        // this class already has one and subclasses call super.tick(), so folding it in
        // avoids a second override that a future subclass would have to remember to call.
        if (emergeTicks > 0 && --emergeTicks == 0 && emergeHeld) {
            emergeHeld = false;
            releaseTemporaryAiHold(true);
        }
        if (!this.level().isClientSide()) {
            tickStagger();
        }
        tickBleeding();
        tickMeleeContact();
        if (sample) started = System.nanoTime();
        updatePartPositions();
        if (sample) com.myhd2.hd2enemies.combat.swarm.SwarmMetrics.entity(
                System.nanoTime() - started, syncNanos);
        if (!this.level().isClientSide()) {
            tickDebugDuelTarget();
        }
    }

    @Override public int surfaceFrame() { return entityData.get(DATA_SURFACE); }
    @Override public int priorSurfaceFrame() { return previousSurface; }
    @Override public void setSurfaceFrame(int bits) { entityData.set(DATA_SURFACE, bits); }
    public String climbStatus() { return ClimbController.inspect(this, surfaceController); }

    @Override
    public void travel(Vec3 input) {
        if (ClimbController.supports(this)) {
            if (level() instanceof ServerLevel server) {
                if (surfaceController == null) surfaceController = new ClimbController();
                if (surfaceController.travel(this, server)) {
                    tryCheckInsideBlocks();
                    return;
                }
            } else if (SurfaceClimb.active(this)) {
                calculateEntityAnimation(true);
                return;
            }
        }
        // Scale only the AI's horizontal push, after navigation has set its pace.
        // Velocity already contains knockback, gravity and inertia. Leave it alone.
        if (level() instanceof ServerLevel && brokenMask() != 0 && collapsed()) {
            double scale = collapsedMoveScale();
            if (scale < 1.0D) {
                input = input.multiply(scale, 1.0D, scale);
            }
        }
        super.travel(input);
    }

    /** Species hook: horizontal travel scale while collapsed with a destroyed movement limb. */
    protected double collapsedMoveScale() {
        return 1.0D;
    }

    @Override
    public net.minecraft.world.phys.AABB getBoundingBoxForCulling() {
        var box = super.getBoundingBoxForCulling();
        var surface = SurfaceClimb.pose(this, 1);
        if (!surface.active()) return box;
        return box.minmax(surface.bounds(box, position())).inflate(getBbWidth());
    }

    // ================================================================== multipart parts
    //
    // 0005H section 29. The entity AABB is for navigation, blocking and broad-phase queries;
    // precise gunshots go through part volumes. Multipart is what connects the two: with a
    // PartEntity per part, the ENGINE raycasts against the parts, so a shot into the empty
    // corner of the big box hits nothing instead of resolving to the nearest part.
    //
    // Opt-in per species (`global.multipart`), because it changes how every query sees the
    // creature and a species that has not been tested with it should not silently get it.

    /** One per part, in definition order. Null until built. */
    private TerminidPartEntity[] parts;

    /** The array handed to the engine. Cached - getParts() is called per query. */
    private net.neoforged.neoforge.entity.PartEntity<?>[] partArray;

    /** The part most recently struck, for the damage readout. Not synced. */
    private TerminidPartDefinition lastHitPart;

    @Override
    public boolean isMultipartEntity() {
        return settings().multipart() && !definition().parts().isEmpty();
    }

    @Override
    public net.neoforged.neoforge.entity.PartEntity<?>[] getParts() {
        // Cached on purpose: the engine calls this for every entity query in the area, and
        // allocating an array per call is the exact mistake NeoForge's own Javadoc warns
        // about for this method.
        if (partArray == null) {
            buildParts();
        }
        return partArray;
    }

    private void buildParts() {
        if (!isMultipartEntity()) {
            partArray = new net.neoforged.neoforge.entity.PartEntity<?>[0];
            return;
        }
        java.util.List<TerminidPartDefinition> defs = definition().parts();
        parts = new TerminidPartEntity[defs.size()];
        partArray = new net.neoforged.neoforge.entity.PartEntity<?>[defs.size()];
        for (int i = 0; i < defs.size(); i++) {
            parts[i] = new TerminidPartEntity(this, defs.get(i));
            partArray[i] = parts[i];
        }
        // Registered on BOTH sides. NeoForge surfaces part entities through
        // `Level#getPartEntities()`, and that list is what makes an AABB entity query return
        // them - which is exactly what a raycast goes through. Registering them only on the
        // server would leave the CLIENT still testing the big box, and the client's crosshair
        // indicator is drawn from the client's own raycast: it would keep reporting a hit in
        // the empty corner of the box long after the server had zeroed the damage.
        for (TerminidPartEntity p : parts) {
            this.level().addFreshEntity(p);
        }
        updatePartPositions();
    }

    /**
     * Pushes every part's current world box.
     * <p>
     * Runs after {@code super.tick()}, so the box the engine tests this tick is the one the
     * creature actually has this tick. Doing it before would leave every part one tick stale,
     * which on a charging Behemoth is most of a block.
     */
    private void updatePartPositions() {
        if (parts == null) {
            if (isMultipartEntity()) {
                buildParts();
            }
            return;
        }
        Vec3 origin = position();
        float yaw = this.yBodyRot;
        long mask = brokenMask();
        int surf = currentSurface;
        // Skip recomputing identical world AABBs when stationary and state unchanged.
        if (Double.isFinite(lastPartX)
                && Math.abs(origin.x - lastPartX) < 1.0E-4D
                && Math.abs(origin.y - lastPartY) < 1.0E-4D
                && Math.abs(origin.z - lastPartZ) < 1.0E-4D
                && Math.abs(yaw - lastPartYaw) < 0.05F
                && mask == lastPartBrokenMask
                && surf == lastPartSurface) {
            return;
        }
        // D2: Throttle part box updates for distant mobs (>48 blocks from nearest player) to 4-tick cadence.
        if (!isDying() && Double.isFinite(lastPartX)
                && ((tickCount + getId()) & 3) != 0
                && mask == lastPartBrokenMask
                && this.level().getNearestPlayer(this, 48.0D) == null) {
            return;
        }
        lastPartX = origin.x;
        lastPartY = origin.y;
        lastPartZ = origin.z;
        lastPartYaw = yaw;
        lastPartBrokenMask = mask;
        lastPartSurface = surf;
        TerminidHitTransform t = hitTransform();
        boolean collapsed = collapsed();
        var surface = SurfaceClimb.pose(this, 1);
        for (TerminidPartEntity p : parts) {
            if (!p.part().hasVolume(collapsed)
                    || ((p.part().hasTag("main_relay") || p.part().hasTag("behind_leg_plate"))
                        && !TerminidHitResolver.available(definition(), p.part(), mask))) {
                p.setWorldBox(PARKED_PART_BOX);
                continue;
            }
            p.setWorldBox(surface.bounds(TerminidHitResolver.localBoxToWorld(t, origin, yaw,
                    p.part().volume(collapsed)), origin));
        }
    }

    /** Called by a part when it is struck, so the damage readout can name it. */
    public void notePartHit(TerminidPartDefinition part) {
        this.lastHitPart = part;
    }

    /**
     * A player standing on the back must not be shoved off it.
     *
     * <p>The standing height is INSIDE the collision box - the box is 3.6 tall and the back is
     * at 3.35 - so Minecraft's {@code pushEntities} treated a rider as an overlapping entity and
     * pushed them out every tick. The surface was right and unusable.
     *
     * <p>Evaluated from geometry, not from ride state, because the client predicts its own
     * movement: an exemption the client could not work out would leave it pushing locally while
     * the server did not, and the player would rubber-band.
     *
     * <p>Only players are exempted, and only inside the landing band - walking into the
     * creature's flank still bumps, so it stays solid.
     */
    @Override
    public boolean canCollideWith(net.minecraft.world.entity.Entity other) {
        if (other instanceof net.minecraft.world.entity.player.Player
                && this instanceof com.myhd2.hd2enemies.surface.IRideableCarrier carrier) {
            var surface = carrier.rideableSurface();
            if (surface != null && surface.isWithinSurfaceBand(other)) {
                return false;
            }
        }
        return super.canCollideWith(other);
    }

    /**
     * A multipart creature's own collision box is <b>not</b> a valid target - only its parts are.
     * <p>
     * <b>This is the vanilla multipart contract</b>, and it was missing here.
     * {@code EnderDragon.isPickable()} returns {@code false} for exactly this reason (verified in
     * the 1.21.1 sources, not assumed): the parent's box is an axis-aligned envelope that is
     * LARGER than the model, so anything that raycasts against it is aiming at a box, not at a
     * creature.
     * <p>
     * <b>What it cost.</b> TaCZ gathers projectile candidates with
     * {@code isPickable() && !isSpectator()} and then keeps the CLOSEST hit along the ray
     * ({@code EntityUtil.findEntityOnPath}). The parent's box is entered before any part box, so
     * the bullet <b>always</b> hit the parent and {@code getHitLocation()} was a point on the big
     * box - frequently in the empty flank that {@code EntityType.sized}'s single horizontal
     * number forces on a creature 4.05 wide but 5.48 long. Two symptoms followed, both
     * range-dependent because the angle is:
     * <ul>
     *   <li>the impact point could sit outside every hit volume, and {@code MISS_TOLERANCE} then
     *       cancelled the round outright - reported as "离远了子弹会穿过虫子不会命中";</li>
     *   <li>when it did resolve, {@code resolveRay} had to guess the part from a point on the big
     *       box, and at a shallow angle the "nearest volume centre to the aim line" rule lands on
     *       whatever sits along the body rather than the limb that was aimed at - reported as
     *       "伤害也会锐减" (a 3200 recoilless transfers 1000 through a plate, 600 through a leg,
     *       but 3000 through the core).</li>
     * </ul>
     * With the parent out of the candidate list, the round hits the actual part volume, the impact
     * point is on real geometry, and {@link TerminidPartEntity#hurt} forwards to this entity and
     * records which part it was - so the resolution gets more accurate, not less.
     * <p>
     * <b>Does not affect damage, only picking.</b> Explosions, {@code /hd2enemy hit} and every
     * {@code LivingIncomingDamageEvent} path call {@code hurt()} directly and never raycast.
     * Melee still works: the client picks a part and the part forwards.
     * <p>
     * Returns true when multipart is off, so a species that has not opted in keeps the plain
     * single-box behaviour it had before.
     */
    @Override
    public boolean isPickable() {
        return !isMultipartEntity();
    }

    /** The part most recently struck, or null. */
    public TerminidPartDefinition lastHitPart() {
        return lastHitPart;
    }

    /** True when any destroyed part carries the tag. Reads the synced mask. */
    public boolean anyBrokenTag(String tag) {
        return brokenCountWithTag(tag) > 0;
    }

    /**
     * Fires the part-destruction clip, if this species has one.
     * <p>
     * One clip per leg, because the hidden leg means the clip has to show the SURVIVING
     * legs taking the load - which is side-specific and cannot be a single generic clip.
     * This was Warrior-only until the audit for F found that both new species
     * lost a leg in total silence.
     * <p>
     * <b>The locomotion controller is NOT stood down for this.</b> These clips cover 16 of
     * 33-35 bones, so yielding would snap every uncovered bone back to the model's standing
     * pose - the creature visibly stands up for a second. It also does not need to: the leg
     * is hidden outright by the renderer, so the missing limb reads correctly whether or not
     * this clip wins the bone, and the collapse pose underneath it is static. What survives
     * is the parts of the rig the collapse pose does not drive - jaws, mandibles, collars,
     * shields - which is where the flinch actually shows.
     */
    protected void playPartDestroyedAnimation(TerminidPartDefinition part) {
        String clip = part.hasTag(MOVEMENT_TAG) ? legDestroyedTrigger(part.id()) : null;
        if (clip == null && part.hasTag(FATAL_TAG)) {
            clip = headDestroyedTrigger();
        }
        if (clip != null) {
            triggerAnim("damage", clip);
        }
    }

    private MeleeWindup queuedMelee;
    private String lastMeleeAction;
    private long lastMeleeStart;

    /** Species hook: telegraphed melee strike profile, or null for species with custom melee. */
    protected MeleeWindup.Strike defaultMeleeStrike() {
        return null;
    }

    /** Species hook: extra species gate for continuing a telegraphed melee strike. */
    protected boolean speciesAllowsMeleeStrike() {
        return true;
    }

    /** Vanilla's melee goal already owns the cooldown. Begin a telegraphed strike here,
     * then do the one vanilla damage call only when the striking limb reaches the target. */
    @Override
    public boolean doHurtTarget(net.minecraft.world.entity.Entity target) {
        MeleeWindup.Strike defaultStrike = defaultMeleeStrike();
        if (defaultStrike != null) {
            return startMelee(target, defaultStrike);
        }
        // The Titan has its own PREPARE / ACTIVE / RECOVERY timeline.
        boolean hit = super.doHurtTarget(target);
        if (hit && !isDying() && !isStaggered() && !isCallingReinforcement()) playAttackAnimation();
        return hit;
    }

    protected boolean meleeReady() {
        return level() instanceof ServerLevel && queuedMelee == null && canContinueStrike();
    }

    private boolean canContinueStrike() {
        if (!isAlive() || isRemoved() || isDying() || isStaggered() || isEmerging()
                || isCallingReinforcement() || isNoAi() || isPassenger() || SurfaceClimb.active(this)) return false;
        return speciesAllowsMeleeStrike();
    }

    protected final boolean startMelee(Entity target, MeleeWindup.Strike strike) {
        if (strike == null || !meleeReady() || !(target instanceof LivingEntity living)
                || !validMeleeTarget(living)) return false;
        long now = level().getGameTime();
        queuedMelee = new MeleeWindup(target.getUUID(), target.getId(), strike, now);
        // Guard / Charger follow-through may last past the next vanilla attack interval.
        // A new trigger of the identical RawAnimation alone would leave the old clip running.
        if (strike.trigger.equals(lastMeleeAction) && now - lastMeleeStart < 40)
            stopTriggeredAnim("action", strike.trigger);
        triggerAnim("action", strike.trigger);
        lastMeleeAction = strike.trigger;
        lastMeleeStart = now;
        HD2Enemies.logger().debug("[strike] start id={} target={} kind={} t={} due={}",
                getId(), target.getId(), strike, now, queuedMelee.due());
        return true;
    }

    protected boolean validMeleeTarget(LivingEntity target) {
        return target.level() == level() && target.isAlive() && !target.isRemoved()
                && !target.isSpectator() && !isSameFaction(target) && canAttack(target)
                && isWithinMeleeAttackRange(target) && hasLineOfSight(target);
    }

    protected boolean usableStrike(MeleeWindup.Strike strike) { return true; }

    protected void onMeleeContact(LivingEntity original) {}

    private void tickMeleeContact() {
        MeleeWindup swing = queuedMelee;
        if (swing == null || !(level() instanceof ServerLevel server)) return;
        long now = server.getGameTime();
        if (!canContinueStrike() || !usableStrike(swing.strike())
                || now < swing.started() || now > swing.due()) {
            queuedMelee = null;
            stopTriggeredAnim("action", swing.strike().trigger);
            HD2Enemies.logger().debug("[strike] interrupt id={} kind={} t={}", getId(), swing.strike(), now);
            return;
        }
        if (now < swing.due()) return;
        queuedMelee = null; // Consume before calling out to damage events.
        Entity entity = server.getEntity(swing.targetId());
        LivingEntity original = entity instanceof LivingEntity living
                && swing.matches(living.getId(), living.getUUID()) ? living : null;
        boolean hit = original != null && getTarget() == original && validMeleeTarget(original)
                && super.doHurtTarget(original);
        // The Warrior's sweep can still clip other creatures when the primary side-steps.
        onMeleeContact(original);
        HD2Enemies.logger().debug("[strike] contact id={} target={} kind={} t={} age={} hit={}",
                getId(), swing.targetId(), swing.strike(), now, now - swing.started(), hit);
    }

    /** Species hook: whether AI should resume when a call ends (a frenzied Warrior says no). */
    protected boolean canActAfterCall() {
        return true;
    }

    /**
     * Species hook: may this creature patrol with its group right now?
     * <p>
     * Default true. The Warrior returns false while frenzied - a last-stand charge is not a
     * patrol - which is why the patrol goal asks this instead of {@code isEnraged()}.
     */
    public boolean canPatrol() {
        return true;
    }

    /**
     * How willing this species is to break off and call for reinforcements.
     * <p>
     * {@code 0} means never - a heavy line unit stands and fights. Read from the JSON rather
     * than checked per species, so the roster can be re-balanced without touching the
     * director. The default (a species that says nothing) is {@code 1.0}, which preserves
     * the pre-0005F behaviour where any eligible member could call.
     */
    public double reinforcementCallerWeight() {
        return settings().reinforcementCallerWeight();
    }

    /**
     * True while mid-swing.
     * <p>
     * Lives on the base class because caller selection asks it of <i>any</i> candidate -
     * a creature that is already swinging at something should not be chosen to stop and
     * bellow. It was Warrior-only until a second species needed to be a caller, which is
     * the same generification gap as {@code isCallingReinforcement()}.
     */
    public boolean isAttacking() {
        return queuedMelee != null || this.swinging || this.attackAnim > 0.0F;
    }

    // ------------------------------------------------------------------ faction

    /**
     * True when the other entity is on this creature's side.
     * <p>
     * Namespace test rather than a class check, mirroring how the weapon layer identifies
     * Terminids: HD2Enemies must not have to know about a future Automaton mod, and adding a
     * second faction should mean adding a namespace, not editing every targeting goal.
     */
    public boolean isSameFaction(Entity other) {
        if (other == null) {
            return false;
        }
        if (other == this) {
            return true;
        }
        if (isDebugDuelTarget(other)) {
            return false;
        }
        ResourceLocation theirSpecies = com.myhd2.hd2enemies.data.TerminidSpeciesRegistry
                .speciesOf(other);
        if (theirSpecies == null) {
            return false;
        }
        return theirSpecies.getNamespace().equals(speciesId().getNamespace());
    }

    /** Optional debug-duel opponent UUID set by the AI debug stick (never holds Entity refs). */
    private UUID debugDuelTargetId;

    /** Forces this Terminid to duel another living entity, bypassing same-faction target blocks. */
    public void setDebugDuelTarget(LivingEntity target) {
        if (target == null || target == this || !target.isAlive() || isDying()) {
            this.debugDuelTargetId = null;
            return;
        }
        this.debugDuelTargetId = target.getUUID();
        super.setTarget(target);
        this.setLastHurtByMob(target);
    }

    public void clearDebugDuelTarget() {
        this.debugDuelTargetId = null;
    }

    public boolean hasDebugDuelTarget() {
        return this.debugDuelTargetId != null;
    }

    public boolean isDebugDuelTarget(Entity other) {
        return other != null && this.debugDuelTargetId != null
                && this.debugDuelTargetId.equals(other.getUUID());
    }

    private void tickDebugDuelTarget() {
        if (this.debugDuelTargetId == null) {
            return;
        }
        if (isDying() || !(this.level() instanceof ServerLevel serverLevel)) {
            this.debugDuelTargetId = null;
            return;
        }
        Entity opponent = serverLevel.getEntity(this.debugDuelTargetId);
        if (!(opponent instanceof LivingEntity living) || !living.isAlive()) {
            this.debugDuelTargetId = null;
            return;
        }
        if (this.getTarget() != living) {
            super.setTarget(living);
        }
    }

    /** Hard block on targeting a same-faction creature, unless explicitly paired via debug duel. */
    @Override
    public void setTarget(LivingEntity target) {
        if (target != null && isSameFaction(target) && !isDebugDuelTarget(target)) {
            return;
        }
        super.setTarget(target);
    }

    // ------------------------------------------------------------------ group

    @Override
    public void onAddedToLevel() {
        super.onAddedToLevel();
        // A saved UUID outlives the director's runtime membership after chunk unload.
        // Resolve only on the owner thread, never during asynchronous NBT decoding.
        if (groupId != null && level() instanceof ServerLevel server) {
            var director = com.myhd2.hd2enemies.combat.director.TerminidCombatDirectors.peek(server);
            var registered = director == null || director.isClosed() ? null : director.groups().byMember(getUUID());
            groupId = registered == null ? null : registered.groupId();
        }
    }

    public UUID groupId() {
        return groupId;
    }

    public void setGroupId(UUID id) {
        this.groupId = id;
    }

    public boolean isGrouped() {
        return groupId != null;
    }

    public SpawnSource spawnSource() {
        return spawnSource;
    }

    public void setSpawnSource(SpawnSource source) {
        this.spawnSource = source == null ? SpawnSource.DEBUG : source;
    }

    public int spawnProtectionTicks() {
        return spawnProtectionTicks;
    }

    public void setSpawnProtectionTicks(int ticks) {
        this.spawnProtectionTicks = ticks;
    }

    /**
     * Starts the post-spawn no-attack window (task section 77).
     * <p>
     * A breach must not instantly delete a player standing on it. There is no emergence
     * animation to hide, so this is a short mute rather than an invulnerability period.
     */
    public void applySpawnProtection(int ticks) {
        setSpawnProtectionTicks(Math.max(0, ticks));
    }

    protected void tickSpawnProtection() {
        if (spawnProtectionTicks > 0) {
            spawnProtectionTicks--;
        }
    }

    // ------------------------------------------------------------------ persistence

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        // Vanilla persists NoAI but our stagger/emergence/call clocks are transient. Only
        // omit a hold owned by those clocks; keep explicit NoAI and dying entities intact.
        if (ownsTemporaryAiHold && !isDying()) tag.remove("NoAI");
        if (groupId != null) {
            tag.putUUID("Hd2GroupId", groupId);
        }
        if (impacts.size() != 0 && !gibbed) {
            tag.putLongArray("Hd2Impacts", impacts.snapshot());
            if (isDying()) tag.putBoolean("Hd2ImpactCorpse", true);
        }
        // Use stable ids, not bit indices. The pose flag alone would resurrect a
        // severed leg's HP on reload while still drawing its stump.
        if (partState == null && carapace == null && !bleeding) return;
        CompoundTag wounds = new CompoundTag();
        if (partState != null) {
            for (TerminidPartDefinition p : partState.definition().parts()) {
                if (partState.definition().hpSlotOf(p) != p.index()) continue;
                float hp = partState.hpOf(p);
                if (hp < p.partHp()) wounds.putFloat("hp." + p.id(), hp);
            }
        }
        if (carapace != null) {
            for (int zone = 0; zone < CarapaceState.SLOTS; zone++) {
                float points = carapace.absorbed(zone);
                if (points > 0) wounds.putFloat("scar." + CarapaceState.id(zone), points);
            }
        }
        if (bleeding && bleedRemaining > 0) wounds.putFloat("bleed", bleedRemaining);
        if (!wounds.isEmpty()) tag.put("Hd2Wounds", wounds);
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        if (tag.hasUUID("Hd2GroupId")) {
            groupId = tag.getUUID("Hd2GroupId");
        }
        if (com.myhd2.hd2physicslab.ImpactSurface.supported(speciesId().getPath())) {
            ImpactMarks restored = ImpactMarks.restore(tag.getLongArray("Hd2Impacts"));
            if (restored.size() > 0 && tag.getBoolean("Hd2ImpactCorpse") && getHealth() <= 0) {
                // Vanilla restores DeathTime. Do not start a new hold, attack or crush on reload.
                deathStartTick = level().getGameTime() - deathTime;
                getEntityData().set(DATA_DYING, true);
            }
            if (restored != impacts) publishImpacts(restored);
        }
        if (!tag.contains("Hd2Wounds", net.minecraft.nbt.Tag.TAG_COMPOUND)) return;
        CompoundTag wounds = tag.getCompound("Hd2Wounds");
        TerminidPartState state = partState();
        for (TerminidPartDefinition p : state.definition().parts()) {
            String key = "hp." + p.id();
            if (wounds.contains(key, net.minecraft.nbt.Tag.TAG_FLOAT)) {
                state.restorePool(p, wounds.getFloat(key));
            }
        }
        syncBrokenMask();
        for (TerminidPartDefinition p : state.definition().parts()) {
            if (state.isBroken(p) && p.onDestroyed() == TerminidPartDefinition.OnDestroyed.DISABLE_BILE) {
                onSpeciesPartDestroyed(p, p.onDestroyed());
            }
        }
        float left = wounds.getFloat("bleed");
        if (Float.isFinite(left) && left > 0 && settings().bleedPool() > 0) {
            bleeding = true;
            bleedRemaining = Math.min(left, settings().bleedPool());
        }
        for (int zone = 0; zone < CarapaceState.SLOTS; zone++) {
            if (!definition().visuals().supports(zone)) continue;
            float points = wounds.getFloat("scar." + CarapaceState.id(zone));
            if (!(points > 0) || !Float.isFinite(points)) continue;
            if (carapace == null) carapace = new CarapaceState();
            carapace.strike(zone, points, definition().part(CarapaceState.plate(zone)).partHp(), false);
        }
        if (carapace != null) getEntityData().set(DATA_CARAPACE, carapace.bits());
    }

    /** Exposed so the damage layer can log without importing the entity's package. */
    public String debugName() {
        return this.getUUID().toString().substring(0, 8);
    }

    /** Convenience for the species hooks that need a server level. */
    protected ServerLevel serverLevel() {
        return this.level() instanceof ServerLevel sl ? sl : null;
    }
}
