package com.myhd2.hd2physicslab;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.*;

/**
 * Geometry-only importer. Coordinates are GeckoLib bind-space blocks; the normal
 * ServerPose path still owns bone pivots, parent composition and animation.
 * supports both cube models and 3-/4-vertex poly_mesh models (including
 * ImpactSurface face extraction matching GeckoMesh PolyMeshConverter vertex order).
 */
public final class ExactMeshGeometry {
    private ExactMeshGeometry() {}

    /** Raw geometry for isolated inspection without a gameplay definition. */
    public static Map<String,double[]> load(JsonArray bones, boolean renderBones) {
        return decode(bones, renderBones, null, null);
    }

    /** Runtime entry. A cube or poly_mesh model validates its part table when supplied. */
    public static Map<String,double[]> load(JsonArray bones, boolean renderBones, JsonObject parts) {
        return decode(bones, renderBones, Objects.requireNonNull(parts), null);
    }

    static Map<String,double[]> decode(JsonArray bones, boolean renderBones, JsonObject parts,
                                       Map<String,List<ImpactSurface.Face>> marks) {
        Map<String,JsonObject> raw = new LinkedHashMap<>();
        boolean cubes = false;
        boolean polys = false;
        for (JsonElement e : bones) {
            JsonObject bone = object(e, "bone");
            String name = name(bone.get("name"), "bone name");
            if (raw.putIfAbsent(name, bone) != null) throw bad(name, "duplicate bone");
            cubes |= bone.has("cubes");
            polys |= bone.has("poly_mesh");
        }
        if (cubes || polys) {
            validateHierarchy(raw);
        }

        Map<String,double[]> out = new LinkedHashMap<>();
        Map<String,List<JsonObject>> boxes = new LinkedHashMap<>();
        Set<Integer> boneKeys = new HashSet<>();
        for (var entry : raw.entrySet()) {
            String source = entry.getKey(), key = source;
            JsonObject bone = entry.getValue();
            if (!renderBones && key.endsWith("__intact")) key = key.substring(0, key.length() - "__intact".length());
            if (!renderBones && (key.contains("__") || !raw.containsKey(key))) continue;
            if ((cubes || polys) && flag(bone, "neverRender", source)) continue;
            // Preserve first-poly selection for the old offline __intact fold.
            if (bone.has("poly_mesh") && !out.containsKey(key)) {
                List<ImpactSurface.Face> polyFaces = null;
                if (marks != null && !bone.has("cubes")) {
                    if (!boneKeys.add(key.hashCode())) throw bad(key, "ambiguous impact bone");
                    polyFaces = new ArrayList<>();
                    marks.put(key, polyFaces);
                }
                out.put(key, poly(object(bone.get("poly_mesh"), source), source, polyFaces));
            }
            if (bone.has("cubes")) boxes.computeIfAbsent(key, k -> new ArrayList<>()).add(bone);
        }
        for (var entry : boxes.entrySet()) {
            String key = entry.getKey();
            Surface surface = new Surface(out.get(key));
            List<ImpactSurface.Face> faces = null;
            if (marks != null) {
                if (!boneKeys.add(key.hashCode())) throw bad(key, "ambiguous impact bone");
                faces = new ArrayList<>();
                marks.put(key, faces);
            }
            for (var b : entry.getValue()) {
                String source = b.get("name").getAsString();
                double inflate = b.has("inflate") ? number(b.get("inflate"), source) : 0;
                int i = 0;
                for (JsonElement cube : array(b.get("cubes"), source)) {
                    String label = source + ".cubes[" + (i++) + "]";
                    cube(surface, object(cube, label), inflate, label, faces, i - 1);
                }
            }
            if (surface.size > 0) out.put(key, surface.finish());
        }
        if (out.isEmpty()) throw bad("model", "no visible triangles");
        if (parts != null) checkParts(out, parts);
        return out;
    }

    private static void validateHierarchy(Map<String,JsonObject> bones) {
        Set<String> done = new HashSet<>();
        for (var entry : bones.entrySet()) {
            String name = entry.getKey();
            JsonObject bone = entry.getValue();
            if (bone.has("pivot")) vector(bone.get("pivot"), 3, name + ".pivot");
            if (bone.has("rotation")) {
                for (double r : vector(bone.get("rotation"), 3, name + ".rotation"))
                    if (r != 0) throw bad(name, "non-zero bone bind rotation is unsupported; bake it into the geometry");
            }
            Set<String> path = new HashSet<>();
            for (String cursor = name; !done.contains(cursor); ) {
                if (!path.add(cursor)) throw bad(name, "cyclic parent chain");
                JsonObject node = bones.get(cursor);
                if (node == null) throw bad(name, "missing parent " + cursor);
                if (!node.has("parent")) break;
                cursor = name(node.get("parent"), name + ".parent");
            }
            done.addAll(path);
        }
    }

    /** Controller nodes are allowed. Every mapped part must have at least one
     * effective bone, and every emitted triangle must have an owner. */
    private static void checkParts(Map<String,double[]> geometry, JsonObject parts) {
        Map<String,String> owner = new HashMap<>();
        Set<String> expected = new LinkedHashSet<>();
        for (var e : parts.entrySet()) {
            String id = e.getKey();
            JsonObject part = object(e.getValue(), id);
            if (!part.has("bones")) throw bad(id, "missing bones");
            var names = array(part.get("bones"), id);
            if (names.isEmpty()) throw bad(id, "empty bone mapping");
            expected.add(id);
            for (var b : names) {
                String key = name(b, id);
                String prior = owner.putIfAbsent(key, id);
                if (prior != null && !prior.equals(id)) throw bad(key, "ambiguous parts " + id + " and " + prior);
            }
        }
        for (String bone : geometry.keySet()) {
            String part = owner.get(bone);
            int split = bone.indexOf("__");
            if (part == null && split >= 0) part = owner.get(bone.substring(0, split));
            if (part == null) throw bad(bone, "visible geometry has no part");
            expected.remove(part);
        }
        if (!expected.isEmpty()) throw bad("model", "parts without visible triangles: " + expected);
    }

    /** Same traversal, winding, signed zero and scale as GeckoMesh PolyMeshConverter.
     * Accepts both 3-vertex triangles and 4-vertex quads. */
    private static double[] poly(JsonObject pm, String label, List<ImpactSurface.Face> marks) {
        JsonArray positions = array(pm.get("positions"), label + ".positions");
        JsonArray polys = array(pm.get("polys"), label + ".polys");
        if (positions.size() % 3 != 0 || polys.isEmpty()) throw bad(label, "invalid poly_mesh lengths");
        if (marks != null && polys.size() > 1024) throw bad(label, "impact poly index overflow: " + polys.size());
        double[] points = new double[positions.size()];
        for (int i = 0; i < points.length; i++) {
            double x = number(positions.get(i), label);
            points[i] = (i % 3 == 0 ? -x : x) / 16.0;
        }
        int triCount = 0;
        for (var polygon : polys) {
            int n = array(polygon, label).size();
            if (n != 3 && n != 4) throw bad(label, "expected 3- or 4-vertex poly_mesh face, got " + n);
            triCount += n - 2;
        }
        double[] tris = new double[Math.multiplyExact(triCount, 9)];
        int offset = 0;
        int faceId = 0;
        for (var polygon : polys) {
            var p = array(polygon, label);
            int n = p.size();
            int[] idx = new int[n];
            for (int k = 0; k < n; k++) {
                var corner = array(p.get(k), label);
                if (corner.isEmpty()) throw bad(label, "missing vertex index");
                double v = number(corner.get(0), label);
                if (v < 0 || v >= points.length / 3 || v != (int) v) throw bad(label, "invalid vertex index " + v);
                idx[k] = (int) v * 3;
            }
            // Fan triangulation matching GL_QUADS: (0,1,2) and (0,2,3) for quads.
            for (int k = 1; k < n - 1; k++) {
                System.arraycopy(points, idx[0], tris, offset, 3);
                System.arraycopy(points, idx[k], tris, offset + 3, 3);
                System.arraycopy(points, idx[k + 1], tris, offset + 6, 3);
                offset += 9;
            }
            if (marks != null) {
                // Match PolyMeshConverter's verts[3-i] = p[i < n ? i : 0].
                int i0 = idx[n == 4 ? 3 : 0];
                int i1 = idx[2];
                int i2 = idx[1];
                int i3 = idx[0];
                double[] v0 = {points[i0], points[i0 + 1], points[i0 + 2]};
                double[] v1 = {points[i1], points[i1 + 1], points[i1 + 2]};
                double[] v2 = {points[i2], points[i2 + 1], points[i2 + 2]};
                double[] v3 = n == 4 ? new double[]{points[i3], points[i3 + 1], points[i3 + 2]} : null;
                var face = ImpactSurface.polyFace(faceId, v0, v1, v2, v3);
                if (face != null) marks.add(face);
            }
            faceId++;
        }
        return tris;
    }

    // Corner bits in baked render space: +X=1, +Y=2, +Z=4.
    // GeckoLib 4.9.2 VertexSet.verticesForQuad swaps west/east and, only
    // with individual face UVs, up/down for a mirrored cube. Never negate X twice.
    private enum Face {
        WEST(6,2,0,4), EAST(3,7,5,1), NORTH(2,3,1,0),
        SOUTH(7,6,4,5), UP(6,7,3,2), DOWN(0,1,5,4);
        final int a,b,c,d;
        final String key;
        Face(int a,int b,int c,int d){
            this.a=a;this.b=b;this.c=c;this.d=d;
            key=name().toLowerCase(Locale.ROOT);
        }
        Face mirrored(){
            return switch(this){
                case WEST -> EAST; case EAST -> WEST; case UP -> DOWN; case DOWN -> UP;
                default -> this;
            };
        }
    }

    private static void cube(Surface surface, JsonObject cube, double inherited, String label,
                             List<ImpactSurface.Face> marks, int cubeIndex) {
        double[] o = vector(cube.get("origin"), 3, label + ".origin");
        double[] s = vector(cube.get("size"), 3, label + ".size");
        double[] p = cube.has("pivot") ? vector(cube.get("pivot"), 3, label + ".pivot") : new double[3];
        double[] r = cube.has("rotation") ? vector(cube.get("rotation"), 3, label + ".rotation") : new double[3];
        double f = cube.has("inflate") ? number(cube.get("inflate"), label + ".inflate") : inherited;
        boolean mirror = flag(cube, "mirror", label);
        for (int axis = 0; axis < 3; axis++) {
            if (s[axis] < 0 || s[axis] + 2 * f < 0) throw bad(label, "negative size or inverted inflate");
        }
        double cx = Math.cos(Math.toRadians(-r[0])), sx = Math.sin(Math.toRadians(-r[0]));
        double cy = Math.cos(Math.toRadians(-r[1])), sy = Math.sin(Math.toRadians(-r[1]));
        double cz = Math.cos(Math.toRadians(r[2])), sz = Math.sin(Math.toRadians(r[2]));
        Point[] v = new Point[8];
        for (int i = 0; i < 8; i++) {
            double x = -o[0] + ((i & 1) == 0 ? -s[0] - f : f) + p[0];
            double y = o[1] + ((i & 2) == 0 ? -f : s[1] + f) - p[1];
            double z = o[2] + ((i & 4) == 0 ? -f : s[2] + f) - p[2];
            double y1 = cx * y - sx * z, z1 = sx * y + cx * z;
            double x2 = cy * x + sy * z1, z2 = cy * z1 - sy * x;
            v[i] = new Point((cz * x2 - sz * y1 - p[0]) / 16, (sz * x2 + cz * y1 + p[1]) / 16, (z2 + p[2]) / 16);
        }
        JsonElement uv = cube.get("uv");
        JsonObject faces = null;
        if (uv != null && uv.isJsonArray()) vector(uv, 2, label + ".uv");
        else faces = object(uv, label + ".uv");
        boolean valid = false;
        for (Face face : Face.values()) {
            Face placed = face;
            if (faces != null) {
                JsonElement item = faces.get(face.key);
                if (item == null || item.isJsonNull()) continue;
                var details = object(item, label + "." + face.key);
                vector(details.get("uv"), 2, label + "." + face.key + ".uv");
                if (details.has("uv_size")) vector(details.get("uv_size"), 2, label + "." + face.key + ".uv_size");
                if (mirror) placed = face.mirrored();
            }
            Point a = v[placed.a], b = v[placed.b], c = v[placed.c], d = v[placed.d];
            if (surface.quad(a, b, c, d)) {
                valid = true;
                if (marks != null) {
                    int id = cubeIndex * 6 + face.ordinal();
                    if (id >= 1024) throw bad(label, "impact face index overflow");
                    marks.add(new ImpactSurface.Face(id, a.x, a.y, a.z, b.x - a.x, b.y - a.y, b.z - a.z,
                            d.x - a.x, d.y - a.y, d.z - a.z));
                }
            }
        }
        if (!valid) throw bad(label, "no non-degenerate visible face");
    }

    private record Point(double x, double y, double z) implements Comparable<Point> {
        public int compareTo(Point p) {
            int c = Double.compare(x, p.x);
            if (c == 0) c = Double.compare(y, p.y);
            return c == 0 ? Double.compare(z, p.z) : c;
        }
        Point {
            if (x == 0) x = 0;
            if (y == 0) y = 0;
            if (z == 0) z = 0;
        }
    }
    private record Triangle(Point a, Point b, Point c) {
        Triangle {
            if (a.compareTo(b) > 0) { var t = a; a = b; b = t; }
            if (b.compareTo(c) > 0) { var t = c; c = b; b = t; }
            if (a.compareTo(b) > 0) { var t = a; a = b; b = t; }
        }
    }
    private static final class Surface {
        private final Set<Triangle> triangles = new HashSet<>();
        private double[] data;
        private int size;
        Surface(double[] legacy) {
            data = legacy == null ? new double[108] : legacy;
            size = legacy == null ? 0 : legacy.length;
            for (int i = 0; i < size; i += 9) triangles.add(new Triangle(point(i), point(i + 3), point(i + 6)));
        }
        Point point(int i) { return new Point(data[i], data[i + 1], data[i + 2]); }
        boolean quad(Point a, Point b, Point c, Point d) {
            if (a.equals(b) || b.equals(c)) return false;
            if (triangles.contains(new Triangle(a, b, d)) || triangles.contains(new Triangle(b, c, d))) {
                emit(a, b, d); emit(b, c, d);
            } else {
                emit(a, b, c); emit(a, c, d);
            }
            return true;
        }
        private void emit(Point a, Point b, Point c) {
            if (!triangles.add(new Triangle(a, b, c))) return;
            if (size + 9 > data.length) data = Arrays.copyOf(data, Math.max(108, size * 2));
            put(a); put(b); put(c);
        }
        private void put(Point p) { data[size++] = p.x; data[size++] = p.y; data[size++] = p.z; }
        double[] finish() { return data.length == size ? data : Arrays.copyOf(data, size); }
    }

    private static JsonObject object(JsonElement e, String label) {
        if (e == null || !e.isJsonObject()) throw bad(label, "expected object");
        return e.getAsJsonObject();
    }
    private static JsonArray array(JsonElement e, String label) {
        if (e == null || !e.isJsonArray()) throw bad(label, "expected array");
        return e.getAsJsonArray();
    }
    private static String name(JsonElement e, String label) {
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString() || e.getAsString().isBlank())
            throw bad(label, "expected non-empty name");
        return e.getAsString();
    }
    private static boolean flag(JsonObject obj, String key, String label) {
        if (!obj.has(key)) return false;
        var value = obj.get(key);
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) throw bad(label, "expected boolean " + key);
        return value.getAsBoolean();
    }
    private static double number(JsonElement e, String label) {
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber() || !Float.isFinite(e.getAsFloat()))
            throw bad(label, "expected finite number");
        return e.getAsDouble();
    }
    private static double[] vector(JsonElement e, int length, String label) {
        JsonArray v = array(e, label);
        if (v.size() != length) throw bad(label, "expected " + length + " coordinates");
        double[] data = new double[length];
        for (int i = 0; i < length; i++) data[i] = number(v.get(i), label);
        return data;
    }
    private static IllegalArgumentException bad(String label, String reason) {
        return new IllegalArgumentException("ExactMesh " + label + ": " + reason);
    }
}
