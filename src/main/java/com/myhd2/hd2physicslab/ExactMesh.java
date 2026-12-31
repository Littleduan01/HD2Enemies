package com.myhd2.hd2physicslab;
import com.myhd2.hd2enemies.data.TerminidDefinition;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.myhd2.hd2physicslab.MeshBounds.Ray;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
public final class ExactMesh {
    public record Hit(String part, String bone, double t, double x, double y, double z,
                      double graze) {
    }
    private static final class Mesh {
        String[] boneNames;
        int[] parents;
        boolean[] neverRender;
        double[][] tris;   // [bone][9 * n]
        Bvh[] bvh;         // per-bone local-space BVH; null for a bone with no geometry
        MeshBounds.Tree tree;
        long[] allBones;
        Map<String, List<ImpactSurface.Face>> surfaces;
        Map<String, Integer> boneIndex;
        Map<String, String> bonePart = new HashMap<>();
        final Map<PoseKey, Prepared> poses = new LinkedHashMap<>(128, 0.75f, true);
        boolean[] visibleBones(TerminidDefinition definition, long brokenMask) {
            return visibleBones(definition, brokenMask, null);
        }
        boolean[] visibleBones(TerminidDefinition definition, long brokenMask, String cutRoot) {
            boolean[] traversed = new boolean[boneNames.length];
            boolean[] visible = new boolean[boneNames.length];
            for (int i = 0; i < boneNames.length; i++) {
                int parent = parents[i];
                traversed[i] = (parent < 0 || traversed[parent])
                        && !boneNames[i].equals(cutRoot) && definition.rendersBone(boneNames[i], brokenMask);
                visible[i] = traversed[i] && !neverRender[i];
            }
            return visible;
        }
        String partForBone(String bone) {
            String part = bonePart.get(bone);
            int variant = bone.indexOf("__");
            return part != null ? part : variant >= 0
                    ? bonePart.getOrDefault(bone.substring(0, variant), "?") : "?";
        }
    }
    private static final class Bvh {
        private final double[] tri;
        private final int[] order;
        private final double[] triangleBoxes;
        private final double[] bounds;
        private final int[] left;
        private final int[] right;
        private final int[] start;
        private final int[] count;
        private final byte[] splitAxis;
        private int nodes;
        Bvh(double[] tri) {
            this.tri = tri;
            int n = tri.length / 9;
            this.order = new int[n];
            for (int i = 0; i < n; i++) {
                order[i] = i;
            }
            int cap = n;
            this.bounds = new double[6 * cap];
            this.left = new int[cap];
            this.right = new int[cap];
            this.start = new int[cap];
            this.count = new int[cap];
            this.splitAxis = new byte[cap];
            build(0, n);
            triangleBoxes = new double[n * 6];
            for (int t = 0; t < n; t++) {
                for (int axis = 0; axis < 3; axis++) {
                    int k = t * 9 + axis;
                    double a = tri[k], b = tri[k + 3], c = tri[k + 6];
                    triangleBoxes[6 * t + axis] = Math.min(a, Math.min(b, c));
                    triangleBoxes[6 * t + axis + 3] = Math.max(a, Math.max(b, c));
                }
            }
        }
        private double cx(int t, int a) {
            int k = t * 9;
            return (tri[k + a] + tri[k + 3 + a] + tri[k + 6 + a]) / 3.0;
        }
        private int build(int s, int e) {
            int node = nodes++;
            double[] b = bounds;
            int o = node * 6;
            b[o] = b[o + 1] = b[o + 2] = 1.0e30;
            b[o + 3] = b[o + 4] = b[o + 5] = -1.0e30;
            for (int i = s; i < e; i++) {
                int t = order[i];
                int k = t * 9;
                for (int v = 0; v < 3; v++) {
                    for (int a = 0; a < 3; a++) {
                        double x = tri[k + v * 3 + a];
                        b[o + a] = Math.min(b[o + a], x);
                        b[o + 3 + a] = Math.max(b[o + 3 + a], x);
                    }
                }
            }
            if (e - s <= 4) {
                start[node] = s;
                count[node] = e - s;
                return node;
            }
            int axis = 0;
            double bestExt = -1;
            for (int a = 0; a < 3; a++) {
                double mn = 1.0e30;
                double mx = -1.0e30;
                for (int i = s; i < e; i++) {
                    double c = cx(order[i], a);
                    mn = Math.min(mn, c);
                    mx = Math.max(mx, c);
                }
                if (mx - mn > bestExt) {
                    bestExt = mx - mn;
                    axis = a;
                }
            }
            final int ax = axis;
            for (int i = s + 1; i < e; i++) {
                int v = order[i];
                double key = cx(v, ax);
                int j = i - 1;
                while (j >= s && cx(order[j], ax) > key) {
                    order[j + 1] = order[j];
                    j--;
                }
                order[j + 1] = v;
            }
            int mid = (s + e) >>> 1;
            splitAxis[node] = (byte) axis;
            left[node] = build(s, mid);
            right[node] = build(mid, e);
            return node;
        }
        double ray(Ray ray, double limit, int[] stack) {
            double best = Double.POSITIVE_INFINITY;
            int sp = 0;
            stack[sp++] = 0;
            while (sp > 0) {
                int node = stack[--sp];
                if (!ray.intersects(bounds, node * 6, Math.min(best, limit), 0.0)) {
                    continue;
                }
                if (count[node] > 0) {
                    for (int i = start[node]; i < start[node] + count[node]; i++) {
                        int t = order[i];
                        int k = t * 9;
                        double hit = TriRay.intersect(
                                tri[k], tri[k + 1], tri[k + 2],
                                tri[k + 3], tri[k + 4], tri[k + 5],
                                tri[k + 6], tri[k + 7], tri[k + 8],
                                ray.x, ray.y, ray.z, ray.dx, ray.dy, ray.dz);
                        if (hit > 1.0e-6 && hit <= limit && hit < best) {
                            best = hit;
                        }
                    }
                } else {
                    boolean leftFirst = ray.positive(splitAxis[node]);
                    stack[sp++] = leftFirst ? right[node] : left[node];
                    stack[sp++] = leftFirst ? left[node] : right[node];
                }
            }
            return best;
        }
        boolean closest(Ray ray, Best best, int[] stack) {
            double margin = Math.sqrt(best.distSq);
            int sp = 0;
            stack[sp++] = 0;
            boolean found = false;
            while (sp > 0) {
                int node = stack[--sp];
                if (margin == 0.0 || !ray.intersects(bounds, node * 6, 1.0, margin)) {
                    continue;
                }
                if (count[node] > 0) {
                    for (int i = start[node]; i < start[node] + count[node]; i++) {
                        int t = order[i];
                        int k = t * 9;
                        if (!ray.intersects(triangleBoxes, 6 * t, 1.0, margin)) continue;
                        double[] r = best.result;
                        if (TriRay.closestSegTriSquared(
                                tri[k], tri[k + 1], tri[k + 2],
                                tri[k + 3], tri[k + 4], tri[k + 5],
                                tri[k + 6], tri[k + 7], tri[k + 8],
                                ray.x, ray.y, ray.z, ray.dx, ray.dy, ray.dz, 0.0, 1.0,
                                best.distSq, r, best.calculation)) {
                            best.distSq = r[1];
                            margin = Math.sqrt(r[1]);
                            best.t = r[0];
                            best.px = r[2];
                            best.py = r[3];
                            best.pz = r[4];
                            found = true;
                        }
                    }
                } else {
                    stack[sp++] = left[node];
                    stack[sp++] = right[node];
                }
            }
            return found;
        }
    }
    private static final Map<String, Mesh> CACHE = new HashMap<>();
    private static final Map<String, Mesh> RENDER_MESHES = new HashMap<>();
    private static final int POSES_PER_MESH = 96;
    private static double quantizeTick(double tick) {
        return Double.isFinite(tick) ? Math.rint(tick * 4.0D) * 0.25D : tick;
    }
    private record PoseKey(TerminidDefinition definition, long brokenMask, String clip, double tick) {}
    private static final class Scratch {
        final int[] treeStack = new int[64];
        final int[] triangleStack = new int[64];
        final Best best = new Best();
        long[] candidates = new long[4];
    }
    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);
    static final class Best {
        final double[] result = new double[5];
        final double[] calculation = new double[4];
        double distSq;
        double t;
        double px;
        double py;
        double pz;
    }
    private ExactMesh() {
    }
    public static synchronized void invalidateGeometry(String species) {
        CACHE.remove(species);
        RENDER_MESHES.remove(species);
        ServerPose.invalidateGeometry(species);
    }
    static void preload(String species) {
        mesh(species, "warrior".equals(species));
        if (MeshClips.supports(species)) mesh(species, true);
    }
    private static Mesh mesh(String species) {
        return mesh(species, false);
    }
    private static synchronized Mesh mesh(String species, boolean renderBones) {
        Map<String, Mesh> cache = renderBones ? RENDER_MESHES : CACHE;
        Mesh cached = cache.get(species);
        if (cached != null) {
            return cached;
        }
        Mesh mesh = new Mesh();
        JsonObject geo = ServerPose.read("/assets/hd2enemies/geo/" + species + ".geo.json");
        JsonArray bones = geo.getAsJsonArray("minecraft:geometry").get(0).getAsJsonObject()
                .getAsJsonArray("bones");
        // One owner per visible surface. Armor and exposed tissue still have separate damage pools.
        JsonObject meshIndex = ServerPose.read("/data/hd2enemies/mesh/" + species + ".json");
        if (!meshIndex.get("geometry").getAsString().equals(geo.getAsJsonArray("minecraft:geometry")
                .get(0).getAsJsonObject().getAsJsonObject("description").get("identifier").getAsString())) {
            throw new IllegalStateException("Mesh version mismatch: " + species);
        }
        JsonObject parts = meshIndex.getAsJsonObject(renderBones ? "visible" : "folded");
        if (renderBones && ImpactSurface.supported(species)) mesh.surfaces = new HashMap<>();
        Map<String, double[]> triangles = ExactMeshGeometry.decode(bones, renderBones,
                java.util.Objects.requireNonNull(parts), mesh.surfaces);
        mesh.boneNames = ServerPose.boneNames(species);
        mesh.parents = ServerPose.boneParents(species);
        mesh.neverRender = new boolean[mesh.boneNames.length];
        mesh.tris = new double[mesh.boneNames.length][];
        Map<String, Integer> rigIndex = new HashMap<>();
        for (int i = 0; i < mesh.tris.length; i++) {
            rigIndex.put(mesh.boneNames[i], i);
            mesh.tris[i] = new double[0];
        }
        if (mesh.surfaces != null) mesh.boneIndex = rigIndex;
        for (var entry : triangles.entrySet()) {
            Integer index = rigIndex.get(entry.getKey());
            if (index == null) {
                throw new IllegalArgumentException("ExactMesh " + species + ": bone missing from rig " + entry.getKey());
            }
            mesh.tris[index] = entry.getValue();
        }
        if (renderBones) {
            for (JsonElement e : bones) {
                JsonObject b = e.getAsJsonObject();
                if (b.has("neverRender")) {
                    mesh.neverRender[rigIndex.get(b.get("name").getAsString())] = b.get("neverRender").getAsBoolean();
                }
            }
        }
        mesh.bvh = new Bvh[mesh.tris.length];
        mesh.allBones = new long[(mesh.tris.length + 63) >>> 6];
        double[][] localBounds = new double[mesh.tris.length][];
        Mesh other = (renderBones ? CACHE : RENDER_MESHES).get(species);
        for (int i = 0; i < mesh.tris.length; i++) {
            if (mesh.tris[i].length > 0) {
                if (other != null && java.util.Arrays.equals(mesh.tris[i], other.tris[i])) {
                    mesh.tris[i] = other.tris[i];
                    mesh.bvh[i] = other.bvh[i];
                } else {
                    mesh.bvh[i] = new Bvh(mesh.tris[i]);
                }
                localBounds[i] = java.util.Arrays.copyOf(mesh.bvh[i].bounds, 6);
                mesh.allBones[i >>> 6] |= 1L << i;
            }
        }
        mesh.tree = new MeshBounds.Tree(localBounds);
        if (parts != null) {
            for (String pid : parts.keySet()) {
                JsonArray bs = parts.getAsJsonObject(pid).getAsJsonArray("bones");
                if (bs == null) {
                    continue;
                }
                for (JsonElement be : bs) {
                    mesh.bonePart.putIfAbsent(be.getAsString(), pid);
                }
            }
        }
        cache.put(species, mesh);
        return mesh;
    }
    public static List<String> bonesForPart(String species, String partId) {
        Mesh m = mesh(species);
        List<String> out = new ArrayList<>();
        for (int i = 0; i < m.boneNames.length; i++) {
            if (partId.equals(m.bonePart.get(m.boneNames[i]))) {
                out.add(m.boneNames[i]);
            }
        }
        return out;
    }
    public static java.util.Set<String> meshPartIds(String species) {
        return new java.util.HashSet<>(mesh(species).bonePart.values());
    }
    static Prepared ordinaryPose(TerminidDefinition definition, long mask, String clip, double phase) {
        String species = definition.speciesId().getPath();
        return preparePose(definition, mask, GuardBrace.CLIP.equals(clip)
                ? ServerPose.transformsWithOverrides(species, clip, 0, GuardBrace.sample(phase))
                : ServerPose.oneShotTransforms(species, clip, phase, null));
    }
    public static List<Vec3> sampleVertices(TerminidDefinition definition, long brokenMask,
                                            String clip, double phase, boolean visibleGeometry, int limit) {
        String species = definition.speciesId().getPath();
        Prepared prepared = visibleGeometry ? prepare(definition, brokenMask, clip, phase) : prepare(species, clip, phase);
        return sampleVertices(prepared, limit);
    }
    static List<Vec3> sampleVertices(Prepared prepared, int limit) {
        Mesh mesh = prepared.mesh;
        boolean[] visible = prepared.visible;
        double[][] transforms = prepared.transforms;
        int total = 0;
        for (int bone = 0; bone < mesh.tris.length; bone++) {
            if (visible == null || visible[bone]) {
                total += mesh.tris[bone].length / 3;
            }
        }
        int count = Math.max(0, Math.min(total, limit));
        List<Vec3> vertices = new ArrayList<>(count);
        int first = 0;
        for (int bone = 0; bone < mesh.tris.length && vertices.size() < count; bone++) {
            if (visible != null && !visible[bone]) {
                continue;
            }
            double[] tri = mesh.tris[bone];
            double[] xf = transforms[bone];
            int end = first + tri.length / 3;
            while (vertices.size() < count) {
                int index = (int) ((long) vertices.size() * total / count);
                if (index >= end) {
                    break;
                }
                int offset = (index - first) * 3;
                double x = tri[offset];
                double y = tri[offset + 1];
                double z = tri[offset + 2];
                vertices.add(new Vec3(xf[0] * x + xf[1] * y + xf[2] * z + xf[9],
                        xf[3] * x + xf[4] * y + xf[5] * z + xf[10],
                        xf[6] * x + xf[7] * y + xf[8] * z + xf[11]));
            }
            first = end;
        }
        return vertices;
    }
    public static Hit ray(String species, String clip, double tick,
                          double ox, double oy, double oz,
                          double dx, double dy, double dz) {
        return rayXf(mesh(species), null, ServerPose.transforms(species, clip, tick, null),
                ox, oy, oz, dx, dy, dz);
    }
    public static Hit rayMargin(String species, String clip, double tick, double margin,
                                double ox, double oy, double oz,
                                double dx, double dy, double dz) {
        return prepare(species, clip, tick).trace(margin, ox, oy, oz, dx, dy, dz);
    }
    public static Hit rayMargin(TerminidDefinition definition, long brokenMask,
                                String clip, double tick, double margin,
                                double ox, double oy, double oz,
                                double dx, double dy, double dz) {
        return prepare(definition, brokenMask, clip, tick).trace(margin, ox, oy, oz, dx, dy, dz);
    }
    public static Prepared prepare(String species, String clip, double tick) {
        return prepare(species, new PoseKey(null, 0L, clip, quantizeTick(tick)));
    }
    public static Prepared prepare(TerminidDefinition definition, long mask, String clip, double tick) {
        return prepare(definition.speciesId().getPath(), new PoseKey(definition, mask, clip, quantizeTick(tick)));
    }
    static Prepared preparePose(TerminidDefinition definition, long mask, double[][] transforms) {
        return preparePose(definition, mask, transforms, null);
    }
    static Prepared preparePose(TerminidDefinition definition, long mask, double[][] transforms, String cutRoot) {
        Mesh mesh = mesh(definition.speciesId().getPath(), true);
        if (transforms.length != mesh.boneNames.length) {
            throw new IllegalArgumentException("pose bone count does not match geometry");
        }
        return new Prepared(mesh, mesh.visibleBones(definition, mask, cutRoot), transforms);
    }
    private static Prepared prepare(String species, PoseKey key) {
        Mesh mesh = mesh(species, key.definition() != null);
        synchronized (mesh.poses) {
            Prepared pose = mesh.poses.get(key);
            if (pose != null) {
                return pose;
            }
            boolean[] visible = key.definition() == null ? null : mesh.visibleBones(key.definition(), key.brokenMask());
            pose = new Prepared(mesh, visible, ServerPose.transforms(species, key.clip(), key.tick(), null));
            mesh.poses.put(key, pose);
            if (mesh.poses.size() > POSES_PER_MESH) {
                mesh.poses.remove(mesh.poses.keySet().iterator().next());
            }
            return pose;
        }
    }
    public static final class Prepared {
        private final Mesh mesh;
        private final boolean[] visible;
        private final double[][] transforms;
        private final double[] bounds;
        private Prepared(Mesh mesh, boolean[] visible, double[][] transforms) {
            this.mesh = mesh;
            this.visible = visible;
            this.transforms = transforms;
            this.bounds = mesh.tree.pose(transforms);
        }
        com.myhd2.hd2enemies.combat.ImpactMarks.Contact contact(Hit hit, double dx, double dy, double dz) {
            if (mesh.surfaces == null) return null;
            Integer index = mesh.boneIndex.get(hit.bone());
            if (index == null || !visible[index]) return null;
            Ray bind = new Ray(hit.x(), hit.y(), hit.z(), dx, dy, dz).inBone(transforms[index]);
            return ImpactSurface.locate(hit.bone(), mesh.surfaces.get(hit.bone()), bind, hit.graze() > 1e-9);
        }
        /** Transform the eight corners of each visible bone's local BVH, with no triangle scan. */
        java.util.Map<String, net.minecraft.world.phys.AABB> partBoxes(double yaw, double scale, net.minecraft.world.phys.Vec3 at) {
            var boxes = new java.util.HashMap<String, net.minecraft.world.phys.AABB>();
            double c = Math.cos(yaw), s = Math.sin(yaw);
            for (int i = 0; i < mesh.bvh.length; i++) {
                if (mesh.bvh[i] == null || visible != null && !visible[i]) continue;
                String id = mesh.partForBone(mesh.boneNames[i]);
                if ("?".equals(id)) continue;
                double[] b = mesh.bvh[i].bounds, m = transforms[i];
                double x0 = Double.POSITIVE_INFINITY, y0 = x0, z0 = x0;
                double x1 = Double.NEGATIVE_INFINITY, y1 = x1, z1 = x1;
                for (int n = 0; n < 8; n++) {
                    double x = b[(n & 1) * 3], y = b[1 + ((n >> 1) & 1) * 3], z = b[2 + (n >> 2) * 3];
                    double u = m[0]*x + m[1]*y + m[2]*z + m[9];
                    double v = m[3]*x + m[4]*y + m[5]*z + m[10] + .01;
                    double w = m[6]*x + m[7]*y + m[8]*z + m[11];
                    double wx = at.x + (c*u + s*w)*scale, wy = at.y + v*scale, wz = at.z + (c*w - s*u)*scale;
                    x0 = Math.min(x0, wx); y0 = Math.min(y0, wy); z0 = Math.min(z0, wz);
                    x1 = Math.max(x1, wx); y1 = Math.max(y1, wy); z1 = Math.max(z1, wz);
                }
                boxes.merge(id, new net.minecraft.world.phys.AABB(x0, y0, z0, x1, y1, z1),
                        net.minecraft.world.phys.AABB::minmax);
            }
            return boxes;
        }
        public Hit trace(double margin, double ox, double oy, double oz, double dx, double dy, double dz) {
            return trace(margin, ox, oy, oz, dx, dy, dz, null);
        }
        Hit trace(double margin, double ox, double oy, double oz, double dx, double dy, double dz,
                  MeshTimings timing) {
            return trace(new Ray(ox, oy, oz, dx, dy, dz), margin, true, timing);
        }
        Hit traceWithoutBroadPhase(double margin, double ox, double oy, double oz, double dx, double dy, double dz) {
            return trace(new Ray(ox, oy, oz, dx, dy, dz), margin, false, null);
        }
        private Hit trace(Ray ray, double margin, boolean broadPhase, MeshTimings timing) {
            long since = timing == null ? 0L : System.nanoTime();
            if (broadPhase && (bounds.length == 0 || !ray.intersects(bounds, 0, 1.0, margin))) {
                if (timing != null) timing.candidates(since, true);
                return null;
            }
            Scratch scratch = SCRATCH.get();
            if (scratch.candidates.length < mesh.allBones.length) {
                scratch.candidates = new long[mesh.allBones.length];
            }
            long[] bones = mesh.allBones;
            if (broadPhase) {
                bones = scratch.candidates;
                mesh.tree.candidates(bounds, ray, 0.0, bones, scratch.treeStack);
                if (timing != null) timing.candidates(since, false);
            }
            Hit exact = rayXf(mesh, visible, transforms, bones, ray, 1.0, scratch.triangleStack);
            if (exact != null || margin <= 0.0) {
                return exact;
            }
            if (broadPhase) {
                if (timing != null) since = System.nanoTime();
                mesh.tree.candidates(bounds, ray, margin, bones, scratch.treeStack);
                if (timing != null) timing.candidates(since, false);
            }
            Best best = scratch.best;
            best.distSq = margin * margin;
            int bestBone = -1;
            for (int word = 0; word < mesh.allBones.length; word++) {
                for (long bits = bones[word]; bits != 0; bits &= bits - 1) {
                    int bone = (word << 6) + Long.numberOfTrailingZeros(bits);
                    if ((visible == null || visible[bone])
                            && mesh.bvh[bone].closest(ray.inBone(transforms[bone]), best, scratch.triangleStack)) {
                        bestBone = bone;
                    }
                }
            }
            if (bestBone < 0) {
                return null;
            }
            double[] xf = transforms[bestBone];
            String bone = mesh.boneNames[bestBone];
            return new Hit(mesh.partForBone(bone), bone, best.t,
                    xf[0] * best.px + xf[1] * best.py + xf[2] * best.pz + xf[9],
                    xf[3] * best.px + xf[4] * best.py + xf[5] * best.pz + xf[10],
                    xf[6] * best.px + xf[7] * best.py + xf[8] * best.pz + xf[11], Math.sqrt(best.distSq));
        }
    }
    private static Hit rayXf(Mesh m, boolean[] visible, double[][] xf,
                             double ox, double oy, double oz, double dx, double dy, double dz) {
        return rayXf(m, visible, xf, m.allBones, new Ray(ox, oy, oz, dx, dy, dz),
                Double.POSITIVE_INFINITY, SCRATCH.get().triangleStack);
    }
    private static Hit rayXf(Mesh mesh, boolean[] visible, double[][] xf,
                             long[] candidates, Ray ray, double limit, int[] stack) {
        double best = Double.POSITIVE_INFINITY;
        int bestBone = -1;
        for (int word = 0; word < mesh.allBones.length; word++) {
            for (long bits = candidates[word]; bits != 0; bits &= bits - 1) {
                int bone = (word << 6) + Long.numberOfTrailingZeros(bits);
                if (visible != null && !visible[bone]) {
                    continue;
                }
                double local = mesh.bvh[bone].ray(ray.inBone(xf[bone]), Math.min(limit, best), stack);
                if (local < best) {
                    best = local;
                    bestBone = bone;
                }
            }
        }
        if (bestBone < 0) {
            return null;
        }
        String bone = mesh.boneNames[bestBone];
        return new Hit(mesh.partForBone(bone), bone, best,
                ray.x + ray.dx * best, ray.y + ray.dy * best, ray.z + ray.dz * best, 0.0);
    }
    private static double oX(double[] t, int k) {
        return t[k];
    }
    private static double oY(double[] t, int k) {
        return t[k + 1];
    }
    private static double oZ(double[] t, int k) {
        return t[k + 2];
    }
    public static double[] bbox(String species, String clip, double tick) {
        Mesh m = mesh(species);
        double[][] xf = ServerPose.transforms(species, clip, tick, null);
        double[] b = {1e9, 1e9, 1e9, -1e9, -1e9, -1e9, 0};
        for (int bi = 0; bi < m.tris.length; bi++) {
            double[] tri = m.tris[bi];
            double[] r = xf[bi];
            for (int k = 0; k + 8 < tri.length; k += 9) {
                for (int c = 0; c < 3; c++) {
                    double x = tri[k + c * 3];
                    double y = tri[k + c * 3 + 1];
                    double z = tri[k + c * 3 + 2];
                    double wx = r[0] * x + r[1] * y + r[2] * z + r[9];
                    double wy = r[3] * x + r[4] * y + r[5] * z + r[10];
                    double wz = r[6] * x + r[7] * y + r[8] * z + r[11];
                    b[0] = Math.min(b[0], wx);
                    b[1] = Math.min(b[1], wy);
                    b[2] = Math.min(b[2], wz);
                    b[3] = Math.max(b[3], wx);
                    b[4] = Math.max(b[4], wy);
                    b[5] = Math.max(b[5], wz);
                }
                b[6]++;
            }
        }
        return b;
    }
}
