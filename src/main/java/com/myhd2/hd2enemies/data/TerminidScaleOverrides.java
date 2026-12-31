package com.myhd2.hd2enemies.data;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.myhd2.hd2enemies.HD2Enemies;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.fml.loading.FMLPaths;

import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Per-species render-scale overrides, written in game by {@code /hd2enemy scale}.
 * <p>
 * <b>Why this is a separate file and not the existing definition overlay.</b>
 * {@code config/hd2enemies/enemies/*.json} holds <i>whole definitions</i>: the loader parses
 * a file there exactly like a packaged one and the result <b>replaces</b> the definition for
 * that species id. A file containing only {@code {"hitTransform":{"scale":1.9}}} therefore
 * produces a definition with no parts and no hit volumes - the creature renders at the right
 * size and can no longer be shot anywhere. Writing a full definition instead would mean
 * serialising one, and a serialiser that silently drops a field has the same failure mode
 * one level further out.
 * <p>
 * So size lives on its own: {@code config/hd2enemies/scale.json}, a flat
 * {@code {"hd2enemies:behemoth_charger": 1.9}} map. It cannot express anything except a
 * scale, which means it cannot break anything except a scale.
 * <p>
 * Scale is applied to the definition's {@link TerminidHitTransform}, which is the single
 * knob the renderer ({@code TerminidRenderer} multiplies the rig by it) and the hit resolver
 * (world offsets are divided by it to reach model space) already both read. Nothing else has
 * to know this file exists.
 */
public final class TerminidScaleOverrides {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /** Writable file: {@code <server>/config/hd2enemies/scale.json}. */
    public static final Path FILE = FMLPaths.CONFIGDIR.get()
            .resolve("hd2enemies").resolve("scale.json");

    private static Map<ResourceLocation, Double> overrides = Map.of();

    private TerminidScaleOverrides() {
    }

    /** Re-reads the file. Safe to call when it does not exist (that just means no overrides). */
    public static void load() {
        Map<ResourceLocation, Double> parsed = new LinkedHashMap<>();
        if (Files.isRegularFile(FILE)) {
            try (Reader reader = Files.newBufferedReader(FILE, StandardCharsets.UTF_8)) {
                JsonObject root = GSON.fromJson(reader, JsonObject.class);
                if (root != null) {
                    for (Map.Entry<String, JsonElement> e : root.entrySet()) {
                        ResourceLocation id = ResourceLocation.tryParse(e.getKey());
                        if (id == null) {
                            HD2Enemies.logger().warn(
                                    "[HD2Enemies] scale.json: '{}' is not a valid species id "
                                            + "- ignored", e.getKey());
                            continue;
                        }
                        double v = e.getValue().getAsDouble();
                        if (!(v > 0.0) || !Double.isFinite(v)) {
                            HD2Enemies.logger().warn(
                                    "[HD2Enemies] scale.json: {} has scale {} - ignored "
                                            + "(a non-positive scale would divide the hit "
                                            + "space into nonsense)", e.getKey(), v);
                            continue;
                        }
                        parsed.put(id, v);
                    }
                }
            } catch (Exception e) {
                HD2Enemies.logger().error("[HD2Enemies] failed to read {}", FILE, e);
            }
        }
        overrides = Collections.unmodifiableMap(parsed);
        if (!parsed.isEmpty()) {
            HD2Enemies.logger().info("[HD2Enemies] {} scale override(s) from {}", parsed.size(), FILE);
        }
    }

    /** The override for a species, or {@code fallback} when there is none. */
    public static double scaleFor(ResourceLocation speciesId, double fallback) {
        Double v = overrides.get(speciesId);
        return v == null ? fallback : v;
    }

    public static boolean has(ResourceLocation speciesId) {
        return overrides.containsKey(speciesId);
    }

    public static Map<ResourceLocation, Double> all() {
        return overrides;
    }

    /**
     * Sets (or, with {@code scale <= 0}, clears) one species' scale and writes the file.
     *
     * @return the value now in effect
     */
    public static double set(ResourceLocation speciesId, double scale) {
        Map<ResourceLocation, Double> next = new LinkedHashMap<>(overrides);
        if (scale <= 0.0) {
            next.remove(speciesId);
        } else {
            next.put(speciesId, scale);
        }
        write(next);
        overrides = Collections.unmodifiableMap(next);
        return overrides.getOrDefault(speciesId, -1.0);
    }

    private static void write(Map<ResourceLocation, Double> map) {
        try {
            Files.createDirectories(FILE.getParent());
            JsonObject root = new JsonObject();
            // Sorted so the file has a stable diff - an unsorted map rewrites the whole file
            // on every command and makes "what did I actually change" unanswerable.
            map.entrySet().stream()
                    .sorted(Map.Entry.comparingByKey((a, b) -> a.toString().compareTo(b.toString())))
                    .forEach(e -> root.addProperty(e.getKey().toString(), e.getValue()));
            try (Writer w = Files.newBufferedWriter(FILE, StandardCharsets.UTF_8)) {
                GSON.toJson(root, w);
                w.write(System.lineSeparator());
            }
            HD2Enemies.logger().info("[HD2Enemies] wrote {} ({} entr(ies))", FILE, map.size());
        } catch (Exception e) {
            HD2Enemies.logger().error("[HD2Enemies] failed to write {}", FILE, e);
        }
    }
}
