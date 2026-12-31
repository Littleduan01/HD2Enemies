package com.myhd2.hd2enemies.data;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.combat.composition.CompositionRegistry;
import com.myhd2.hd2enemies.combat.composition.CompositionRegistry.PreparedReload;
import com.myhd2.hd2enemies.combat.composition.SpeciesSpawnProfile;
import com.myhd2.hd2enemies.combat.composition.SpawnRole;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.world.phys.AABB;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.event.AddReloadListenerEvent;

import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Loads every Terminid species definition and caches them by species id.
 * <p>
 * Replaces the old {@code BodyPartRegistry}, which was structurally Warrior-only: it read
 * whatever files it found, but every consumer then asked for
 * {@code BodyPartRegistry.of(HD2Entities.WARRIOR.getId())}. Nothing here mentions Warrior.
 * Adding a species is adding a JSON file.
 * <p>
 * <b>Two sources, overlay wins:</b>
 * <ol>
 *   <li>{@code data/hd2enemies/enemies/*.json} shipped in the jar - the 1:1 defaults;</li>
 *   <li>{@code config/hd2enemies/enemies/*.json} on the server machine - written by the
 *       balance editor. A file here replaces the packaged definition <b>wholesale</b>,
 *       which is deliberate: field-level merging would make "why is this value not what
 *       the file says" impossible to answer.</li>
 * </ol>
 * Read once on startup / resource reload / explicit {@code /hd2enemy reload} - never on
 * the hit path.
 */
public final class TerminidDefinitionRegistry {

    private static final String DIRECTORY = "enemies";
    private static final Gson GSON = new Gson();

    /** Writable overlay directory: {@code <server>/config/hd2enemies/enemies}. */
    public static final Path CONFIG_DIR =
            FMLPaths.CONFIGDIR.get().resolve("hd2enemies").resolve(DIRECTORY);

    /** Accepted AV range. HD2 defines armour 0..10; older code assumed 0..3. */
    public static final int MIN_ARMOR = 0;
    public static final int MAX_ARMOR = 10;

    private static volatile Map<ResourceLocation, TerminidDefinition> BY_SPECIES = Map.of();
    private static volatile Map<ResourceLocation, TerminidDefinition> PACKAGED_BY_SPECIES = Map.of();

    /**
     * Each species' scale <b>as written in its JSON</b>, captured before any override.
     * <p>
     * Needed so removing a {@code config/hd2enemies/scale.json} entry restores the file's
     * own value instead of leaving the last override stuck in the live definition. Without
     * this, "clear the override" would only work after a full resource reload, and the
     * command that clears it would look like it had done nothing.
     */
    private static final Map<ResourceLocation, Double> BASE_SCALE = new HashMap<>();

    private TerminidDefinitionRegistry() {
    }

    /**
     * The reload listener, shared by both registration paths.
     * <p>
     * The server registers it through {@code AddReloadListenerEvent}; the client registers
     * the same instance through {@code RegisterClientReloadListenersEvent}, because the
     * server event does not fire on a client connected to a remote server. See
     * {@code HD2EnemiesClient#registerClientReloadListeners} for what breaks without it.
     */
    public static final ResourceManagerReloadListener RELOAD_LISTENER =
            TerminidDefinitionRegistry::apply;

    public static void onAddReloadListener(AddReloadListenerEvent event) {
        event.addListener(RELOAD_LISTENER);
    }

    // ------------------------------------------------------------------ loading

    private static void apply(ResourceManager manager) {
        Map<ResourceLocation, Double> previousBaseScales = new HashMap<>(BASE_SCALE);
        // Before parsing, so the first definition already sees its override.
        TerminidScaleOverrides.load();
        Map<ResourceLocation, TerminidDefinition> loaded = new HashMap<>();
        int packaged = 0;

        Map<ResourceLocation, Resource> files = manager.listResources(DIRECTORY,
                id -> id.getPath().endsWith(".json"));
        for (Map.Entry<ResourceLocation, Resource> entry : files.entrySet()) {
            try (Reader reader = new InputStreamReader(entry.getValue().open(),
                    StandardCharsets.UTF_8)) {
                TerminidDefinition def = parse(GSON.fromJson(reader, JsonObject.class),
                        entry.getKey().toString(), "packaged");
                if (def != null) {
                    putUnique(loaded, def);
                    packaged++;
                }
            } catch (Exception e) {
                HD2Enemies.logger().error("[HD2Enemies] failed to read species {}",
                        entry.getKey(), e);
            }
        }

        // The client's resource manager does not expose this mod's data/ directory, so the
        // loop above finds nothing there. Read the packaged files straight out of the mod's
        // own jar as well - same bytes, no dependency on the resource system's view.
        if (packaged == 0) {
            packaged = loadFromModFile(loaded);
        }

        Map<ResourceLocation, TerminidDefinition> packagedDefinitions = new HashMap<>(loaded);
        int overlay = loadOverlayInto(loaded, "overlay");
        PreparedReload composition = CompositionRegistry.prepare(manager, loaded.values());
        if (composition == null) {
            BASE_SCALE.clear();
            BASE_SCALE.putAll(previousBaseScales);
            HD2Enemies.logger().error(
                    "[HD2Enemies] keeping previous Terminid definitions because composition "
                            + "profiles could not be reloaded atomically");
            return;
        }

        PACKAGED_BY_SPECIES = Map.copyOf(packagedDefinitions);
        BY_SPECIES = Map.copyOf(loaded);
        CompositionRegistry.commit(composition);

        HD2Enemies.logger().info(
                "[HD2Enemies] loaded {} Terminid definition(s) ({} packaged, {} overlay)",
                BY_SPECIES.size(), packaged, overlay);
        BY_SPECIES.values().forEach(def -> HD2Enemies.logger().info(
                "[HD2Enemies]   {} [{}] maxHealth={} parts={} stagger={} gib={} source={}",
                def.speciesId(), def.displayName(),
                def.settings().overridesMaxHealth()
                        ? String.format("%.0f", def.settings().maxHealth()) : "attr",
                def.partCount(), def.settings().staggerThreshold(),
                def.settings().gibEnabled()
                        ? String.format("%.1fx", def.settings().gibOverkillFactor()) : "off",
                def.source()));
    }

    /**
     * Reads {@code data/<modid>/enemies/*.json} directly out of this mod's own file.
     * <p>
     * <b>Why this exists.</b> On a client connected to a remote server, the client's resource
     * manager returns nothing for this path - the client-side reload listener runs (it logs
     * "loaded 0"), but {@code listResources("enemies", ...)} is empty. The renderer then has
     * no definition and degrades to default render scale and no limb hiding, which shows up
     * as "the creature is the wrong size and its legs never come off".
     * <p>
     * Reading the mod's own packaged file sidesteps the question entirely: it is the same
     * content, available on both sides, with no network sync and no dependence on how the
     * resource system exposes {@code data/}. Only used when the resource manager yielded
     * nothing, so a normal server load path is unchanged.
     *
     * @return how many definitions were read
     */
    private static int loadFromModFile(Map<ResourceLocation, TerminidDefinition> into) {
        int count = 0;
        try {
            var modFileInfo = net.neoforged.fml.ModList.get().getModFileById(HD2Enemies.MOD_ID);
            if (modFileInfo == null) {
                return 0;
            }
            Path root = modFileInfo.getFile().getFilePath();
            String prefix = "data/" + HD2Enemies.MOD_ID + "/" + DIRECTORY + "/";

            if (Files.isDirectory(root)) {
                // Development environment: the "mod file" is an exploded directory.
                Path dir = root.resolve(prefix);
                if (!Files.isDirectory(dir)) {
                    return 0;
                }
                try (Stream<Path> entries = Files.list(dir)) {
                    for (Path file : entries.filter(p -> p.getFileName().toString()
                            .endsWith(".json")).toList()) {
                        try (Reader reader = Files.newBufferedReader(file,
                                StandardCharsets.UTF_8)) {
                            TerminidDefinition def = parse(
                                    GSON.fromJson(reader, JsonObject.class),
                                    file.toString(), "packaged");
                            if (def != null) {
                                putUnique(into, def);
                                count++;
                            }
                        }
                    }
                }
                return count;
            }

            try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(root.toFile())) {
                var entries = zip.entries();
                while (entries.hasMoreElements()) {
                    var entry = entries.nextElement();
                    String name = entry.getName();
                    if (!name.startsWith(prefix) || !name.endsWith(".json")) {
                        continue;
                    }
                    try (Reader reader = new InputStreamReader(zip.getInputStream(entry),
                            StandardCharsets.UTF_8)) {
                        TerminidDefinition def = parse(
                                GSON.fromJson(reader, JsonObject.class), name, "packaged");
                        if (def != null) {
                            putUnique(into, def);
                            count++;
                        }
                    }
                }
            }
        } catch (Throwable t) {
            HD2Enemies.logger().error(
                    "[HD2Enemies] failed to read packaged species definitions from the mod "
                            + "file - the renderer will fall back to default scale and no "
                            + "limb hiding", t);
        }
        return count;
    }

    private static void putUnique(Map<ResourceLocation, TerminidDefinition> into,
                                  TerminidDefinition def) {
        TerminidDefinition previous = into.put(def.speciesId(), def);
        if (previous != null) {
            HD2Enemies.logger().warn(
                    "[HD2Enemies] duplicate speciesId {} - the later definition wins "
                            + "(check for two JSON files declaring the same species)",
                    def.speciesId());
        }
    }

    /**
     * Reads {@code config/hd2enemies/enemies/*.json} into the target map.
     *
     * @return how many files were applied
     */
    public static int loadOverlayInto(Map<ResourceLocation, TerminidDefinition> into,
                                      String sourceLabel) {
        if (!Files.isDirectory(CONFIG_DIR)) {
            return 0;
        }
        int count = 0;
        try (Stream<Path> paths = Files.list(CONFIG_DIR)) {
            List<Path> sorted = paths
                    .filter(p -> p.getFileName().toString().endsWith(".json"))
                    .sorted()
                    .toList();
            for (Path path : sorted) {
                try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                    JsonObject root = GSON.fromJson(reader, JsonObject.class);
                    String rawId = root == null ? null : root.has("speciesId")
                            ? root.get("speciesId").getAsString()
                            : root.has("entity") ? root.get("entity").getAsString() : null;
                    ResourceLocation parsedId = rawId == null
                            ? null : ResourceLocation.tryParse(rawId);
                    TerminidDefinition existing = parsedId == null ? null : into.get(parsedId);
                    SpeciesSpawnProfile fallback = existing == null
                            ? null : existing.spawnProfile();
                    TerminidDefinition def = parse(root, path.toString(), sourceLabel, fallback);
                    if (def != null) {
                        putUnique(into, def);
                        count++;
                    }
                } catch (Exception e) {
                    HD2Enemies.logger().error("[HD2Enemies] failed to read override {}", path, e);
                }
            }
        } catch (Exception e) {
            HD2Enemies.logger().error("[HD2Enemies] failed to list {}", CONFIG_DIR, e);
        }
        return count;
    }

    /**
     * Re-reads the writable overlay on top of the cached definitions.
     * <p>
     * Used by {@code /hd2enemy reload}. Existing entities keep the part HP and missing
     * limbs they already have - the definition supplies armour, durability, toMain and hit
     * volumes, which the next hit reads straight from the new object. Max health is applied
     * when an entity first builds its state, so an already-spawned creature keeps the pool
     * it spawned with; that is a known limitation, not an oversight.
     */
    public static int reloadOverlay() {
        Map<ResourceLocation, Double> previousBaseScales = new HashMap<>(BASE_SCALE);
        Map<ResourceLocation, TerminidDefinition> merged = new HashMap<>(PACKAGED_BY_SPECIES);
        if (merged.isEmpty()) {
            merged.putAll(BY_SPECIES);
        }
        int n = loadOverlayInto(merged, "overlay");
        PreparedReload composition = CompositionRegistry.prepareOverlay(merged.values());
        if (composition == null) {
            BASE_SCALE.clear();
            BASE_SCALE.putAll(previousBaseScales);
            return -1;
        }
        BY_SPECIES = Map.copyOf(merged);
        CompositionRegistry.commit(composition);
        HD2Enemies.logger().info("[HD2Enemies] overlay reload: {} definition(s)", n);
        return n;
    }

    /**
     * Re-reads {@code config/hd2enemies/scale.json} and re-applies it to the cached
     * definitions. Used by {@code /hd2enemy scale} so a size change lands on live entities
     * without a resource reload - which is the entire point of a tuning command.
     * <p>
     * This can work off the cached definitions (rather than re-parsing the JSONs) because
     * {@link #BASE_SCALE} remembers what each file actually said. Re-parsing would need the
     * {@code ResourceManager} for packaged files, and would also re-run the whole part/volume
     * pipeline for a change that only touches one number.
     *
     * @return how many definitions changed
     */
    public static int reloadScales() {
        TerminidScaleOverrides.load();
        int changed = 0;
        Map<ResourceLocation, TerminidDefinition> updated = new HashMap<>(BY_SPECIES);
        for (Map.Entry<ResourceLocation, TerminidDefinition> e : updated.entrySet()) {
            TerminidDefinition cur = e.getValue();
            double base = BASE_SCALE.getOrDefault(e.getKey(), cur.hitTransform().scale());
            double want = TerminidScaleOverrides.scaleFor(e.getKey(), base);
            if (want != cur.hitTransform().scale()) {
                e.setValue(cur.withScale(want));
                changed++;
            }
        }
        BY_SPECIES = Map.copyOf(updated);
        HD2Enemies.logger().info("[HD2Enemies] scale reload: {} definition(s) changed", changed);
        return changed;
    }

    /** The scale a species' own JSON declares, before any override. */
    public static double baseScaleOf(ResourceLocation speciesId) {
        return BASE_SCALE.getOrDefault(speciesId, -1.0);
    }

    // ------------------------------------------------------------------ parsing

    /**
     * Parses one species JSON.
     *
     * @return the definition, or null when the file is not a usable species
     */
    static TerminidDefinition parse(JsonObject root, String fileId, String source) {
        return parse(root, fileId, source, null);
    }

    private static TerminidDefinition parse(JsonObject root, String fileId, String source,
                                            SpeciesSpawnProfile fallbackSpawnProfile) {
        if (root == null) {
            return null;
        }
        // "speciesId" is the 0005E name; "entity" is the pre-refactor name, still accepted so
        // an older JSON keeps loading instead of silently vanishing from the registry.
        String rawId = root.has("speciesId") ? root.get("speciesId").getAsString()
                : root.has("entity") ? root.get("entity").getAsString() : null;
        if (rawId == null || !root.has("parts")) {
            return null;
        }
        ResourceLocation speciesId = ResourceLocation.parse(rawId);

        List<String> warnings = new ArrayList<>();
        SpeciesSpawnProfile spawnProfile = parseSpawnProfile(root, speciesId,
                fallbackSpawnProfile, warnings);
        TerminidSettings settings = parseSettings(root.has("global")
                ? root.getAsJsonObject("global") : new JsonObject(), warnings);
        TerminidHitTransform transform = parseTransform(root.has("hitTransform")
                ? root.getAsJsonObject("hitTransform") : new JsonObject(), warnings);

        JsonObject partsJson = root.getAsJsonObject("parts");
        JsonObject volumes = root.has("hitVolumes")
                ? root.getAsJsonObject("hitVolumes") : new JsonObject();
        // Optional: the boxes that describe the crawl/crawl_front collapse pose. Baked by
        // gen_collapse_poses.py from the same pose it writes, and only present for species
        // that have a collapse. Absent means "the bind-pose boxes apply in every state".
        JsonObject crawlVolumes = root.has("hitVolumesCrawl")
                ? root.getAsJsonObject("hitVolumesCrawl") : new JsonObject();

        List<TerminidPartDefinition> parts = new ArrayList<>();
        Map<String, String> seenIds = new LinkedHashMap<>();
        int autoIndex = 0;
        for (Map.Entry<String, JsonElement> entry : partsJson.entrySet()) {
            String key = entry.getKey();
            if (key.startsWith("_")) {
                continue;
            }
            // Lowercase the key so the pre-refactor "LEG_FL" and the new "leg_fl" both work.
            String id = key.toLowerCase(java.util.Locale.ROOT);
            if (!entry.getValue().isJsonObject()) {
                warnings.add("part '" + key + "' is not an object");
                continue;
            }
            JsonObject p = entry.getValue().getAsJsonObject();
            int index = p.has("index") ? p.get("index").getAsInt() : autoIndex;
            autoIndex = Math.max(autoIndex, index) + 1;

            if (seenIds.containsKey(id)) {
                warnings.add("duplicate part id '" + id + "'");
                continue;
            }
            seenIds.put(id, id);

            parts.add(parsePart(id, index, p, volumes.has(key) ? volumes.getAsJsonObject(key)
                    : volumes.has(id) ? volumes.getAsJsonObject(id) : null,
                    crawlVolumes.has(id) ? crawlVolumes.getAsJsonObject(id) : null,
                    warnings));
        }

        if (parts.isEmpty()) {
            HD2Enemies.logger().warn("[HD2Enemies] {} declares no usable parts - ignored",
                    fileId);
            return null;
        }
        validate(speciesId, settings, parts, warnings, fileId);
        TerminidDefinition def = new TerminidDefinition(speciesId,
                root.has("displayName") ? root.get("displayName").getAsString() : null,
                settings, transform, spawnProfile, parts, source, warnings);
        // Applied here rather than at either call site so the packaged set and the overlay
        // both get it, and so a definition can never be loaded without its override. The
        // override wins over hitTransform.scale in the JSON: it is the more specific
        // instruction, and it is the one the in-game command wrote.
        double scale = TerminidScaleOverrides.scaleFor(speciesId, def.hitTransform().scale());
        BASE_SCALE.put(speciesId, def.hitTransform().scale());
        if (scale != def.hitTransform().scale()) {
            HD2Enemies.logger().info(
                    "[HD2Enemies] {}: scale {} -> {} (config/hd2enemies/scale.json)",
                    speciesId, def.hitTransform().scale(), scale);
            def = def.withScale(scale);
        }
        return def;
    }

    private static SpeciesSpawnProfile parseSpawnProfile(JsonObject root,
                                                          ResourceLocation speciesId,
                                                          SpeciesSpawnProfile fallback,
                                                          List<String> warnings) {
        String[] keys = {"spawnCost", "compositionWeight", "minDifficulty", "maxDifficulty",
                "minPerGroup", "maxPerGroup", "role"};
        boolean any = false;
        boolean all = true;
        for (String key : keys) {
            any |= root.has(key);
            all &= root.has(key);
        }
        if (!any && fallback != null) {
            warnings.add("legacy overlay has no spawn profile; packaged spawn data retained");
            return fallback;
        }
        if (!all || !root.has("tags") || !root.get("tags").isJsonArray()) {
            throw new IllegalArgumentException("spawn profile requires spawnCost, "
                    + "compositionWeight, minDifficulty, maxDifficulty, minPerGroup, "
                    + "maxPerGroup, role and tags");
        }
        Set<String> tags = new java.util.LinkedHashSet<>();
        JsonArray tagArray = root.getAsJsonArray("tags");
        if (tagArray.size() > 64) {
            throw new IllegalArgumentException("spawn profile tags exceed 64 entries");
        }
        for (JsonElement tag : tagArray) {
            if (!tag.isJsonPrimitive() || !tag.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException("spawn profile tags must be strings");
            }
            tags.add(tag.getAsString());
        }
        return new SpeciesSpawnProfile(speciesId.toString(),
                root.get("spawnCost").getAsInt(),
                root.get("compositionWeight").getAsDouble(),
                root.get("minDifficulty").getAsInt(),
                root.get("maxDifficulty").getAsInt(),
                root.get("minPerGroup").getAsInt(),
                root.get("maxPerGroup").getAsInt(),
                SpawnRole.parse(root.get("role").getAsString()), tags);
    }

    private static TerminidSettings parseSettings(JsonObject g, List<String> warnings) {
        List<TerminidSettings.MovementPenalty> penalty = new ArrayList<>();
        if (g.has("movementPenalty") && g.get("movementPenalty").isJsonArray()) {
            for (JsonElement e : g.getAsJsonArray("movementPenalty")) {
                if (!e.isJsonObject()) {
                    continue;
                }
                JsonObject row = e.getAsJsonObject();
                if (row.has("brokenAtLeast") && row.has("multiplier")) {
                    penalty.add(new TerminidSettings.MovementPenalty(
                            row.get("brokenAtLeast").getAsInt(),
                            row.get("multiplier").getAsDouble()));
                } else {
                    warnings.add("movementPenalty row needs brokenAtLeast + multiplier");
                }
            }
        }
        return new TerminidSettings(
                g.has("maxHealth") ? g.get("maxHealth").getAsFloat() : 0.0F,
                g.has("staggerThreshold") ? g.get("staggerThreshold").getAsInt()
                        : Integer.MAX_VALUE,
                g.has("gibOverkillFactor") ? g.get("gibOverkillFactor").getAsFloat() : 1.0F,
                g.has("enrageChance") ? g.get("enrageChance").getAsDouble() : 0.0D,
                g.has("enrageHealth") ? g.get("enrageHealth").getAsFloat() : 0.0F,
                g.has("enrageTicks") ? g.get("enrageTicks").getAsInt() : 0,
                // Default 1.0, not 0: a species that says nothing about calling keeps the
                // pre-0005F behaviour (any eligible member may call) instead of silently
                // becoming unable to call at all. Opting OUT is the explicit act.
                g.has("reinforcementCallerWeight")
                        ? g.get("reinforcementCallerWeight").getAsDouble() : 1.0D,
                penalty,
                parseCharge(g.has("charge") ? g.getAsJsonObject("charge") : null, warnings),
                g.has("multipart") && g.get("multipart").getAsBoolean(),
                g.has("bleedPool") ? g.get("bleedPool").getAsFloat() : 0.0F,
                g.has("bleedPerSecond") ? g.get("bleedPerSecond").getAsFloat() : 0.0F,
                g.has("overkillCap") && g.get("overkillCap").getAsBoolean());
    }

    /**
     * Parses {@code global.charge} (0005H section 49).
     * <p>
     * Absent means "this species does not charge", which is the right default for the three
     * species that shipped before the state machine existed. A malformed block is also
     * treated as absent rather than as a partially-configured charge: a charge with no
     * telegraph is not a weakened attack, it is an unfair one.
     */
    private static TerminidSettings.ChargeTuning parseCharge(JsonObject c,
                                                             List<String> warnings) {
        if (c == null) {
            return TerminidSettings.ChargeTuning.NONE;
        }
        TerminidSettings.ChargeTuning t = new TerminidSettings.ChargeTuning(
                c.has("minDistance") ? c.get("minDistance").getAsDouble() : 4.0D,
                c.has("maxDistance") ? c.get("maxDistance").getAsDouble() : 0.0D,
                c.has("prepareTicks") ? c.get("prepareTicks").getAsInt() : 20,
                c.has("maxChargeTicks") ? c.get("maxChargeTicks").getAsInt() : 0,
                c.has("recoveryTicks") ? c.get("recoveryTicks").getAsInt() : 20,
                c.has("cooldownTicks") ? c.get("cooldownTicks").getAsInt() : 100,
                c.has("speedMultiplier") ? c.get("speedMultiplier").getAsDouble() : 1.0D,
                c.has("maxYawChangePerTick") ? c.get("maxYawChangePerTick").getAsDouble() : 0.0D);
        if (!t.enabled()) {
            warnings.add("global.charge is present but incomplete (needs maxDistance > 0, "
                    + "maxChargeTicks > 0 and speedMultiplier > 1) - charging disabled");
        }
        return t;
    }

    private static TerminidHitTransform parseTransform(JsonObject t, List<String> warnings) {
        if (t.size() == 0) {
            return TerminidHitTransform.DEFAULT;
        }
        return new TerminidHitTransform(
                t.has("mirrorX") ? t.get("mirrorX").getAsDouble() : 1.0D,
                t.has("mirrorZ") ? t.get("mirrorZ").getAsDouble() : 1.0D,
                t.has("yawOffsetDeg") ? t.get("yawOffsetDeg").getAsDouble() : 0.0D,
                t.has("scale") ? t.get("scale").getAsDouble() : 1.0D);
    }

    private static TerminidPartDefinition parsePart(String id, int index, JsonObject p,
                                                    JsonObject volume, JsonObject crawlVolume,
                                                    List<String> warnings) {
        List<String> bones = new ArrayList<>();
        if (p.has("bones")) {
            p.getAsJsonArray("bones").forEach(b -> bones.add(b.getAsString()));
        }

        Set<String> tags = new java.util.LinkedHashSet<>();
        if (p.has("tags")) {
            p.getAsJsonArray("tags").forEach(t -> tags.add(t.getAsString()));
        }

        List<String> hide = new ArrayList<>();
        List<String> show = new ArrayList<>();
        if (p.has("brokenVisual")) {
            JsonObject bv = p.getAsJsonObject("brokenVisual");
            if (bv.has("hideBones")) {
                bv.getAsJsonArray("hideBones").forEach(b -> hide.add(b.getAsString()));
            }
            if (bv.has("showBones")) {
                bv.getAsJsonArray("showBones").forEach(b -> show.add(b.getAsString()));
            }
        }
        // Pre-refactor convenience: a bare "hideBones" on the part itself.
        if (p.has("hideBones")) {
            p.getAsJsonArray("hideBones").forEach(b -> hide.add(b.getAsString()));
        }

        AABB box = new AABB(0, 0, 0, 0, 0, 0);
        if (volume != null && volume.has("min") && volume.has("max")) {
            double[] min = readVec(volume.getAsJsonArray("min"));
            double[] max = readVec(volume.getAsJsonArray("max"));
            box = new AABB(min[0], min[1], min[2], max[0], max[1], max[2]);
            if (min[0] > max[0] || min[1] > max[1] || min[2] > max[2]) {
                warnings.add("part '" + id + "': hit volume min is greater than max");
            }
        }

        // Null is meaningful: the part keeps its bind-pose box in the collapse state too.
        AABB crawlBox = null;
        if (crawlVolume != null && crawlVolume.has("min") && crawlVolume.has("max")) {
            double[] min = readVec(crawlVolume.getAsJsonArray("min"));
            double[] max = readVec(crawlVolume.getAsJsonArray("max"));
            crawlBox = new AABB(min[0], min[1], min[2], max[0], max[1], max[2]);
        }

        TerminidPartDefinition.OnDestroyed onDestroyed;
        try {
            onDestroyed = p.has("onDestroyed")
                    ? TerminidPartDefinition.OnDestroyed.valueOf(
                            p.get("onDestroyed").getAsString().toUpperCase(java.util.Locale.ROOT))
                    : TerminidPartDefinition.OnDestroyed.NONE;
        } catch (IllegalArgumentException e) {
            warnings.add("part '" + id + "': unknown onDestroyed '"
                    + p.get("onDestroyed").getAsString() + "', using NONE");
            onDestroyed = TerminidPartDefinition.OnDestroyed.NONE;
        }

        return new TerminidPartDefinition(
                id, index, bones,
                p.has("armor") ? p.get("armor").getAsInt() : 0,
                p.has("partHp") ? p.get("partHp").getAsFloat() : 1.0F,
                // 共享血量组名。缺省空串 = 自己一个池子 —— 所有老 JSON 走的都是这条路径，
                // 所以这个字段是纯增量，加它之前的行为逐位不变。
                p.has("hpGroup") ? p.get("hpGroup").getAsString() : "",
                p.has("durability") ? p.get("durability").getAsFloat() : 0.0F,
                p.has("toMain") ? p.get("toMain").getAsFloat() : 0.0F,
                p.has("damageMultiplier") ? p.get("damageMultiplier").getAsFloat() : 1.0F,
                onDestroyed, tags, hide, show,
                p.has("armorPenaltyFrom") ? p.get("armorPenaltyFrom").getAsString()
                        .toLowerCase(java.util.Locale.ROOT) : null,
                box,
                crawlBox,
                p.has("overflowCap") ? p.get("overflowCap").getAsFloat() : 0.0F,
                // HD2 爆抗. Default 0 = no resistance, so the three species that
                // shipped before this existed keep their exact old behaviour.
                p.has("explosionResistance")
                        ? Mth.clamp(p.get("explosionResistance").getAsFloat(), 0.0F, 1.0F)
                        : 0.0F);
    }

    // ------------------------------------------------------------------ validation

    /**
     * Load-time sanity pass (ticket 0005E §74).
     * <p>
     * Everything here is a <b>warning</b>, never a rejection: a typo in one field should not
     * make a species vanish from the registry and take a live mission down with it. The one
     * exception is a duplicate index, which is repaired by the caller-level parse order and
     * reported loudly.
     */
    private static void validate(ResourceLocation speciesId, TerminidSettings settings,
                                 List<TerminidPartDefinition> parts, List<String> warnings,
                                 String fileId) {
        Set<Integer> indices = new java.util.HashSet<>();
        for (TerminidPartDefinition p : parts) {
            if (p.index() < 0 || p.index() >= TerminidPartDefinition.MAX_PARTS) {
                warnings.add("part '" + p.id() + "': index " + p.index()
                        + " outside 0.." + (TerminidPartDefinition.MAX_PARTS - 1));
            }
            if (!indices.add(p.index())) {
                warnings.add("part '" + p.id() + "': index " + p.index()
                        + " already used by another part");
            }
            if (p.armor() < MIN_ARMOR || p.armor() > MAX_ARMOR) {
                warnings.add("part '" + p.id() + "': AV " + p.armor()
                        + " outside " + MIN_ARMOR + ".." + MAX_ARMOR);
            }
            if (p.partHp() < 0) {
                warnings.add("part '" + p.id() + "': negative partHp");
            }
            if (p.durability() < 0.0F || p.durability() > 1.0F) {
                warnings.add("part '" + p.id() + "': durability " + p.durability()
                        + " outside 0..1");
            }
            if (p.toMain() < 0.0F) {
                warnings.add("part '" + p.id() + "': negative toMain");
            }
            if (p.bones().isEmpty() && p.hasVolume()) {
                warnings.add("part '" + p.id()
                        + "': has a hit volume but no bones, so it cannot be shown or hidden");
            }
            for (String bone : p.brokenHideBones()) {
                if (bone.isBlank() || bone.contains(" ")) {
                    warnings.add("part '" + p.id() + "': brokenVisual bone '" + bone
                            + "' does not look like a bone name");
                }
            }
        }
        if (!settings.overridesMaxHealth()) {
            warnings.add("global.maxHealth missing - the registered attribute value is used, "
                    + "which is only a safety net");
        }
        for (String w : warnings) {
            HD2Enemies.logger().warn("[HD2Enemies] {} ({}): {}", speciesId, fileId, w);
        }
    }

    private static double[] readVec(JsonArray array) {
        double[] out = new double[3];
        for (int i = 0; i < 3 && i < array.size(); i++) {
            out[i] = array.get(i).getAsDouble();
        }
        return out;
    }

    // ------------------------------------------------------------------ queries

    /** Definition for a species, or null when nothing declares it. */
    public static TerminidDefinition get(ResourceLocation speciesId) {
        return speciesId == null ? null : BY_SPECIES.get(speciesId);
    }

    /** Every loaded species, sorted by id - used by the debug commands and the editor. */
    public static List<TerminidDefinition> all() {
        List<TerminidDefinition> out = new ArrayList<>(BY_SPECIES.values());
        out.sort((a, b) -> a.speciesId().toString().compareTo(b.speciesId().toString()));
        return out;
    }

    public static int size() {
        return BY_SPECIES.size();
    }
}
