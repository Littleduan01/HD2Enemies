package com.myhd2.hd2physicslab;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The 120 Hz source is immutable. Load once during mod construction, never on an entity tick. */
public final class ReactionClips {
    public static final List<String> SPECIES = List.of("warrior", "hive_guard", "behemoth_charger", "bile_titan");
    private static final Map<String, Clip> LIBRARY = new HashMap<>();
    private record Track(float[] rot, float[] pos) {}
    private record Clip(int ticks, Map<String, Track> tracks) {}
    private ReactionClips() {}

    public static void load() {
        if (!LIBRARY.isEmpty()) return;
        for (String species : SPECIES) {
            String path = "/hd2physicslab/reactions/" + species + ".reactions.animation.json";
            try (var reader = new InputStreamReader(java.util.Objects.requireNonNull(
                    ReactionClips.class.getResourceAsStream(path)), StandardCharsets.UTF_8)) {
                var table = JsonParser.parseReader(reader).getAsJsonObject().getAsJsonObject("animations");
                if (table.size() != 9) throw new IllegalArgumentException(path);
                for (var entry : table.entrySet()) {
                    String key = entry.getKey();
                    var clip = entry.getValue().getAsJsonObject();
                    int ticks = Math.round(20 * clip.get("animation_length").getAsFloat());
                    Map<String, Track> tracks = new HashMap<>();
                    for (var bone : clip.getAsJsonObject("bones").entrySet()) {
                        var raw = bone.getValue().getAsJsonObject();
                        tracks.put(bone.getKey(), new Track(read(raw.getAsJsonObject("rotation"), ticks, true),
                                read(raw.getAsJsonObject("position"), ticks, false)));
                    }
                    if (!key.startsWith("animation." + species + ".") || ticks != duration(key)
                            || tracks.isEmpty()) throw new IllegalArgumentException(key);
                    LIBRARY.put(key, new Clip(ticks, Map.copyOf(tracks)));
                }
            } catch (java.io.IOException ex) {
                throw new IllegalStateException(path, ex);
            }
        }
    }

    private static float[] read(JsonObject json, int ticks, boolean rotation) {
        if (json == null) return null;
        int end = ticks * 6;
        float[] values = new float[(end + 1) * 3];
        int last = -1;
        for (var key : json.entrySet()) {
            double frame = Double.parseDouble(key.getKey()) * 120;
            int n = (int) Math.round(frame);
            if (n <= last || n > end || Math.abs(n - frame) > .001)
                throw new IllegalArgumentException("off-grid reaction key " + key.getKey());
            for (int axis = 0; axis < 3; axis++) {
                float v = key.getValue().getAsJsonArray().get(axis).getAsFloat();
                if (!Float.isFinite(v)) throw new IllegalArgumentException("nonfinite key");
                v = rotation ? (float) Math.toRadians(axis == 2 ? v : -v) : v;
                values[n * 3 + axis] = v;
                float prev = last < 0 ? v : values[last * 3 + axis];
                for (int j = last + 1; j < n; j++)
                    values[j * 3 + axis] = prev + (v - prev) * (j - last) / (n - last);
            }
            last = n;
        }
        if (last < 0) throw new IllegalArgumentException("empty reaction channel");
        for (int i = last + 1; i <= end; i++) System.arraycopy(values, last * 3, values, i * 3, 3);
        return values;
    }

    public static int duration(String key) {
        return key.endsWith("breach_emerge") ? 40 : key.contains(".blast_") ? 16 : 12;
    }

    public static int loadedCount() { return LIBRARY.size(); }

    private static float sample(float[] data, int i, int axis, float f) {
        if (data == null) return 0;
        int at = i * 3 + axis;
        return data[at] + f * (data[at + 3] - data[at]);
    }

    public static Map<String, M55Pose.Channels> sample(String key, double age) {
        Clip clip = LIBRARY.get(key);
        if (clip == null || !Double.isFinite(age)) return Map.of();
        var result = new HashMap<String, M55Pose.Channels>();
        double frame = Math.clamp(age, 0, clip.ticks) * 6;
        int i = Math.min(clip.ticks * 6 - 1, (int) frame);
        float f = (float) (frame - i);
        clip.tracks.forEach((name, track) -> result.put(name, new M55Pose.Channels(
                sample(track.rot, i, 0, f), sample(track.rot, i, 1, f), sample(track.rot, i, 2, f),
                sample(track.pos, i, 0, f), sample(track.pos, i, 1, f), sample(track.pos, i, 2, f))));
        return result;
    }
}
