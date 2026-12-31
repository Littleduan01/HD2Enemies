package com.myhd2.hd2enemies.client.renderer;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.combat.ImpactMarks;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import org.joml.Vector3f;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.cache.object.GeoQuad;
import software.bernie.geckolib.util.RenderUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * One render pass only. The face is already in the live (or held death) pose.
 * Renders each SCRATCH/BREACH impact mark as 1 textured quad (4 vertices)
 * sampled from {@code textures/entity/impact_marks.png} instead of 56/272 strip vertices,
 * with reused scratch vectors (zero per-mark Vector3f allocations).
 */
final class ImpactLayer {
    private static final RenderType PAINT = RenderType.entityCutout(
            ResourceLocation.fromNamespaceAndPath(HD2Enemies.MOD_ID, "textures/entity/impact_marks.png"));

    private record Draw(PoseStack.Pose pose, GeoQuad quad, long key, boolean poly) {}

    private final List<Draw> visible = new ArrayList<>();
    private final ImpactMarks marks;
    private final float scale;

    // Reusable scratch vectors (single-threaded render pass; zero per-mark heap allocations).
    private final Vector3f tmpE1 = new Vector3f();
    private final Vector3f tmpE2 = new Vector3f();
    private final Vector3f tmpN = new Vector3f();
    private final Vector3f tmpA = new Vector3f();
    private final Vector3f tmpB = new Vector3f();
    private final Vector3f tmpRel = new Vector3f();
    private final Vector3f tmpOrigin = new Vector3f();

    ImpactLayer(TerminidEntity actor) {
        marks = actor.impacts();
        scale = actor.speciesId().getPath().equals("bile_titan") ? .036f : .014f;
    }

    void capture(PoseStack stack, GeoBone bone) {
        int key = bone.getName().hashCode();
        boolean isPolyBone = bone.getCubes().size() == 1 && bone.getCubes().get(0).quads().length > 6;
        for (int i = marks.first(key); i < marks.size(); i++) {
            long value = marks.at(i);
            if ((int) (value >>> 32) != key) break;
            int face = ImpactMarks.face(value);
            if (isPolyBone) {
                var cube = bone.getCubes().get(0);
                if (face >= cube.quads().length) continue;
                GeoQuad quad = cube.quads()[face];
                if (quad == null) continue;
                visible.add(new Draw(stack.last().copy(), quad, value, true));
                continue;
            }
            if (face / 6 >= bone.getCubes().size()) continue;
            var cube = bone.getCubes().get(face / 6);
            if (face % 6 >= cube.quads().length) continue;
            GeoQuad quad = cube.quads()[face % 6];
            if (quad == null) continue;
            stack.pushPose();
            try {
                RenderUtil.translateToPivotPoint(stack, cube);
                RenderUtil.rotateMatrixAroundCube(stack, cube);
                RenderUtil.translateAwayFromPivotPoint(stack, cube);
                visible.add(new Draw(stack.last().copy(), quad, value, false));
            } finally {
                stack.popPose();
            }
        }
    }

    void draw(MultiBufferSource buffers, int light) {
        if (visible.isEmpty()) return;
        VertexConsumer out = buffers.getBuffer(PAINT);
        for (int i = 0, n = visible.size(); i < n; i++) {
            paint(out, light, visible.get(i));
        }
    }

    private void paint(VertexConsumer out, int light, Draw draw) {
        long key = draw.key;
        int depth = ImpactMarks.depth(key);
        var vertices = draw.quad.vertices();
        Vector3f v0 = vertices[0].position();
        Vector3f v1 = vertices[1].position();
        Vector3f v2 = vertices[2].position();
        Vector3f v3 = vertices[3].position();
        Vector3f origin = tmpOrigin;
        Vector3f a = tmpA;
        Vector3f b = tmpB;
        Vector3f n = tmpN;
        float width, height;
        if (draw.poly) {
            // Exact match to ImpactSurface.polyFace() orthonormal tangent basis.
            tmpE1.set(v1).sub(v0);
            tmpE2.set(v2).sub(v0);
            tmpE2.cross(tmpE1, n);
            float nLen = n.length(), e1Len = tmpE1.length();
            if (!(nLen > 1e-6f && e1Len > 1e-6f)) return;
            n.div(nLen);
            a.set(tmpE1).div(e1Len);
            n.cross(a, b);
            float bLen = b.length();
            if (!(bLen > 1e-6f)) return;
            b.div(bLen);
            boolean tri = v3.distanceSquared(v0) < 1e-12f;
            int count = tri ? 3 : 4;
            float uMin = Float.POSITIVE_INFINITY, uMax = Float.NEGATIVE_INFINITY;
            float wMin = Float.POSITIVE_INFINITY, wMax = Float.NEGATIVE_INFINITY;
            for (int i = 0; i < count; i++) {
                tmpRel.set(vertices[i].position()).sub(v0);
                float uu = tmpRel.dot(a), ww = tmpRel.dot(b);
                if (uu < uMin) uMin = uu;
                if (uu > uMax) uMax = uu;
                if (ww < wMin) wMin = ww;
                if (ww > wMax) wMax = ww;
            }
            width = uMax - uMin;
            height = wMax - wMin;
            if (!(width > 1e-6f && height > 1e-6f)) return;
            origin.set(v0).fma(uMin, a).fma(wMin, b);
        } else {
            origin.set(v0);
            a.set(v1).sub(v0);
            b.set(v3).sub(v0);
            width = a.length();
            height = b.length();
            if (!(width > 0 && height > 0)) return;
            a.div(width);
            b.div(height);
            a.cross(b, n);
        }

        float u = ImpactMarks.u(key) * width, v = ImpactMarks.v(key) * height;
        float unit = scale * (1f + (depth >= 4 ? depth - 4 : depth - 1) * .27f);
        boolean flip = (Long.bitCount(key >>> 4) & 1) != 0;

        // 16x16 tile centered at pixel (7.5, 7.5): unclipped extent is [-7.5, +8.5] * unit.
        float rawX0 = flip ? (u - 8.5f * unit) : (u - 7.5f * unit);
        float rawX1 = flip ? (u + 7.5f * unit) : (u + 8.5f * unit);
        float rawY0 = v - 7.5f * unit;
        float rawY1 = v + 8.5f * unit;
        float l = Math.max(0f, rawX0);
        float r = Math.min(width, rawX1);
        float t = Math.max(0f, rawY0);
        float d = Math.min(height, rawY1);
        if (l >= r || t >= d) return;

        float invSpan = 1f / (16f * unit);
        float fx0 = (l - rawX0) * invSpan;
        float fx1 = (r - rawX0) * invSpan;
        float fy0 = (t - rawY0) * invSpan;
        float fy1 = (d - rawY0) * invSpan;

        // Left half [0.0..0.5] = SCRATCH, right half [0.5..1.0] = BREACH.
        float tileU0 = depth < 4 ? 0.0f : 0.5f;
        float uL = tileU0 + (flip ? (1f - fx0) : fx0) * 0.5f;
        float uR = tileU0 + (flip ? (1f - fx1) : fx1) * 0.5f;

        // (a x b) points along +n, so (l,t)->(r,t)->(r,d)->(l,d) is CCW outward.
        vertex(out, draw.pose, origin, a, b, n, l, t, uL, fy0, light);
        vertex(out, draw.pose, origin, a, b, n, r, t, uR, fy0, light);
        vertex(out, draw.pose, origin, a, b, n, r, d, uR, fy1, light);
        vertex(out, draw.pose, origin, a, b, n, l, d, uL, fy1, light);
    }

    private static void vertex(VertexConsumer out, PoseStack.Pose pose, Vector3f o, Vector3f a,
                               Vector3f b, Vector3f n, float u, float v, float texU, float texV,
                               int light) {
        final float lift = .002f;
        out.addVertex(pose, o.x + a.x * u + b.x * v + n.x * lift,
                        o.y + a.y * u + b.y * v + n.y * lift,
                        o.z + a.z * u + b.z * v + n.z * lift)
                .setColor(0xFFFFFFFF).setUv(texU, texV).setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(light).setNormal(pose, n.x, n.y, n.z);
    }
}
