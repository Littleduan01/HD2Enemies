package com.myhd2.hd2physicslab;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.IntStream;

/**
 * Guard-specific local GeckoLib channels, shared by the renderer and the server mesh.
 * samples the refined animation.hive_guard.shield clip directly from
 * /assets/hd2enemies/animations/hive_guard.animation.json (settles at 0.4 s = 8 ticks),
 * adding a subtle idle breathing modulation after settling.
 */
public final class GuardBrace {
    public static final String CLIP = "animation.hive_guard.shield";
    public static final int READY_TICKS = 6;
    private static final int SETTLE = 8;
    private static final int PERIOD = 24;
    private static final int SUBSTEPS = 16;

    private GuardBrace() {}

    public static boolean stable(double visual, long start) {
        return start >= 0 && Double.isFinite(visual) && visual - start >= READY_TICKS;
    }

    /** One bounded, immutable table loaded from the packaged refined animation JSON. */
    private static final class Poses {
        static final List<Map<String, M55Pose.Channels>> TABLE = buildAll();

        private static List<Map<String, M55Pose.Channels>> buildAll() {
            String path = "/assets/hd2enemies/animations/hive_guard.animation.json";
            try (var reader = new InputStreamReader(
                    Objects.requireNonNull(GuardBrace.class.getResourceAsStream(path), path),
                    StandardCharsets.UTF_8)) {
                JsonObject anim = JsonParser.parseReader(reader).getAsJsonObject()
                        .getAsJsonObject("animations").getAsJsonObject(CLIP);
                if (anim == null) throw new IllegalStateException("Missing refined shield clip: " + CLIP);
                JsonObject bones = anim.getAsJsonObject("bones");
                Map<String, float[]> rotTracks = new HashMap<>();
                Map<String, float[]> posTracks = new HashMap<>();
                int maxIdx = SETTLE * SUBSTEPS;
                for (var entry : bones.entrySet()) {
                    String bone = entry.getKey();
                    JsonObject obj = entry.getValue().getAsJsonObject();
                    if (obj.has("rotation")) {
                        rotTracks.put(bone, bake(obj.getAsJsonObject("rotation"), maxIdx, true));
                    }
                    if (obj.has("position")) {
                        posTracks.put(bone, bake(obj.getAsJsonObject("position"), maxIdx, false));
                    }
                }
                if (rotTracks.isEmpty()) throw new IllegalStateException("Empty shield clip tracks: " + CLIP);
                return IntStream.range(0, (SETTLE + PERIOD) * SUBSTEPS)
                        .mapToObj(i -> buildFrame(i, maxIdx, rotTracks, posTracks))
                        .toList();
            } catch (java.io.IOException ex) {
                throw new IllegalStateException("Failed reading refined shield clip: " + path, ex);
            }
        }

        private static float[] bake(JsonObject track, int maxIdx, boolean rotation) {
            int n = maxIdx + 1;
            float[] out = new float[n * 3];
            var keys = track.entrySet().stream()
                    .map(e -> new Key(Double.parseDouble(e.getKey()) * 20.0 * SUBSTEPS, e.getValue().getAsJsonArray()))
                    .sorted(java.util.Comparator.comparingDouble(Key::step))
                    .toList();
            for (int i = 0; i < n; i++) {
                if (keys.isEmpty()) continue;
                int hi = 0;
                while (hi < keys.size() && keys.get(hi).step() < i) hi++;
                if (hi == 0) {
                    writeKey(out, i * 3, keys.get(0).vec(), rotation);
                } else if (hi >= keys.size()) {
                    writeKey(out, i * 3, keys.get(keys.size() - 1).vec(), rotation);
                } else {
                    Key a = keys.get(hi - 1), b = keys.get(hi);
                    double span = b.step() - a.step();
                    double f = span <= 1e-9 ? 1.0 : (i - a.step()) / span;
                    for (int axis = 0; axis < 3; axis++) {
                        double va = a.vec().get(axis).getAsDouble();
                        double vb = b.vec().get(axis).getAsDouble();
                        double v = va + (vb - va) * f;
                        out[i * 3 + axis] = convert(v, axis, rotation);
                    }
                }
            }
            return out;
        }

        private record Key(double step, JsonArray vec) {}

        private static void writeKey(float[] out, int offset, JsonArray vec, boolean rotation) {
            for (int axis = 0; axis < 3; axis++) {
                out[offset + axis] = convert(vec.get(axis).getAsDouble(), axis, rotation);
            }
        }

        private static float convert(double raw, int axis, boolean rotation) {
            if (!Double.isFinite(raw)) throw new IllegalArgumentException("Non-finite shield key");
            // Match GeckoLib 4.9.2 / ServerPose: rotations (-x, -y, +z) rad; positions raw model px.
            return rotation ? (float) Math.toRadians(axis == 2 ? raw : -raw) : (float) raw;
        }

        private static Map<String, M55Pose.Channels> buildFrame(
                int i, int maxIdx, Map<String, float[]> rotTracks, Map<String, float[]> posTracks) {
            int idx = Math.min(i, maxIdx);
            double breath = i < maxIdx ? 0.0 : Math.sin(((double) (i - maxIdx) / SUBSTEPS) * (2.0 * Math.PI / PERIOD));
            var p = new HashMap<String, M55Pose.Channels>();
            var allBones = new java.util.LinkedHashSet<String>(rotTracks.keySet());
            allBones.addAll(posTracks.keySet());
            for (String bone : allBones) {
                float[] r = rotTracks.get(bone);
                float[] t = posTracks.get(bone);
                float rx = r == null ? 0f : r[idx * 3];
                float ry = r == null ? 0f : r[idx * 3 + 1];
                float rz = r == null ? 0f : r[idx * 3 + 2];
                float px = t == null ? 0f : t[idx * 3];
                float py = t == null ? 0f : t[idx * 3 + 1];
                float pz = t == null ? 0f : t[idx * 3 + 2];
                if (breath != 0.0) {
                    if ("neck".equals(bone)) rx += (float) Math.toRadians(0.55 * breath);
                    else if ("spine_lower_2".equals(bone)) rx += (float) Math.toRadians(-0.90 * breath);
                    else if (bone.endsWith("claw_3")) ry += (float) Math.toRadians(0.5 * breath * (bone.startsWith("l_") ? 1 : -1));
                }
                p.put(bone, new M55Pose.Channels(rx, ry, rz, px, py, pz));
            }
            return Map.copyOf(p);
        }
    }

    public static Map<String, M55Pose.Channels> sample(double age) {
        if (!Double.isFinite(age) || age < 0) throw new IllegalArgumentException("invalid shield age");
        double t = age < SETTLE ? age : SETTLE + (age - SETTLE) % PERIOD;
        return Poses.TABLE.get(Math.min((int) (t * SUBSTEPS), Poses.TABLE.size() - 1));
    }
}
