package com.myhd2.hd2enemies.combat.director;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.myhd2.hd2enemies.HD2Enemies;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.neoforge.event.AddReloadListenerEvent;

import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Loads {@link CombatConfig} from {@code data/hd2enemies/combat/terminid_combat.json}
 * (task sections 81-83).
 * <p>
 * Read on startup and on resource reload only, then held as an immutable snapshot.
 * A reload replaces the snapshot; running groups pick the new values up on their next
 * decision and are never torn down mid-flight by a config change.
 * <p>
 * Missing fields fall back to {@link CombatConfig#DEFAULT}, so a partial file is valid.
 */
public final class CombatConfigLoader {

    private static final String DIRECTORY = "combat";
    private static final Gson GSON = new Gson();

    private static volatile CombatConfig current = CombatConfig.DEFAULT;

    private CombatConfigLoader() {
    }

    /** The snapshot every AI path reads. Never touches the file. */
    public static CombatConfig current() {
        return current;
    }

    public static void onAddReloadListener(AddReloadListenerEvent event) {
        event.addListener((ResourceManagerReloadListener) CombatConfigLoader::load);
    }

    private static void load(ResourceManager manager) {
        Map<ResourceLocation, Resource> files = manager.listResources(DIRECTORY,
                id -> id.getPath().endsWith("terminid_combat.json"));

        if (files.isEmpty()) {
            current = CombatConfig.DEFAULT;
            HD2Enemies.logger().info(
                    "[HD2Enemies] no combat config found - using built-in defaults");
            return;
        }

        files.forEach((fileId, resource) -> {
            try (Reader reader = new InputStreamReader(resource.open(), StandardCharsets.UTF_8)) {
                JsonObject root = GSON.fromJson(reader, JsonObject.class);
                current = parse(root == null ? new JsonObject() : root);
                HD2Enemies.logger().info(
                        "[HD2Enemies] combat config loaded from {} (detection={}, leash={}, "
                                + "maxTerminids={}, patrols={}, maxPatrolGroups={}, "
                                + "breachBudget={}, maxBreachWaves={}, cooldownTicks={})",
                        fileId, current.detectionRange(), current.combatLeash(),
                        current.maxActiveTerminids(), current.encounters().automaticPatrolEnabled(),
                        current.encounters().maxPatrolGroups(), current.encounters().breachBaseBudget(),
                        current.encounters().maxBreachWaves(), current.globalReinforcementCooldownTicks());
            } catch (Exception e) {
                HD2Enemies.logger().error(
                        "[HD2Enemies] failed to read combat config {} - keeping previous values",
                        fileId, e);
            }
        });
    }

    private static CombatConfig parse(JsonObject o) {
        CombatConfig d = CombatConfig.DEFAULT;
        return new CombatConfig(
                intOf(o, "strategicTickInterval", d.strategicTickInterval()),
                intOf(o, "groupDecisionInterval", d.groupDecisionInterval()),
                intOf(o, "targetRefreshInterval", d.targetRefreshInterval()),
                intOf(o, "detectionInterval", d.detectionInterval()),
                doubleOf(o, "detectionRange", d.detectionRange()),
                doubleOf(o, "closeDetectionRange", d.closeDetectionRange()),
                intOf(o, "suspiciousDuration", d.suspiciousTicks()),
                intOf(o, "searchDuration", d.searchTicks()),
                doubleOf(o, "combatLeash", d.combatLeash()),
                doubleOf(o, "patrolRadius", d.patrolRadius()),
                intOf(o, "defaultGroupSize", d.defaultGroupSize()),
                intOf(o, "maxActiveTerminids", d.maxActiveTerminids()),
                intOf(o, "maxActiveGroups", d.maxActiveGroups()),
                intOf(o, "maxReinforcementTerminids", d.maxReinforcementTerminids()),
                intOf(o, "globalReinforcementCooldown", d.globalReinforcementCooldownTicks()),
                intOf(o, "maxCallAttempts", d.maxCallAttempts()),
                doubleOf(o, "breachMinDistance", d.breachMinDistance()),
                doubleOf(o, "breachMaxDistance", d.breachMaxDistance()),
                intOf(o, "breachWarnTicks", d.breachWarnTicks()),
                intOf(o, "waveDelay", d.waveDelayTicks()),
                intListOf(o, "waveSizes", d.waveSizes()),
                compositionOf(o, "reinforcementComposition", d.reinforcementComposition()),
                intOf(o, "spawnProtectionTicks", d.spawnProtectionTicks()),
                doubleOf(o, "nearbyAlertRadius", d.nearbyAlertRadius()),
                doubleOf(o, "ricochetSpeedRetention", d.ricochetSpeedRetention()),
                doubleOf(o, "ricochetDamageRetention", d.ricochetDamageRetention()),
                intOf(o, "maxRicochetsPerRound", d.maxRicochetsPerRound()),
                doubleOf(o, "ricochetTraceBlocks", d.ricochetTraceBlocks()),
                encounterConfigOf(o, "encounters", d.encounters()));
    }

    /**
     * Reads the nested {@code encounters} object.
     *
     * <p>Same contract as the flat section above it: a missing field falls back to the built-in
     * default, but a field that is present and wrong is a hard error. The whole document is
     * then rejected by {@link #load} and the previous snapshot survives, which is what
     * "combat config must not partially load" means in practice - a half-applied encounter
     * config would leave the scheduler running with a spawn interval from one file and a
     * despawn radius from another.
     */
    private static com.myhd2.hd2enemies.combat.encounter.EncounterConfig encounterConfigOf(
            JsonObject o, String key,
            com.myhd2.hd2enemies.combat.encounter.EncounterConfig fallback) {
        if (!o.has(key) || !o.get(key).isJsonObject()) {
            return fallback;
        }
        JsonObject e = o.getAsJsonObject(key);
        return new com.myhd2.hd2enemies.combat.encounter.EncounterConfig(
                boolOf(e, "automaticPatrolEnabled", fallback.automaticPatrolEnabled()),
                boolOf(e, "automaticAmbientEnabled", fallback.automaticAmbientEnabled()),
                intOf(e, "patrolSpawnInterval", fallback.patrolSpawnInterval()),
                intOf(e, "patrolSpawnsPerPass", fallback.patrolSpawnsPerPass()),
                doubleOf(e, "patrolSpawnMinDistance", fallback.patrolSpawnMinDistance()),
                doubleOf(e, "patrolSpawnMaxDistance", fallback.patrolSpawnMaxDistance()),
                doubleOf(e, "patrolDespawnDistance", fallback.patrolDespawnDistance()),
                intOf(e, "patrolSpawnAttempts", fallback.patrolSpawnAttempts()),
                intOf(e, "patrolDespawnGraceTicks", fallback.patrolDespawnGraceTicks()),
                intOf(e, "maxPatrolGroups", fallback.maxPatrolGroups()),
                intOf(e, "patrolExpectedSize", fallback.patrolExpectedSize()),
                intOf(e, "patrolRespawnCooldownTicks", fallback.patrolRespawnCooldownTicks()),
                intOf(e, "patrolBaseBudget", fallback.patrolBaseBudget()),
                intOf(e, "breachBaseBudget", fallback.breachBaseBudget()),
                intOf(e, "objectiveGuardBaseBudget", fallback.objectiveGuardBaseBudget()),
                intOf(e, "ambientBaseBudget", fallback.ambientBaseBudget()),
                intOf(e, "breachEntitiesPerWave", fallback.breachEntitiesPerWave()),
                intOf(e, "maxBreachWaves", fallback.maxBreachWaves()),
                intOf(e, "debugMaxEncounterEntities", fallback.debugMaxEncounterEntities()),
                intOf(e, "missionDifficultyFallback", fallback.missionDifficultyFallback()),
                doubleOf(e, "patrolViewConeDegrees", fallback.patrolViewConeDegrees()));
    }

    private static boolean boolOf(JsonObject o, String key, boolean fallback) {
        if (!o.has(key)) {
            return fallback;
        }
        if (!o.get(key).isJsonPrimitive() || !o.getAsJsonPrimitive(key).isBoolean()) {
            throw new IllegalArgumentException("combat config: " + key + " must be a boolean");
        }
        return o.get(key).getAsBoolean();
    }

    /**
     * Reads {@code [{"species": "hd2enemies:scavenger", "weight": 6}, ...]}.
     * <p>
     * A row naming an unregistered species is DROPPED with a warning rather than kept:
     * the spawn would fail every wave, and a wave that spawns nothing aborts the whole
     * breach. Dropping it degrades to "one fewer species in the mix", which is survivable.
     */
    private static java.util.List<CombatConfig.CompositionEntry> compositionOf(
            JsonObject o, String key, java.util.List<CombatConfig.CompositionEntry> fallback) {
        if (!o.has(key) || !o.get(key).isJsonArray()) {
            return fallback;
        }
        java.util.List<CombatConfig.CompositionEntry> out = new java.util.ArrayList<>();
        for (com.google.gson.JsonElement el : o.getAsJsonArray(key)) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            if (!row.has("species")) {
                continue;
            }
            net.minecraft.resources.ResourceLocation id =
                    net.minecraft.resources.ResourceLocation.tryParse(
                            row.get("species").getAsString());
            if (id == null
                    || !com.myhd2.hd2enemies.data.TerminidSpeciesRegistry.exists(id)) {
                HD2Enemies.logger().warn(
                        "[HD2Enemies] combat config: species '{}' in {} is not registered "
                                + "- row dropped", row.get("species").getAsString(), key);
                continue;
            }
            double w = row.has("weight") ? row.get("weight").getAsDouble() : 1.0D;
            if (w <= 0.0D) {
                continue;
            }
            out.add(new CombatConfig.CompositionEntry(id, w));
        }
        return out;
    }

    private static int intOf(JsonObject o, String key, int fallback) {
        return o.has(key) ? o.get(key).getAsInt() : fallback;
    }

    private static double doubleOf(JsonObject o, String key, double fallback) {
        return o.has(key) ? o.get(key).getAsDouble() : fallback;
    }

    private static List<Integer> intListOf(JsonObject o, String key, List<Integer> fallback) {
        if (!o.has(key)) {
            return fallback;
        }
        JsonArray array = o.getAsJsonArray(key);
        List<Integer> out = new ArrayList<>(array.size());
        array.forEach(e -> out.add(e.getAsInt()));
        return out.isEmpty() ? fallback : out;
    }
}
