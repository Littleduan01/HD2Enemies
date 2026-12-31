package com.myhd2.hd2enemies.data;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.myhd2.hd2enemies.combat.CarapaceState;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.function.ToLongFunction;

/**
 * Immutable visibility program shared by GeckoLib and the exact server mesh. The
 * generated model owns the states file, the active balance definition owns bit indices.
 * Prerequisites are folded into trigger masks at definition load, never on the hot path.
 */
public final class SwarmVisuals {
    public static final SwarmVisuals LEGACY = new SwarmVisuals(Map.of(), 0);
    private record Rule(long hide, long show, boolean defaultVisible) {}
    private final Map<String, Rule> rules;
    private final java.util.concurrent.ConcurrentHashMap<String, Rule> resolvedCache =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final long sides;

    private SwarmVisuals(Map<String, Rule> rules, long sides) {
        this.rules = Map.copyOf(rules);
        this.sides = sides;
        this.resolvedCache.putAll(this.rules);
    }

    private static final class Catalog {
        private static final Map<String, JsonObject> FILES = readPackaged();
        private static Map<String, JsonObject> readPackaged() {
            Map<String, JsonObject> result = new HashMap<>();
            for (String species : new String[]{"warrior", "hive_guard", "behemoth_charger", "bile_titan"}) {
                String path = "/data/hd2enemies/visual/" + species + ".json";
                try (InputStream stream = SwarmVisuals.class.getResourceAsStream(path)) {
                    // Old art and unpromoted builds have no states resource.
                    if (stream == null) continue;
                    var reader = new InputStreamReader(stream, StandardCharsets.UTF_8);
                    result.put(species, JsonParser.parseReader(reader).getAsJsonObject());
                } catch (IOException error) {
                    throw new IllegalStateException("Cannot read " + path, error);
                }
            }
            return Map.copyOf(result);
        }
    }

    static SwarmVisuals packaged(String species, ToLongFunction<String> bit, long occupied) {
        JsonObject source = Catalog.FILES.get(species);
        return source == null ? LEGACY : compile(source, species, bit, occupied);
    }

    public static SwarmVisuals compile(JsonObject source, String species, ToLongFunction<String> bit, long occupied) {
        if (!species.equals(source.get("species").getAsString())) throw new IllegalArgumentException(species);
        JsonObject options = source.getAsJsonObject("parts");
        Map<String, Long> triggers = new HashMap<>();
        long sides = 0;
        for (String id : options.keySet()) {
            JsonObject option = options.getAsJsonObject(id);
            long mask = 0;
            if (option.has("tier")) {
                boolean heavy = "heavy".equals(option.get("tier").getAsString());
                for (int zone = 0; zone < CarapaceState.SLOTS; zone++) {
                    if (id.equals(CarapaceState.id(zone) + (heavy ? "_heavy" : ""))
                            && bit.applyAsLong(CarapaceState.plate(zone)) != 0) {
                        mask = CarapaceState.flag(zone, heavy);
                        sides |= mask;
                    }
                }
            } else {
                mask = bit.applyAsLong(id);
            }
            if (mask == 0) throw new IllegalArgumentException("Undefined visual state " + species + "/" + id);
            triggers.put(id, mask);
        }
        if ((sides & occupied) != 0) throw new IllegalArgumentException("Part indices overlap visual bits: " + species);

        boolean changed;
        int limit = triggers.size() + 1;
        do {
            changed = false;
            for (String id : options.keySet()) {
                for (JsonElement required : options.getAsJsonObject(id).getAsJsonArray("requires")) {
                    String name = required.getAsString();
                    Long was = triggers.get(name);
                    if (was == null) throw new IllegalArgumentException("Unknown prerequisite " + name);
                    long now = was | triggers.get(id);
                    if (was != now) {
                        triggers.put(name, now);
                        changed = true;
                    }
                }
            }
            if (--limit < 0) throw new IllegalArgumentException("Prerequisite overflow");
        } while (changed);
        Map<String, Rule> compiled = new HashMap<>();
        for (String id : options.keySet()) {
            long trigger = triggers.get(id);
            JsonObject option = options.getAsJsonObject(id);
            for (JsonElement item : option.getAsJsonArray("hideBones")) {
                String bone = item.getAsString();
                compiled.merge(bone, new Rule(trigger, 0, defaultVisible(bone)), SwarmVisuals::merge);
            }
            for (JsonElement item : option.getAsJsonArray("showBones")) {
                String bone = item.getAsString();
                compiled.merge(bone, new Rule(0, trigger, defaultVisible(bone)), SwarmVisuals::merge);
            }
        }
        return new SwarmVisuals(compiled, sides);
    }

    private static boolean defaultVisible(String name) {
        return !name.contains("__") || name.endsWith("__intact");
    }

    private static Rule merge(Rule a, Rule b) {
        return new Rule(a.hide | b.hide, a.show | b.show, a.defaultVisible);
    }

    public boolean supports(int zone) {
        return zone >= 0 && zone < CarapaceState.SLOTS && (sides & CarapaceState.flag(zone, false)) != 0;
    }

    public long poseMask(long broken, byte visibleSides) {
        return broken | (((long)visibleSides << 56) & sides);
    }

    public boolean visible(String name, long mask) {
        // Cache defaultVisible per bone name (eliminating per-frame String.contains/endsWith).
        Rule rule = resolvedCache.get(name);
        if (rule == null) {
            rule = new Rule(0L, 0L, defaultVisible(name));
            resolvedCache.put(name, rule);
        }
        if ((rule.hide & mask) != 0L) return false;
        return rule.defaultVisible || (rule.show & mask) != 0L;
    }
}
