package com.myhd2.hd2physicslab;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import java.io.InputStream;
import java.io.Reader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
public final class ServerPose {
    private static final int MAX_BAKED_CLIPS = 64;
    private static final long MAX_BAKED_CHANNEL_BYTES = 6L * 1024 * 1024;
    private static final Map<String, Rig> CACHE = new HashMap<>();
    private static final Map<ClipKey, Clip> CLIPS = new LinkedHashMap<>(64, 0.75f, true);
    private static long bakedChannelBytes;
    private ServerPose() {
    }
    private record Bone(String name, int parent, double px, double py, double pz) {
    }
    private enum PivotSpace {
        RAW_GEO,
        GECKOLIB_BAKED;
        double x(Bone bone) {
            return this == GECKOLIB_BAKED ? -bone.px() : bone.px();
        }
    }
    private record Channel(double[] ends, double[] durations, double[] values, double[] fixedRotation) {}
    private static final double[] IDENTITY = rotation(0.0, 0.0, 0.0, new double[9]);
    private record Clip(double lengthTicks, Channel[] rotation, Channel[] position, long channelBytes) {}
    private record ClipKey(String species, String name) {}
    private static final class Rig {
        List<Bone> bones = new ArrayList<>();
        Map<String, Integer> index = new HashMap<>();
        Map<String, Double> lengths;
        Clip bind;
    }
    static synchronized void invalidateGeometry(String species) {
        CACHE.remove(species);
        synchronized (CLIPS) {
            var iter = CLIPS.entrySet().iterator();
            while (iter.hasNext()) {
                var entry = iter.next();
                if (entry.getKey().species().equals(species)) {
                    bakedChannelBytes -= entry.getValue().channelBytes();
                    iter.remove();
                }
            }
        }
    }
    private static synchronized Rig rig(String species) {
        Rig cached = CACHE.get(species);
        if (cached != null) {
            return cached;
        }
        Rig rig = new Rig();
        JsonObject geo = read("/assets/hd2enemies/geo/" + species + ".geo.json");
        JsonArray bones = geo.getAsJsonArray("minecraft:geometry").get(0).getAsJsonObject()
                .getAsJsonArray("bones");
        Map<String, JsonObject> byName = new HashMap<>();
        for (JsonElement e : bones) {
            JsonObject b = e.getAsJsonObject();
            String name = b.get("name").getAsString();
            byName.put(name, b);
            JsonArray p = b.getAsJsonArray("pivot");
            rig.index.put(name, rig.bones.size());
            rig.bones.add(new Bone(name, -1, p.get(0).getAsDouble(),
                    p.get(1).getAsDouble(), p.get(2).getAsDouble()));
        }
        List<Bone> ordered = new ArrayList<>();
        Map<String, Boolean> done = new HashMap<>();
        for (String name : byName.keySet()) {
            addParentFirst(name, byName, rig, ordered, done);
        }
        rig.bones = ordered;
        rig.index.clear();
        for (int i = 0; i < ordered.size(); i++) {
            rig.index.put(ordered.get(i).name(), i);
        }
        rig.bind = new Clip(0.0, new Channel[ordered.size()], new Channel[ordered.size()], 0L);
        rig.lengths = AnimationClipSource.lengths(species);
        CACHE.put(species, rig);
        return rig;
    }
    private static Clip clip(Rig rig, String species, String name) {
        if ("bind".equals(name)) {
            return rig.bind;
        }
        Double length = rig.lengths.get(name);
        if (length == null) {
            return null;
        }
        ClipKey key = new ClipKey(species, name);
        synchronized (CLIPS) {
            Clip cached = CLIPS.get(key);
            if (cached != null) {
                return cached;
            }
            JsonObject asset = AnimationClipSource.readClip(species, name);
            if (asset == null) {
                throw new IllegalStateException("animation moved after indexing: " + name);
            }
            Channel[] rotation = new Channel[rig.bones.size()];
            Channel[] position = new Channel[rig.bones.size()];
            JsonObject animated = asset.getAsJsonObject("bones");
            if (animated != null) {
                for (String bone : animated.keySet()) {
                    Integer index = rig.index.get(bone);
                    if (index == null) {
                        continue;
                    }
                    JsonObject channels = animated.getAsJsonObject(bone);
                    if (channels.has("rotation")) {
                        rotation[index] = channel(channels.getAsJsonObject("rotation"), true);
                    }
                    if (channels.has("position")) {
                        position[index] = channel(channels.getAsJsonObject("position"), false);
                    }
                }
            }
            shareTimeline(rotation, position);
            long channelBytes = channelBytes(rotation) + channelBytes(position);
            Clip loaded = new Clip(length, rotation, position, channelBytes);
            if (channelBytes <= MAX_BAKED_CHANNEL_BYTES) {
                CLIPS.put(key, loaded);
                bakedChannelBytes += channelBytes;
                while (CLIPS.size() > MAX_BAKED_CLIPS || bakedChannelBytes > MAX_BAKED_CHANNEL_BYTES) {
                    Clip removed = CLIPS.remove(CLIPS.keySet().iterator().next());
                    bakedChannelBytes -= removed.channelBytes();
                }
            }
            return loaded;
        }
    }
    private static void shareTimeline(Channel[] rotations, Channel[] positions) {
        Channel first = null;
        for (Channel[] channels : new Channel[][]{rotations, positions}) {
            for (int i = 0; i < channels.length; i++) {
                Channel c = channels[i];
                if (c == null || c.ends().length <= 1) continue;
                if (first == null) {
                    first = c;
                } else if (Arrays.equals(first.ends(), c.ends())
                        && Arrays.equals(first.durations(), c.durations())) {
                    channels[i] = new Channel(first.ends(), first.durations(), c.values(), c.fixedRotation());
                }
            }
        }
    }
    private static long channelBytes(Channel[] channels) {
        long bytes = 16L + 8L * channels.length;
        for (Channel channel : channels) {
            if (channel != null) {
                bytes += 96L + 40L * channel.ends().length + (channel.fixedRotation() == null ? 0L : 96L);
            }
        }
        return bytes;
    }
    public static String[] boneNames(String species) {
        Rig rig = rig(species);
        String[] out = new String[rig.bones.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = rig.bones.get(i).name();
        }
        return out;
    }
    static int[] boneParents(String species) {
        Rig rig = rig(species);
        int[] parents = new int[rig.bones.size()];
        for (int i = 0; i < parents.length; i++) {
            parents[i] = rig.bones.get(i).parent();
        }
        return parents;
    }
    public static double clipLength(String species, String clip) {
        return rig(species).lengths.getOrDefault(clip, 0.0);
    }
    private static void addParentFirst(String name, Map<String, JsonObject> byName, Rig rig,
                                       List<Bone> out, Map<String, Boolean> done) {
        if (done.containsKey(name)) {
            return;
        }
        JsonObject b = byName.get(name);
        String parent = b.has("parent") ? b.get("parent").getAsString() : null;
        if (parent != null && byName.containsKey(parent)) {
            addParentFirst(parent, byName, rig, out, done);
        }
        done.put(name, Boolean.TRUE);
        JsonArray p = b.getAsJsonArray("pivot");
        int parentIndex = parent == null ? -1 : out.indexOf(
                out.stream().filter(x -> x.name().equals(parent)).findFirst().orElse(null));
        out.add(new Bone(name, parentIndex, p.get(0).getAsDouble(),
                p.get(1).getAsDouble(), p.get(2).getAsDouble()));
    }
    private static Channel channel(JsonObject channel, boolean rotation) {
        List<Map.Entry<Double, double[]>> keys = new ArrayList<>();
        for (Map.Entry<String, JsonElement> e : channel.entrySet()) {
            JsonArray v = e.getValue().getAsJsonArray();
            keys.add(Map.entry(Double.parseDouble(e.getKey()),
                    new double[]{v.get(0).getAsDouble(), v.get(1).getAsDouble(),
                            v.get(2).getAsDouble()}));
        }
        keys.sort(Comparator.comparingDouble(Map.Entry::getKey));
        double[] ends = new double[keys.size()];
        double[] durations = new double[keys.size()];
        double[] values = new double[keys.size() * 3];
        double prevTime = 0.0;
        double total = 0.0;
        for (int i = 0; i < keys.size(); i++) {
            Map.Entry<Double, double[]> e = keys.get(i);
            durations[i] = (e.getKey() - prevTime) * 20.0;
            total += durations[i];
            ends[i] = total;
            for (int axis = 0; axis < 3; axis++) {
                double now = e.getValue()[axis];
                values[i * 3 + axis] = rotation ? Math.toRadians(axis == 2 ? now : -now) : now;
            }
            prevTime = e.getKey();
        }
        double[] fixed = null;
        if (ends.length == 1) {
            for (int i = 0; i < 3; i++) values[i] += values[i] - values[i];
            if (rotation) fixed = rotation(values[0], values[1], values[2], new double[9]);
        }
        return new Channel(ends, durations, values, fixed);
    }
    public static JsonObject read(String resource) {
        try (InputStream in = AnimationClipSource.openResource(resource);
             Reader r = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(r).getAsJsonObject();
        } catch (Exception e) {
            throw new IllegalStateException("cannot read " + resource + ": " + e, e);
        }
    }
    private static final class Sampler {
        private double[] grid;
        private int frame;
        private int previous;
        private double amount;
        private void locate(Channel channel, double tick) {
            double[] ends = channel.ends();
            grid = ends;
            int first = 0;
            int end = ends.length;
            while (first < end) {
                int mid = (first + end) >>> 1;
                if (ends[mid] > tick) {
                    end = mid;
                } else {
                    first = mid + 1;
                }
            }
            frame = Math.min(first, ends.length - 1);
            previous = Math.max(frame - 1, 0);
            double duration = channel.durations()[frame];
            amount = first == ends.length || duration <= 0.0 ? 1.0
                    : Math.clamp((tick - (ends[frame] - duration)) / duration, 0.0, 1.0);
        }
        void sample(Channel channel, double tick, double[] out, int offset) {
            if (channel == null || channel.ends().length == 0) {
                out[offset] = out[offset + 1] = out[offset + 2] = 0.0;
                return;
            }
            double[] values = channel.values();
            if (channel.ends().length == 1) {
                out[offset] = values[0];
                out[offset + 1] = values[1];
                out[offset + 2] = values[2];
                return;
            }
            if (grid != channel.ends()) locate(channel, tick);
            for (int axis = 0; axis < 3; axis++) {
                double start = values[previous * 3 + axis];
                out[offset + axis] = start + (values[frame * 3 + axis] - start) * amount;
            }
        }
    }
    public static double[][] origins(String species, String clipName, double tick) {
        return origins(species, clipName, tick, null);
    }
    public static double[][] origins(String species, String clipName, double tick,
                                     double[][] localOut) {
        return origins(species, clipName, tick, localOut, PivotSpace.RAW_GEO);
    }
    private static double[][] origins(String species, String clipName, double tick,
                                      double[][] localOut, PivotSpace pivotSpace) {
        Rig rig = rig(species);
        double[][] r = transforms(species, clipName, tick, localOut, pivotSpace);
        double[][] origin = new double[r.length][3];
        for (int i = 0; i < r.length; i++) {
            Bone b = rig.bones.get(i);
            double pvx = pivotSpace.x(b) / 16.0;
            double pvy = b.py() / 16.0;
            double pvz = b.pz() / 16.0;
            origin[i][0] = r[i][0] * pvx + r[i][1] * pvy + r[i][2] * pvz + r[i][9];
            origin[i][1] = r[i][3] * pvx + r[i][4] * pvy + r[i][5] * pvz + r[i][10];
            origin[i][2] = r[i][6] * pvx + r[i][7] * pvy + r[i][8] * pvz + r[i][11];
        }
        return origin;
    }
    public static double[][] transforms(String species, String clipName, double tick,
                                        double[][] localOut) {
        return transforms(species, clipName, tick, localOut, PivotSpace.GECKOLIB_BAKED);
    }
    public static double[][] oneShotTransforms(String species, String clipName, double tick,
                                               double[][] localOut) {
        Rig rig = rig(species);
        Clip clip = clip(rig, species, clipName);
        if (!validStageTick(clip, tick) || clip.lengthTicks == 0.0) {
            throw new IllegalArgumentException("invalid one-shot phase " + tick + " for " + clipName);
        }
        return transforms(rig, clip, tick, localOut, PivotSpace.GECKOLIB_BAKED, Map.of());
    }
    public static double[][] layeredOneShotTransforms(String species, String baseClip, double baseTick,
                                                      String damageClip, double damageTick, double[][] localOut) {
        Rig rig = rig(species);
        Clip base = clip(rig, species, baseClip);
        Clip damage = clip(rig, species, damageClip);
        if (!validStageTick(base, baseTick) || !validStageTick(damage, damageTick) || damage.lengthTicks() == 0.0) {
            throw new IllegalArgumentException("invalid base or damage phase");
        }
        return transforms(rig, base, baseTick, localOut, PivotSpace.GECKOLIB_BAKED, Map.of(), damage, damageTick);
    }
    static double[][] transformsWithOverrides(String species, String clipName, double tick,
                                              Map<String, M55Pose.Channels> overrides) {
        Rig rig = rig(species);
        Clip clip = clip(rig, species, clipName);
        if (!validStageTick(clip, tick)) {
            throw new IllegalArgumentException("invalid base phase " + tick + " for " + clipName);
        }
        return transforms(rig, clip, tick, null, PivotSpace.GECKOLIB_BAKED, overrides);
    }
    private static boolean validStageTick(Clip clip, double tick) {
        return clip != null && Double.isFinite(clip.lengthTicks) && Double.isFinite(tick)
                && tick >= 0.0 && tick <= clip.lengthTicks;
    }
    private static double[][] transforms(String species, String clipName, double tick,
                                         double[][] localOut, PivotSpace pivotSpace) {
        Rig rig = rig(species);
        Clip clip = clip(rig, species, clipName);
        if (clip == null) {
            throw new IllegalArgumentException("no clip " + clipName + " for " + species);
        }
        double t = clip.lengthTicks <= 0.0 ? 0.0 : ((tick % clip.lengthTicks) + clip.lengthTicks)
                % clip.lengthTicks;
        return transforms(rig, clip, t, localOut, pivotSpace, Map.of());
    }
    private static double[][] transforms(Rig rig, Clip clip, double tick, double[][] localOut,
                                          PivotSpace pivotSpace, Map<String, M55Pose.Channels> overrides) {
        return transforms(rig, clip, tick, localOut, pivotSpace, overrides, null, 0.0);
    }
    private static double[][] transforms(Rig rig, Clip clip, double tick, double[][] localOut,
                                          PivotSpace pivotSpace, Map<String, M55Pose.Channels> overrides,
                                          Clip overlay, double overlayTick) {
        double[][] r = new double[rig.bones.size()][12]; // R (3x3) + T (3)
        double[] values = new double[6];
        double[] dynamicRotation = new double[9];
        Sampler base = new Sampler();
        Sampler layer = overlay == null ? null : new Sampler();
        for (int i = 0; i < rig.bones.size(); i++) {
            Bone bone = rig.bones.get(i);
            Channel overlayRotation = overlay == null ? null : overlay.rotation()[i];
            Channel overlayPosition = overlay == null ? null : overlay.position()[i];
            Channel rotation = overlayRotation == null ? clip.rotation()[i] : overlayRotation;
            if (overlayRotation == null) base.sample(rotation, tick, values, 0);
            else layer.sample(rotation, overlayTick, values, 0);
            if (overlayPosition == null) base.sample(clip.position()[i], tick, values, 3);
            else layer.sample(overlayPosition, overlayTick, values, 3);
            double rx = values[0];
            double ry = values[1];
            double rz = values[2];
            double px = values[3];
            double py = values[4];
            double pz = values[5];
            M55Pose.Channels channels = overrides.isEmpty() ? null : overrides.get(bone.name());
            if (channels != null) {
                rx = channels.rx();
                ry = channels.ry();
                rz = channels.rz();
                px = channels.px();
                py = channels.py();
                pz = channels.pz();
            }
            if (localOut != null) {
                localOut[i][0] = rx;
                localOut[i][1] = ry;
                localOut[i][2] = rz;
                localOut[i][3] = px;
                localOut[i][4] = py;
                localOut[i][5] = pz;
            }
            double[] R = channels != null ? null : rotation == null ? IDENTITY : rotation.fixedRotation();
            if (R == null) R = rotation(rx, ry, rz, dynamicRotation);
            double pvx = pivotSpace.x(bone) / 16.0;
            double pvy = bone.py() / 16.0;
            double pvz = bone.pz() / 16.0;
            double tx = pvx - (R[0] * pvx + R[1] * pvy + R[2] * pvz) - px / 16.0;
            double ty = pvy - (R[3] * pvx + R[4] * pvy + R[5] * pvz) + py / 16.0;
            double tz = pvz - (R[6] * pvx + R[7] * pvy + R[8] * pvz) + pz / 16.0;
            int parent = bone.parent();
            if (parent >= 0) {
                double[] Rp = r[parent];
                double[] Rw = r[i];
                for (int a = 0; a < 3; a++) {
                    for (int b = 0; b < 3; b++) {
                        Rw[a * 3 + b] = Rp[a * 3] * R[b] + Rp[a * 3 + 1] * R[3 + b]
                                + Rp[a * 3 + 2] * R[6 + b];
                    }
                }
                Rw[9] = Rp[0] * tx + Rp[1] * ty + Rp[2] * tz + Rp[9];
                Rw[10] = Rp[3] * tx + Rp[4] * ty + Rp[5] * tz + Rp[10];
                Rw[11] = Rp[6] * tx + Rp[7] * ty + Rp[8] * tz + Rp[11];
            } else {
                System.arraycopy(R, 0, r[i], 0, 9);
                r[i][9] = tx;
                r[i][10] = ty;
                r[i][11] = tz;
            }
        }
        return r;
    }
    private static double[] rotation(double rx, double ry, double rz, double[] R) {
        double cx = Math.cos(rx);
        double sx = Math.sin(rx);
        double cy = Math.cos(ry);
        double sy = Math.sin(ry);
        double cz = Math.cos(rz);
        double sz = Math.sin(rz);
        R[0] = cz * cy;
        R[1] = cz * sy * sx - sz * cx;
        R[2] = cz * sy * cx + sz * sx;
        R[3] = sz * cy;
        R[4] = sz * sy * sx + cz * cx;
        R[5] = sz * sy * cx - cz * sx;
        R[6] = -sy;
        R[7] = cy * sx;
        R[8] = cy * cx;
        return R;
    }
    public static double[][] worldOrigins(String species, String clip, double tick,
                                          WorldChain.Xf xf) {
        return WorldChain.apply(origins(species, clip, tick, null, PivotSpace.GECKOLIB_BAKED), xf);
    }
    public static int dumpWorld(CommandSourceStack source, String species, String clip,
                                double tick, double scale, double yawDeg,
                                double ex, double ey, double ez) {
        return dumpWorld(source, species, clip, tick, scale, yawDeg, ex, ey, ez, "");
    }
    static int dumpWorld(CommandSourceStack source, String species, String clip,
                         double tick, double scale, double yawDeg,
                         double ex, double ey, double ez, String clockMetadata) {
        try {
            WorldChain.Xf xf = new WorldChain.Xf(scale, yawDeg, ex, ey, ez);
            double[][] w = worldOrigins(species, clip, tick, xf);
            String[] names = boneNames(species);
            Path out = Path.of("world-pose-dump.tsv");
            StringBuilder sb = new StringBuilder();
            sb.append("# species=").append(species).append(" clip=").append(clip)
                    .append(" tick=").append(tick)
                    .append(String.format(Locale.ROOT,
                            " renderScale=%.9f yawDeg=%.9f pos=(%.9f,%.9f,%.9f)",
                            scale, yawDeg, ex, ey, ez)).append(clockMetadata).append('\n');
            for (int i = 0; i < w.length; i++) {
                sb.append("W ").append(names[i]).append(' ')
                        .append(String.format(Locale.ROOT, "%.6f %.6f %.6f%n",
                                w[i][0], w[i][1], w[i][2]));
            }
            Files.writeString(out, sb.toString(), StandardCharsets.UTF_8);
            source.sendSuccess(() -> Component.literal("[NetworkPhysics] worldpose " + species
                    + " / " + clip + " @" + tick + " -> " + out.toAbsolutePath()
                    + " (" + w.length + " bones)"), false);
            return 1;
        } catch (Exception e) {
            source.sendFailure(Component.literal("[NetworkPhysics] worldpose failed: " + e));
            return 0;
        }
    }
    public static int dump(CommandSourceStack source, String species, String clip, double tick) {
        try {
            Rig rig = rig(species);
            double[][] local = new double[rig.bones.size()][6];
            double[][] origins = origins(species, clip, tick, local);
            Path out = Path.of("pose-dump.tsv");
            StringBuilder sb = new StringBuilder();
            sb.append("# species=").append(species).append(" clip=").append(clip)
                    .append(" tick=").append(tick).append(" lengthTicks=")
                    .append(clipLength(species, clip)).append('\n');
            for (int i = 0; i < origins.length; i++) {
                sb.append("L ").append(rig.bones.get(i).name()).append(' ')
                        .append(String.format(Locale.ROOT,
                                "%.6f %.6f %.6f %.6f %.6f %.6f",
                                Math.toDegrees(local[i][0]), Math.toDegrees(local[i][1]),
                                Math.toDegrees(local[i][2]),
                                local[i][3], local[i][4], local[i][5])).append('\n');
                Bone b = rig.bones.get(i);
                sb.append("P ").append(b.name()).append(' ')
                        .append(String.format(Locale.ROOT, "%.6f %.6f %.6f",
                                origins[i][0], origins[i][1], origins[i][2])).append('\n');
                String parentName = b.parent() >= 0 ? rig.bones.get(b.parent()).name() : "-";
                sb.append("Pv ").append(b.name()).append(' ').append(parentName).append(' ')
                        .append(String.format(Locale.ROOT, "%.6f %.6f %.6f 1.000000 1.000000 1.000000",
                                b.px(), b.py(), b.pz())).append('\n');
            }
            Files.writeString(out, sb.toString(), StandardCharsets.UTF_8);
            source.sendSuccess(() -> Component.literal("[NetworkPhysics] pose " + species + " / "
                    + clip + " @" + tick + " -> " + out.toAbsolutePath()
                    + " (" + origins.length + " bones)"), false);
            return 1;
        } catch (Exception e) {
            source.sendFailure(Component.literal("[NetworkPhysics] pose failed: " + e));
            return 0;
        }
    }
    public static String status() {
        return "pose evaluator: GeckoLib 4.9.2 port (xyneg in loader, ZYX renderer, "
                + "/16, +z translate); B2 world chain: WorldChain.apply()";
    }
}
