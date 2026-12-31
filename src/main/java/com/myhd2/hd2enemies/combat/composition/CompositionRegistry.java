package com.myhd2.hd2enemies.combat.composition;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.data.TerminidDefinition;
import com.myhd2.hd2enemies.data.TerminidSpeciesRegistry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.neoforged.fml.loading.FMLPaths;

import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * Immutable composition settings are published as one snapshot. Species spawn data is read
 * from the same Terminid definitions used by the entity registry; difficulty and encounter
 * profiles have an independent JSON document and reload with that registry's lifecycle.
 */
public final class CompositionRegistry {
    private static final String DIRECTORY = "composition";
    private static final int MAX_PROFILE_FILES = 16;
    private static final int MAX_DOCUMENT_CHARS = 262_144;
    private static final Gson GSON = new Gson();
    private static final Path CONFIG_DIR = FMLPaths.CONFIGDIR.get()
            .resolve("hd2enemies").resolve(DIRECTORY);

    private static final CompositionSnapshotStore STORE = new CompositionSnapshotStore();
    private static volatile Map<String, String> PACKAGED_DOCUMENTS = Map.of();

    private CompositionRegistry() {
    }

    public static CompositionSnapshot current() {
        return STORE.current();
    }

    /** Prepare a complete data-pack + config-overlay snapshot without publishing any part. */
    public static PreparedReload prepare(ResourceManager manager,
                                         Collection<TerminidDefinition> definitions) {
        try {
            Map<String, String> packaged = loadPackagedDocuments(manager);
            if (packaged.isEmpty()) {
                throw new IllegalArgumentException("no packaged composition profile JSON found");
            }
            Map<String, String> merged = new TreeMap<>(packaged);
            int overlayCount = applyOverlays(merged);
            CompositionSnapshot snapshot = parseAndValidate(merged, definitions);
            return new PreparedReload(Map.copyOf(packaged), snapshot, overlayCount);
        } catch (Exception e) {
            HD2Enemies.logger().error(
                    "[HD2Enemies] composition reload rejected; keeping previous valid snapshot", e);
            return null;
        }
    }

    /** Prepare a config-only reload against the last successful packaged profile documents. */
    public static PreparedReload prepareOverlay(
            Collection<TerminidDefinition> definitions) {
        try {
            Map<String, String> packaged = PACKAGED_DOCUMENTS;
            if (packaged.isEmpty()) {
                throw new IllegalStateException("packaged composition profiles are not loaded yet");
            }
            Map<String, String> merged = new TreeMap<>(packaged);
            int overlayCount = applyOverlays(merged);
            CompositionSnapshot snapshot = parseAndValidate(merged, definitions);
            return new PreparedReload(packaged, snapshot, overlayCount);
        } catch (Exception e) {
            HD2Enemies.logger().error(
                    "[HD2Enemies] composition overlay rejected; keeping previous valid snapshot", e);
            return null;
        }
    }

    /** Atomically publish a fully validated snapshot after the definition set is ready. */
    public static void commit(PreparedReload reload) {
        if (reload == null) {
            throw new IllegalArgumentException("reload candidate is required");
        }
        if (!STORE.reload(reload::snapshot)) {
            HD2Enemies.logger().error(
                    "[HD2Enemies] composition snapshot publication failed; previous snapshot retained");
            return;
        }
        PACKAGED_DOCUMENTS = reload.packagedDocuments();
        HD2Enemies.logger().info(
                "[HD2Enemies] composition snapshot loaded: {} species, {} difficulty profiles, "
                        + "{} encounter profiles ({} overlay document(s))",
                reload.snapshot().speciesById().size(),
                reload.snapshot().difficultiesById().size(),
                reload.snapshot().encountersById().size(), reload.overlayDocuments());
    }

    private static Map<String, String> loadPackagedDocuments(ResourceManager manager)
            throws Exception {
        Map<String, String> documents = new TreeMap<>();
        Map<ResourceLocation, Resource> resources = manager.listResources(DIRECTORY,
                id -> id.getPath().endsWith(".json"));
        for (Map.Entry<ResourceLocation, Resource> entry : resources.entrySet()) {
            ResourceLocation id = entry.getKey();
            if (!HD2Enemies.MOD_ID.equals(id.getNamespace())) {
                continue;
            }
            String name = fileName(id.getPath());
            try (Reader reader = new InputStreamReader(entry.getValue().open(),
                    StandardCharsets.UTF_8)) {
                putUnique(documents, name, readLimited(reader));
            }
        }
        if (documents.isEmpty()) {
            loadPackagedDocumentsFromModFile(documents);
        }
        return documents;
    }

    private static void loadPackagedDocumentsFromModFile(Map<String, String> into)
            throws Exception {
        var modFileInfo = net.neoforged.fml.ModList.get().getModFileById(HD2Enemies.MOD_ID);
        if (modFileInfo == null) {
            return;
        }
        Path root = modFileInfo.getFile().getFilePath();
        String prefix = "data/" + HD2Enemies.MOD_ID + "/" + DIRECTORY + "/";
        if (Files.isDirectory(root)) {
            Path directory = root.resolve(prefix);
            if (!Files.isDirectory(directory)) {
                return;
            }
            try (Stream<Path> files = Files.list(directory)) {
                for (Path file : files.filter(p -> p.getFileName().toString().endsWith(".json"))
                        .sorted().toList()) {
                    try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                        putUnique(into, file.getFileName().toString(), readLimited(reader));
                    }
                }
            }
            return;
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
                    putUnique(into, name.substring(prefix.length()), readLimited(reader));
                }
            }
        }
    }

    private static int applyOverlays(Map<String, String> into) throws Exception {
        if (!Files.isDirectory(CONFIG_DIR)) {
            return 0;
        }
        try (Stream<Path> paths = Files.list(CONFIG_DIR)) {
            List<Path> files = paths.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".json"))
                    .sorted().toList();
            if (files.size() > MAX_PROFILE_FILES) {
                throw new IllegalArgumentException("too many composition overlay files");
            }
            for (Path file : files) {
                try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                    into.put(file.getFileName().toString(), readLimited(reader));
                }
            }
            return files.size();
        }
    }

    private static CompositionSnapshot parseAndValidate(Map<String, String> documents,
                                                        Collection<TerminidDefinition> definitions) {
        List<SpeciesSpawnProfile> species = new ArrayList<>();
        if (definitions != null) {
            for (TerminidDefinition definition : definitions) {
                if (definition != null && definition.spawnProfile() != null) {
                    species.add(definition.spawnProfile());
                }
            }
        }
        List<DifficultyProfile> difficulties = new ArrayList<>();
        List<EncounterProfile> encounters = new ArrayList<>();
        int documentCount = 0;
        for (Map.Entry<String, String> entry : documents.entrySet()) {
            if (++documentCount > MAX_PROFILE_FILES) {
                throw new IllegalArgumentException("too many composition profile documents");
            }
            JsonObject root = GSON.fromJson(entry.getValue(), JsonObject.class);
            if (root == null) {
                throw new JsonParseException("empty profile document " + entry.getKey());
            }
            readDifficulties(root, difficulties, entry.getKey());
            readEncounters(root, encounters, entry.getKey());
        }
        CompositionSnapshot snapshot = CompositionSnapshotValidator.validateAndCreate(
                species, difficulties, encounters);
        for (ResourceLocation id : TerminidSpeciesRegistry.speciesIds()) {
            if (snapshot.species(id.toString()) == null) {
                throw new IllegalArgumentException("missing spawn profile for registered species "
                        + id);
            }
        }
        return snapshot;
    }

    private static void readDifficulties(JsonObject root, List<DifficultyProfile> into,
                                         String file) {
        JsonArray rows = requiredArray(root, "difficulties", file);
        if (rows.size() > 10) {
            throw new IllegalArgumentException(file + ": too many difficulty profiles");
        }
        for (JsonElement element : rows) {
            JsonObject row = object(element, "difficulty", file);
            Set<SpawnRole> allowed = new HashSet<>();
            for (String name : strings(requiredArray(row, "allowedRoles", file), file)) {
                if (!allowed.add(SpawnRole.parse(name))) {
                    throw new IllegalArgumentException(file + ": duplicate allowed role " + name);
                }
            }
            into.add(new DifficultyProfile(
                    intValue(row, "id", file), doubleValue(row, "budgetMultiplier", file),
                    intValue(row, "minBudget", file), intValue(row, "maxBudget", file),
                    intValue(row, "maxEntitiesPerGroup", file),
                    intValue(row, "maxHeavyPerGroup", file),
                    // OPTIONAL, unlike maxHeavyPerGroup. A profile written before this field
                    // existed gets 0 - "no super-heavies" - which is the safe reading, since
                    // every profile at that time also had a 0.0 SUPER_HEAVY weight.
                    intValue(row, "maxSuperHeavyPerGroup", file, 0), allowed,
                    roleWeights(requiredObject(row, "roleWeightMultipliers", file), file),
                    doubleMap(requiredObject(row, "encounterMultipliers", file), file)));
        }
    }

    private static void readEncounters(JsonObject root, List<EncounterProfile> into,
                                       String file) {
        JsonArray rows = requiredArray(root, "encounters", file);
        if (rows.size() > 128) {
            throw new IllegalArgumentException(file + ": too many encounter profiles");
        }
        for (JsonElement element : rows) {
            JsonObject row = object(element, "encounter", file);
            into.add(new EncounterProfile(
                    stringValue(row, "id", file), doubleValue(row, "budgetMultiplier", file),
                    intValue(row, "minEntities", file), intValue(row, "maxEntities", file),
                    roleWeights(requiredObject(row, "roleWeightMultipliers", file), file),
                    doubleMap(requiredObject(row, "speciesWeightMultipliers", file), file),
                    stringSet(requiredArray(row, "requiredTags", file), file),
                    stringSet(requiredArray(row, "forbiddenTags", file), file)));
        }
    }

    private static Map<SpawnRole, Double> roleWeights(JsonObject object, String file) {
        Map<SpawnRole, Double> values = new EnumMap<>(SpawnRole.class);
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            if (values.putIfAbsent(SpawnRole.parse(entry.getKey()), entry.getValue().getAsDouble())
                    != null) {
                throw new IllegalArgumentException(file + ": duplicate role multiplier");
            }
        }
        return values;
    }

    private static Map<String, Double> doubleMap(JsonObject object, String file) {
        Map<String, Double> values = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            values.put(entry.getKey(), entry.getValue().getAsDouble());
        }
        return values;
    }

    private static Set<String> stringSet(JsonArray array, String file) {
        return new HashSet<>(strings(array, file));
    }

    private static List<String> strings(JsonArray array, String file) {
        if (array.size() > 64) {
            throw new IllegalArgumentException(file + ": list exceeds 64 entries");
        }
        List<String> values = new ArrayList<>(array.size());
        for (JsonElement element : array) {
            if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException(file + ": expected string list");
            }
            values.add(element.getAsString());
        }
        return values;
    }

    private static JsonObject requiredObject(JsonObject object, String key, String file) {
        if (!object.has(key) || !object.get(key).isJsonObject()) {
            throw new IllegalArgumentException(file + ": " + key + " must be an object");
        }
        return object.getAsJsonObject(key);
    }

    private static JsonArray requiredArray(JsonObject object, String key, String file) {
        if (!object.has(key) || !object.get(key).isJsonArray()) {
            throw new IllegalArgumentException(file + ": " + key + " must be an array");
        }
        return object.getAsJsonArray(key);
    }

    private static JsonObject object(JsonElement element, String label, String file) {
        if (element == null || !element.isJsonObject()) {
            throw new IllegalArgumentException(file + ": " + label + " row must be an object");
        }
        return element.getAsJsonObject();
    }

    private static int intValue(JsonObject object, String key, String file) {
        if (!object.has(key) || !object.get(key).isJsonPrimitive()
                || !object.getAsJsonPrimitive(key).isNumber()) {
            throw new IllegalArgumentException(file + ": " + key + " must be an integer");
        }
        double value = object.get(key).getAsDouble();
        if (!Double.isFinite(value) || value != Math.rint(value)
                || value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(file + ": " + key + " is out of range");
        }
        return (int) value;
    }

    private static double doubleValue(JsonObject object, String key, String file) {
        if (!object.has(key) || !object.get(key).isJsonPrimitive()
                || !object.getAsJsonPrimitive(key).isNumber()) {
            throw new IllegalArgumentException(file + ": " + key + " must be numeric");
        }
        return object.get(key).getAsDouble();
    }

    /**
     * An OPTIONAL integer field, defaulting when absent.
     *
     * <p>Absent is different from present-and-wrong: a field that is there but not a number is
     * still a hard error, because that is a typo, while a field that is simply not there is an
     * older profile that predates the field.
     */
    private static int intValue(JsonObject object, String key, String file, int fallback) {
        if (!object.has(key)) {
            return fallback;
        }
        return intValue(object, key, file);
    }

    private static String stringValue(JsonObject object, String key, String file) {
        if (!object.has(key) || !object.get(key).isJsonPrimitive()
                || !object.getAsJsonPrimitive(key).isString()) {
            throw new IllegalArgumentException(file + ": " + key + " must be a string");
        }
        return object.get(key).getAsString();
    }

    private static String readLimited(Reader reader) throws Exception {
        StringBuilder out = new StringBuilder();
        char[] buffer = new char[4096];
        int read;
        while ((read = reader.read(buffer)) != -1) {
            if (out.length() + read > MAX_DOCUMENT_CHARS) {
                throw new IllegalArgumentException("composition profile document exceeds "
                        + MAX_DOCUMENT_CHARS + " characters");
            }
            out.append(buffer, 0, read);
        }
        return out.toString();
    }

    private static String fileName(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? path : path.substring(slash + 1);
    }

    private static void putUnique(Map<String, String> into, String name, String json) {
        if (into.putIfAbsent(name, json) != null) {
            throw new IllegalArgumentException("duplicate composition profile file " + name);
        }
    }

    public record PreparedReload(Map<String, String> packagedDocuments,
                                 CompositionSnapshot snapshot,
                                 int overlayDocuments) {
        public PreparedReload {
            packagedDocuments = Map.copyOf(packagedDocuments);
        }
    }
}
