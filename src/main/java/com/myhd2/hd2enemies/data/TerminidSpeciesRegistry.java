package com.myhd2.hd2enemies.data;

import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.registries.DeferredHolder;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The species catalogue: which species exist, what entity type each one is, and how to
 * spawn one.
 * <p>
 * This is the piece that turns "add a Terminid" from a code change into a registration.
 * Before it, spawning meant calling {@code new WarriorEntity(...)} directly from the
 * reinforcement manager, the breach logic and the debug commands - three places that would
 * each have needed editing for a second creature, and three places that would have drifted.
 * Now they all ask this registry for a species id and get an entity back.
 * <p>
 * <b>No reflection.</b> The entity type is captured as a {@link DeferredHolder} at
 * registration and creation goes through {@code EntityType#create}, which is the vanilla
 * factory path. {@code Class.forName} + a constructor lookup would have been shorter to
 * write and would have broken silently under obfuscation.
 * <p>
 * Registration order matters only in that it must happen during mod construction; lookups
 * are plain map reads and are safe from any thread afterwards.
 */
public final class TerminidSpeciesRegistry {

    /**
     * One registered species.
     *
     * @param speciesId stable id, e.g. {@code hd2enemies:warrior}
     * @param type      the registered entity type; a lazy holder, so this can be captured
     *                  before the registry event has run
     */
    public record Species(ResourceLocation speciesId,
                          DeferredHolder<EntityType<?>, ? extends EntityType<?>> type) {
    }

    private static final Map<ResourceLocation, Species> BY_ID = new LinkedHashMap<>();

    /**
     * Reverse index for "what species is this entity" - the faction test needs it.
     * <p>
     * Built <b>lazily</b>, on the first lookup. It cannot be built at registration time:
     * resolving a {@code DeferredHolder} before the registry event has run throws
     * "Trying to access unbound value", and registration happens during mod construction -
     * which is exactly how this crashed the server the first time it was tried.
     */
    private static volatile Map<EntityType<?>, ResourceLocation> byType;

    private TerminidSpeciesRegistry() {
    }

    /**
     * Registers a species. Call once per species during mod construction.
     *
     * @param speciesId the id its JSON must declare
     * @param type      the entity type holder
     */
    public static <T extends TerminidEntity> void register(
            ResourceLocation speciesId,
            DeferredHolder<EntityType<?>, ? extends EntityType<?>> type) {
        Species previous = BY_ID.put(speciesId, new Species(speciesId, type));
        if (previous != null) {
            HD2Enemies.logger().warn("[HD2Enemies] species {} registered twice", speciesId);
        }
        // Force the reverse index to be rebuilt on next use rather than touching the holder.
        byType = null;
    }

    /** The species an entity belongs to, or null when it is not one of ours. */
    public static ResourceLocation speciesOf(Entity entity) {
        if (entity == null) {
            return null;
        }
        Map<EntityType<?>, ResourceLocation> index = byType;
        if (index == null) {
            index = buildTypeIndex();
            byType = index;
        }
        return index.get(entity.getType());
    }

    /** Resolves every holder into a type -> species id map. Safe once the registry is frozen. */
    private static Map<EntityType<?>, ResourceLocation> buildTypeIndex() {
        Map<EntityType<?>, ResourceLocation> index = new HashMap<>();
        for (Species species : BY_ID.values()) {
            try {
                index.put(species.type().get(), species.speciesId());
            } catch (Throwable t) {
                // Not bound yet - a lookup before the registry event. Leave it out; the next
                // call rebuilds.
                HD2Enemies.logger().debug(
                        "[HD2Enemies] species {} not bound yet during type index build",
                        species.speciesId());
            }
        }
        return index;
    }

    public static Species get(ResourceLocation speciesId) {
        return speciesId == null ? null : BY_ID.get(speciesId);
    }

    public static boolean exists(ResourceLocation speciesId) {
        return speciesId != null && BY_ID.containsKey(speciesId);
    }

    /** Every registered species id, in registration order. */
    public static List<ResourceLocation> speciesIds() {
        return new ArrayList<>(BY_ID.keySet());
    }

    /**
     * Species that have both an entity type and a loaded definition.
     * <p>
     * The two can legitimately disagree - a JSON can be missing or malformed - and the
     * debug commands should show that rather than pretend everything is fine.
     */
    public static List<ResourceLocation> fullyDefinedSpeciesIds() {
        List<ResourceLocation> out = new ArrayList<>();
        for (ResourceLocation id : BY_ID.keySet()) {
            if (TerminidDefinitionRegistry.get(id) != null) {
                out.add(id);
            }
        }
        return out;
    }

    /**
     * Creates one entity of a species.
     * <p>
     * Goes through {@code EntityType#create}, which is the same path {@code /summon} uses,
     * so anything that works here works there and vice versa.
     *
     * @return the entity, already positioned, or null when the species is unknown or the
     *         type refused to create (which happens when a spawn event cancels it)
     */
    public static TerminidEntity create(ServerLevel level, ResourceLocation speciesId,
                                        Vec3 pos) {
        Species species = get(speciesId);
        if (species == null) {
            HD2Enemies.logger().warn("[HD2Enemies] cannot spawn unknown species {}", speciesId);
            return null;
        }
        EntityType<?> type = species.type().get();
        Entity created = type.create(level);
        if (!(created instanceof TerminidEntity terminid)) {
            HD2Enemies.logger().error(
                    "[HD2Enemies] species {} did not create a TerminidEntity", speciesId);
            return null;
        }
        terminid.moveTo(pos.x, pos.y, pos.z, terminid.getYRot(), terminid.getXRot());
        return terminid;
    }

    /**
     * Creates, positions and adds an entity to the world in one step.
     *
     * @param spawnType what to report to {@code finalizeSpawn}; use
     *                  {@link MobSpawnType#COMMAND} for debug spawns
     */
    public static TerminidEntity spawn(ServerLevel level, ResourceLocation speciesId, Vec3 pos,
                                       float yRot, MobSpawnType spawnType) {
        TerminidEntity entity = create(level, speciesId, pos);
        if (entity == null) {
            return null;
        }
        entity.setYRot(yRot);
        entity.setYBodyRot(yRot);
        entity.setYHeadRot(yRot);
        entity.finalizeSpawn(level, level.getCurrentDifficultyAt(BlockPos.containing(pos)),
                spawnType, null);
        if (!level.addFreshEntity(entity)) {
            return null;
        }
        return entity;
    }

    /** Registers nothing; exists so callers can force class initialisation in tests. */
    public static void bootstrap() {
        // Intentionally empty - registration happens from HD2Entities during mod construction.
    }
}
