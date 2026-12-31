package com.myhd2.hd2enemies.registry;

import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.entity.terminid.BehemothChargerEntity;
import com.myhd2.hd2enemies.entity.terminid.BileTitanEntity;
import com.myhd2.hd2enemies.entity.terminid.HiveGuardEntity;
import com.myhd2.hd2enemies.entity.terminid.ScavengerEntity;
import com.myhd2.hd2enemies.entity.terminid.WarriorEntity;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Entity registration for HD2Enemies.
 * <p>
 * No natural spawning. Every species exists only via /summon or the debug commands.
 * Real spawning is the Mission AI Director's job (a later task).
 * <p>
 * <b>Adding a species is three lines plus a JSON file</b> - an entity type, an attribute
 * line, and a {@code TerminidSpeciesRegistry.register} call. Nothing else in the mod needs
 * to learn the new name: spawning, faction tests, the damage pipeline and the debug commands
 * all go through the species registry.
 */
public final class HD2Entities {

    public static final DeferredRegister<EntityType<?>> ENTITY_TYPES =
            DeferredRegister.create(Registries.ENTITY_TYPE, HD2Enemies.MOD_ID);

    public static final DeferredHolder<EntityType<?>, EntityType<WarriorEntity>> WARRIOR =
            ENTITY_TYPES.register("warrior", () -> EntityType.Builder
                    .of(WarriorEntity::new, MobCategory.MONSTER)
                    // Model is ~1.74 x 1.14 x 2.24 blocks at scale 1.0; the AABB only
                    // covers physics / navigation / coarse hits. Real body parts use
                    // their own local hit volumes, not this box. Kept in step with the
                    // renderer's MODEL_SCALE so visuals and physics agree.
                    .sized(1.6f * (float) WarriorEntity.MODEL_SCALE,
                            1.3f * (float) WarriorEntity.MODEL_SCALE)
                    .clientTrackingRange(10)
                    .build(ResourceLocation.fromNamespaceAndPath(HD2Enemies.MOD_ID, "warrior")
                            .toString()));

    /**
     * LIGHT species - small, fast, fragile, and the preferred reinforcement caller.
     * <p>
     * <b>Width comes from the TRUNK, not the mesh bounding box.</b> The box used to be
     * {@code 0.61 * MODEL_SCALE}, which is the mesh's full X extent - and that extent is
     * measured with the legs splayed out in the bind pose. A quadruped's visible body is
     * far narrower than that: the Scavenger's trunk is 0.43 blocks against a 0.61 mesh.
     * Sizing the box to the mesh makes the creature wider than it looks, which is felt as
     * "it is bigger than the model" and shows up as an AI problem, because a box that
     * wide will not fit through gaps the creature visibly walks through.
     * <p>
     * The numbers below are trunk extents (0.43 x 0.65 blocks at scale 1.0) with the width
     * given 1.6x headroom so the legs are not clipping through walls. Height still uses the
     * full mesh, because a creature's height really does include its raised head.
     */
    public static final DeferredHolder<EntityType<?>, EntityType<ScavengerEntity>> SCAVENGER =
            ENTITY_TYPES.register("scavenger", () -> EntityType.Builder
                    .of(ScavengerEntity::new, MobCategory.MONSTER)
                    .sized(0.69f * (float) ScavengerEntity.MODEL_SCALE,
                            0.65f * (float) ScavengerEntity.MODEL_SCALE)
                    .clientTrackingRange(10)
                    .build(ResourceLocation.fromNamespaceAndPath(HD2Enemies.MOD_ID, "scavenger")
                            .toString()));

    /**
     * ARMORED species - slow, tough, and the only target that can exercise outer-ring AP.
     * <p>
     * Same trunk-vs-mesh correction as the Scavenger, and it matters far more here: the
     * Hive Guard's mesh is 1.78 blocks wide but its trunk is 0.65, so the old box was
     * <b>five times the visible body width</b> and it could not path anywhere.
     */
    public static final DeferredHolder<EntityType<?>, EntityType<HiveGuardEntity>> HIVE_GUARD =
            ENTITY_TYPES.register("hive_guard", () -> EntityType.Builder
                    .of(HiveGuardEntity::new, MobCategory.MONSTER)
                    // WIDTH MUST CONTAIN THE LEGS. TaCZ raycasts bullets against this box,
                    // so any geometry outside it can never be hit at all - narrowing it to
                    // the trunk made the legs untouchable, which reads as "only the upper
                    // part of the leg has a hit volume". The full mesh X extent is 1.78
                    // blocks at scale 1.0 and the legs reach its edges.
                    .sized(1.78f * (float) HiveGuardEntity.MODEL_SCALE,
                            1.42f * (float) HiveGuardEntity.MODEL_SCALE)
                    .clientTrackingRange(10)
                    .build(ResourceLocation.fromNamespaceAndPath(HD2Enemies.MOD_ID, "hive_guard")
                            .toString()));

    private HD2Entities() {
    }

    /**
     * HEAVY species - the first non-quadruped, and the first with a real rig behind it.
     * <p>
     * <b>Width is the full mesh extent, deliberately.</b> The Scavenger and Hive Guard
     * comments below explain the trunk-vs-mesh distinction; this species is on the other
     * side of it. A hexapod's middle legs splay out to the full mesh width, TaCZ raycasts
     * against this box, and geometry outside it is unhittable - so sizing to the trunk would
     * make the legs untouchable. The mesh is 2.70 blocks wide at scale 1.0 and the legs
     * reach its edges.
     * <p>
     * ⚠️ 4.05 x 3.60 blocks at {@code MODEL_SCALE} is very wide for pathfinding and
     * <b>has not been calibrated against a player in game</b> (task §28 asks for exactly
     * that). Treat this as a starting value; the scale command can resize it live.
     */
    public static final DeferredHolder<EntityType<?>, EntityType<BehemothChargerEntity>>
            BEHEMOTH_CHARGER = ENTITY_TYPES.register("behemoth_charger", () -> EntityType.Builder
                    .of(BehemothChargerEntity::new, MobCategory.MONSTER)
                    // Geo measures 2.70 (X, width) x 2.40 (Y, height) x 3.65 (Z, length)
                    // blocks at scale 1.0.
                    //
                    // ⚠️ `sized()` takes ONE footprint number and applies it to BOTH X and Z,
                    // so the value has to be the LONGEST horizontal axis (3.65), not the
                    // width. Using 2.70 - the width - leaves the nose and the tail sticking
                    // out of the box, and `verify_enemy_defs.py` flags exactly that: the
                    // abdomen overhung by 1.55 blocks. Geometry outside the box cannot be hit
                    // by a TaCZ raycast, so the front of the head plate and the whole rear
                    // would have been immune. A square box slightly wider than the body is
                    // the cheap correct answer.
                    .sized(3.65f * (float) BehemothChargerEntity.MODEL_SCALE,
                            // ⚠️ DELIBERATELY SHORTER THAN THE MODEL (2.40). Do not "fix" it
                            // back to 2.40 without reading this.
                            //
                            // The ride surface puts a player's feet at world Y 2.85-3.35 above
                            // the creature's feet, and the model is 3.37 tall - so the box has
                            // to be short enough that a rider is ABOVE it. At 2.40 (world
                            // 3.60) the player's body overlapped the box and the engine
                            // resolved them sideways out of it every tick: reported as "I drop
                            // onto it and I think the entity pushes me away", and it was the
                            // fourth and last thing stopping anyone standing on this creature.
                            //
                            // 1.75 gives a box top at world 2.625. The lowest standing patch is 2.75, so
                            // every patch clears the box by at least 0.125 blocks and a rider never
                            // intersects it - which is the only thing that matters here.
                            //
                            // ⚠️ This is only safe BECAUSE the species is multipart. The old
                            // comment above is right that geometry outside the box cannot be
                            // hit by a TaCZ raycast - but that stops being true once the parts
                            // are registered as entities, because then the ray tests the PART
                            // boxes and the parent's box is only used for navigation and for
                            // blocking. Shortening it trades nothing.
                            //
                            // The creature still blocks: the box is 5.48 wide and 2.78 tall,
                            // which is what a player walking into its flank runs into.
                            1.75f * (float) BehemothChargerEntity.MODEL_SCALE)
                    .clientTrackingRange(12)
                    .build(ResourceLocation.fromNamespaceAndPath(HD2Enemies.MOD_ID,
                            "behemoth_charger").toString()));

    /**
     * Bile Titan - the first SUPER_HEAVY.
     * <p>
     * ⚠️⚠️ <b>THIS BOX IS DELIBERATELY SMALL, AND IT IS NOT THE BEHEMOTH'S SHAPE.</b> Do not
     * "fix" it to match the model's footprint (6.81 x 7.58 blocks) without reading this.
     * <p>
     * HD2 gives the Titan an {@code Underside} (4,000 HP / AV2 Light / ExDR 0%) marked FATAL -
     * "get underneath it" is the unit's own designed answer, and the user's requirement is
     * explicit: <i>the legs must be walkable, a box that is too big locks the player out</i>.
     * The parent box is the ONLY thing that blocks (parts never collide), so its footprint
     * decides whether that space exists at all.
     * <p>
     * Measured clearance: the feet are at -0.77 blocks and the lowest non-leg part at 2.40, so
     * there is <b>3.16 blocks of headroom</b> under the body and about <b>5.7 blocks between the
     * left and right feet</b>. A player is 1.8 tall and 0.6 wide.
     * <p>
     * 2.0 is the torso core's width (2.1), NOT the leg spread (7.58). The cost, stated rather
     * than hidden: the player cannot stand in a 2x2 column directly under the body centre. The
     * tail underside (3.7 blocks long), the gap between the legs and the space in front of the
     * head are all open, which is ample room to shoot the Underside from.
     * <p>
     * 2.2 tall keeps the box under the 3.16-block belly, so a player standing beside the legs is
     * never inside it. for the numbers and the
     * in-game checklist.
     */
    public static final DeferredHolder<EntityType<?>, EntityType<BileTitanEntity>> BILE_TITAN =
            ENTITY_TYPES.register("bile_titan", () -> EntityType.Builder
                    .of(BileTitanEntity::new, MobCategory.MONSTER)
                    .sized(2.0f * (float) BileTitanEntity.MODEL_SCALE,
                            2.2f * (float) BileTitanEntity.MODEL_SCALE)
                    .clientTrackingRange(16)
                    .build(ResourceLocation.fromNamespaceAndPath(HD2Enemies.MOD_ID,
                            "bile_titan").toString()));

    public static void register(IEventBus modBus) {
        ENTITY_TYPES.register(modBus);
        // Catalogue each species so the spawn factory, the faction test and the debug commands
        // can go from a species id to an entity type without a class check anywhere.
        com.myhd2.hd2enemies.data.TerminidSpeciesRegistry.register(WarriorEntity.SPECIES, WARRIOR);
        com.myhd2.hd2enemies.data.TerminidSpeciesRegistry.register(ScavengerEntity.SPECIES,
                SCAVENGER);
        com.myhd2.hd2enemies.data.TerminidSpeciesRegistry.register(HiveGuardEntity.SPECIES,
                HIVE_GUARD);
        com.myhd2.hd2enemies.data.TerminidSpeciesRegistry.register(
                BehemothChargerEntity.SPECIES, BEHEMOTH_CHARGER);
        com.myhd2.hd2enemies.data.TerminidSpeciesRegistry.register(
                BileTitanEntity.SPECIES, BILE_TITAN);
    }

    /**
     * POC values only - not final HD2 balance.
     * <p>
     * These are a <b>safety net</b>, not the authoritative numbers: the species JSON's
     * {@code global.maxHealth} is applied when an entity first builds its part state. The
     * Warrior shipped for several versions with 120 here and 250 in the JSON, and only the
     * JSON was ever meant to win.
     * <p>
     * {@code ATTACK_SPEED} is not part of {@code Monster.createMonsterAttributes()} - it only
     * brings {@code ATTACK_DAMAGE} - so every species must add it explicitly or anything
     * touching {@code getAttribute(ATTACK_SPEED)} throws an NPE.
     */
    public static void registerAttributes(EntityAttributeCreationEvent event) {
        event.put(WARRIOR.get(), WarriorEntity.createAttributes()
                .add(Attributes.MAX_HEALTH, 120.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.30D)
                .add(Attributes.ATTACK_DAMAGE, 55.0D) // HD2 wiki.gg: Warrior 55 Slash
                .add(Attributes.FOLLOW_RANGE, 32.0D)
                .add(Attributes.KNOCKBACK_RESISTANCE, 0.6D)
                .add(Attributes.ATTACK_SPEED, 4.0D)
                .build());

        // Fast and cheap. It has to close distance quickly because it cannot survive a
        // firefight - and it is the one that runs off to call for help.
        event.put(SCAVENGER.get(), ScavengerEntity.createAttributes()
                .add(Attributes.MAX_HEALTH, 60.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.34D)
                .add(Attributes.ATTACK_DAMAGE, 40.0D) // HD2 wiki.gg: Scavenger 40 Slash
                .add(Attributes.FOLLOW_RANGE, 28.0D)
                .add(Attributes.KNOCKBACK_RESISTANCE, 0.2D)
                .add(Attributes.ATTACK_SPEED, 3.0D)
                .build());

        // Slow and heavy. High knockback resistance is what makes it feel armoured: it walks
        // through the shots that would stagger a Scavenger.
        // 0.22 -> 0.30: the Hive Guard now walks at the Warrior's pace and only slows to
        // 0.22 while its shield is up (see HiveGuardEntity.SHIELD_SPEED). Standing still was
        // never the idea - the armour is what makes it hard, not the slowness.
        event.put(HIVE_GUARD.get(), HiveGuardEntity.createAttributes()
                .add(Attributes.MAX_HEALTH, 600.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.30D)
                .add(Attributes.ATTACK_DAMAGE, 55.0D) // HD2 wiki.gg: Hive Guard 55 Slash
                .add(Attributes.FOLLOW_RANGE, 32.0D)
                .add(Attributes.KNOCKBACK_RESISTANCE, 0.85D)
                .add(Attributes.ATTACK_SPEED, 2.0D)
                .build());

        // HD2 1:1, matching the species JSON's global.maxHealth (which is authoritative and
        // re-applied at spawn). Kept equal rather than left as a placeholder: a fallback that
        // disagrees with the real value is how the Warrior ended up shipping 120 here against
        // 250 in the JSON for several versions.
        event.put(BEHEMOTH_CHARGER.get(), BehemothChargerEntity.createAttributes()
                .add(Attributes.MAX_HEALTH, 3000.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.28D)
                .add(Attributes.ATTACK_DAMAGE, 90.0D) // HD2 wiki.gg: Behemoth Charger 90 Trample
                .add(Attributes.FOLLOW_RANGE, 40.0D)
                .add(Attributes.KNOCKBACK_RESISTANCE, 0.95D)
                .add(Attributes.ATTACK_SPEED, 1.5D)
                // Required by TerminidEntity.syncCollisionScale(), which keeps the collision
                // box in step with /hd2enemy scale. Without it that method finds no SCALE
                // attribute and silently does nothing, leaving the box at its registered
                // size while the model grows - i.e. the outer geometry becomes unhittable.
                .add(Attributes.SCALE, 1.0D)
                .build());

        // HD2 1:1 on health, matching the species JSON's global.maxHealth (which is
        // authoritative and re-applied at spawn). Kept equal rather than left as a
        // placeholder: a fallback that disagrees with the real value is how the Warrior ended
        // up shipping 120 here against 250 in the JSON for several versions.
        //
        // ⚠️ MISSING THIS ENTRY IS A HARD CRASH, NOT A DEGRADED CREATURE. The entity type
        // registers fine, the species loads fine, and `/hd2enemy summon bile_titan` throws
        // `NullPointerException: Cannot invoke AttributeSupplier.getValue(...) because
        // "this.supplier" is null` from EntityAttributeCreationEvent's absence. The log line
        // to search for is `Entity hd2enemies:bile_titan has no attributes`.
        //
        // MOVEMENT_SPEED 0.22 is slower than the Behemoth's 0.28: a SUPER_HEAVY that closes
        // ground as fast as a HEAVY removes the reason to fight it at range, which is what its
        // 25-30 block spray is for. POC - HD2 publishes no movement speed for this unit.
        // ATTACK_DAMAGE 70 against the Behemoth's 45; HD2's stomp is 1,000 melee, but the
        // project's melee numbers are not on HD2's scale (see the Warrior's stagger note).
        // FOLLOW_RANGE 48 is wider than the Behemoth's 40 because the unit's own attack range
        // is 30 - it has to see a target before it can decide to spray at it.
        event.put(BILE_TITAN.get(), BileTitanEntity.createAttributes()
                .add(Attributes.MAX_HEALTH, 6500.0D)
                // ⚠️ 0.22 -> 0.139，**跟 walk 的时长绑在一起**，别单独改一个。
                // walk 原来被 `retune_animations.py --tempo 0.632` 加速到 1.264 s，
                // 0.22 是按那个时长配的（5.56 格步幅 ÷ 1.264 s = 4.4 格/秒）。
                // 2026-09-29 把 tempo 回退成 1.0（2.000 s）之后，同样的步幅摊到 2 秒里
                // 就只有 5.56 ÷ 2.0 = 2.78 格/秒 —— 不降速度脚会打滑。
                // 换算：0.22 x (2.78 / 4.4) = 0.139。
                .add(Attributes.MOVEMENT_SPEED, 0.275D)
                .add(Attributes.ATTACK_DAMAGE, 1000.0D) // HD2 wiki.gg: Bile Titan 1000 Stomp
                .add(Attributes.FOLLOW_RANGE, 104.0D)
                .add(Attributes.KNOCKBACK_RESISTANCE, 1.0D)
                .add(Attributes.ATTACK_SPEED, 1.0D)
                // Required by TerminidEntity.syncCollisionScale(), which keeps the collision
                // box in step with /hd2enemy scale. Without it that method finds no SCALE
                // attribute and silently does nothing, leaving the box at its registered
                // size while the model grows - i.e. the outer geometry becomes unhittable.
                .add(Attributes.SCALE, 1.0D)
                .build());
    }
}
