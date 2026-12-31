package com.myhd2.hd2enemies.client.bile;

import com.myhd2.hd2core.client.vfx.HD2VfxMesh;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.combat.bile.BileAcidStream;
import com.myhd2.hd2enemies.combat.bile.BileSpitPhase;
import net.minecraft.Util;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.List;

/**
 * Dynamic GLSL procedural mesh renderer for the Bile Titan acid attack + toggleable hurtbox
 * wireframe ({@code /hd2biledebug}).
 *
 * <p>Renders:
 * <ul>
 *   <li>Live {@code jaw_upper}-anchored oral buildup glow and nozzle eruption flare.</li>
 *   <li>Subdivided parallel-transport dynamic tubular meshes (translucent swirling corrosive outer
 *       liquid shell + bright incandescent inner core) along real ballistic parabolas.</li>
 *   <li>Separated flying 3D droplets shearing off the jet and oozing residual mouth drips.</li>
 *   <li>Surface-normal-aligned sizzling impact puddles, splash crowns, and rising corrosive fumes.</li>
 *   <li>Isolated Selective Bloom pass over the incandescent core, mouth glow, and impact flashes.</li>
 *   <li>Toggleable 3D damage-volume wireframe showing every exact {@link BileAcidStream.SweptSegment}
 *       for frame-by-frame visual vs hurtbox verification.</li>
 * </ul>
 */
@EventBusSubscriber(modid = HD2Enemies.MOD_ID, value = Dist.CLIENT)
public final class BileAcidRenderer {

    private static final int OUTER_SIDES = 10;
    private static final int CORE_SIDES = 8;
    private static final int SUBDIVS_PER_SPAN = 3;

    /** Toggleable via {@code /hd2biledebug [on|off]} — renders exact server/client damage capsules. */
    private static boolean debugWireframe = false;

    /** Reusable GPU VBOs so Pass 4 + Pass 5 Bloom share one CPU mesh build. */
    private static VertexBuffer coreEmissiveVbo;
    private static VertexBuffer mouthEmissiveVbo;

    static void releaseBuffers() {
        if (coreEmissiveVbo != null) {
            coreEmissiveVbo.close();
            coreEmissiveVbo = null;
        }
        if (mouthEmissiveVbo != null) {
            mouthEmissiveVbo.close();
            mouthEmissiveVbo = null;
        }
    }

    private record SpineSample(Vec3 pos, float radius, float alpha, float vCoord, float intensity) {
    }

    private BileAcidRenderer() {
    }

    public static boolean isDebugWireframeOn() {
        return debugWireframe;
    }

    @SubscribeEvent
    public static void onRegisterClientCommands(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(
                Commands.literal("hd2biledebug")
                        .executes(c -> {
                            debugWireframe = !debugWireframe;
                            say(debugWireframe
                                    ? "泰坦酸液伤害体积显示：开（青=核心直击 黄=外圈溅射 紫=方块撞击点/法线 红=口腔骨骼锚点）"
                                    : "泰坦酸液伤害体积显示：关");
                            return 1;
                        })
                        .then(Commands.literal("on").executes(c -> {
                            debugWireframe = true;
                            say("泰坦酸液伤害体积显示：开");
                            return 1;
                        }))
                        .then(Commands.literal("off").executes(c -> {
                            debugWireframe = false;
                            say("泰坦酸液伤害体积显示：关");
                            return 1;
                        })));
    }

    private static void say(String msg) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.player.displayClientMessage(Component.literal("[hd2biledebug] " + msg), false);
        }
    }

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) {
            return;
        }
        if (BileAcidClientTracker.isEmpty()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }

        Camera camera = event.getCamera();
        Vec3 camPos = camera.getPosition();
        Vec3 camRight = new Vec3(camera.getLeftVector()).scale(-1.0D);
        Vec3 camUp = new Vec3(camera.getUpVector());
        float partialTick = event.getPartialTick().getGameTimeDeltaPartialTick(true);
        float timeSec = (Util.getMillis() % 1_000_000L) * 0.001F;

        ShaderInstance shader = BileAcidBloom.acidShader();
        var mvStack = RenderSystem.getModelViewStack();
        mvStack.pushMatrix();
        try {
            mvStack.mul(event.getModelViewMatrix());
            RenderSystem.applyModelViewMatrix();

            RenderSystem.enableDepthTest();
            RenderSystem.depthMask(false);
            RenderSystem.disableCull();
            RenderSystem.enableBlend();

            if (shader != null) {
                // Pass 1: Rising corrosive smoke / acid fumes (back-most atmospheric layer).
                RenderSystem.defaultBlendFunc();
                drawWithAcidShader(shader, timeSec, 1.0F, 3.0F, buf -> {
                    for (BileAcidClientTracker.TrackedTitan t : BileAcidClientTracker.active()) {
                        emitCorrosiveVapor(buf, t, camPos, camRight, camUp, partialTick, timeSec);
                    }
                });

                // Pass 2: Surface-aligned sizzling corrosive impact puddles & splash discs.
                RenderSystem.defaultBlendFunc();
                drawWithAcidShader(shader, timeSec, 1.15F, 2.0F, buf -> {
                    for (BileAcidClientTracker.TrackedTitan t : BileAcidClientTracker.active()) {
                        emitImpactPuddles(buf, t, camPos, partialTick);
                    }
                });

                // Pass 3: Outer translucent turbulent corrosive liquid tubes, splash crowns & droplets.
                RenderSystem.defaultBlendFunc();
                drawWithAcidShader(shader, timeSec, 1.10F, 0.0F, buf -> {
                    for (BileAcidClientTracker.TrackedTitan t : BileAcidClientTracker.active()) {
                        emitStreamMeshes(buf, t, camPos, partialTick, timeSec, false);
                        emitDropletsAndDrips(buf, t, camPos, partialTick, timeSec, false);
                        emitSplashCrowns(buf, t, camPos, partialTick, false);
                    }
                });

                // Pass 4: Bright incandescent radioactive inner core, radial mouth glow & hot flashes (additive).
                // Build emissive geometry ONCE on CPU, upload to reusable GPU VBOs,
                // then replay the same GPU VBOs in Pass 5 Selective Bloom without rebuilding vertices.
                RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE);
                MeshData coreMesh = buildAcidMesh(buf -> {
                    for (BileAcidClientTracker.TrackedTitan t : BileAcidClientTracker.active()) {
                        emitStreamMeshes(buf, t, camPos, partialTick, timeSec, true);
                        emitDropletsAndDrips(buf, t, camPos, partialTick, timeSec, true);
                        emitSplashCrowns(buf, t, camPos, partialTick, true);
                    }
                });
                MeshData mouthMesh = buildAcidMesh(buf -> {
                    for (BileAcidClientTracker.TrackedTitan t : BileAcidClientTracker.active()) {
                        emitMouthGlow(buf, t, camPos, camRight, camUp, timeSec);
                    }
                });
                boolean hasCore = coreMesh != null;
                boolean hasMouth = mouthMesh != null;
                if (hasCore) {
                    if (coreEmissiveVbo == null) {
                        coreEmissiveVbo = new VertexBuffer(VertexBuffer.Usage.DYNAMIC);
                    }
                    coreEmissiveVbo.bind();
                    coreEmissiveVbo.upload(coreMesh);
                    VertexBuffer.unbind();
                }
                if (hasMouth) {
                    if (mouthEmissiveVbo == null) {
                        mouthEmissiveVbo = new VertexBuffer(VertexBuffer.Usage.DYNAMIC);
                    }
                    mouthEmissiveVbo.bind();
                    mouthEmissiveVbo.upload(mouthMesh);
                    VertexBuffer.unbind();
                }
                Runnable emissiveReplay = () -> {
                    if (hasCore && coreEmissiveVbo != null) {
                        drawVboWithAcidShader(coreEmissiveVbo, shader, timeSec, 1.35F, 1.0F);
                    }
                    if (hasMouth && mouthEmissiveVbo != null) {
                        drawVboWithAcidShader(mouthEmissiveVbo, shader, timeSec, 1.45F, 4.0F);
                    }
                };
                emissiveReplay.run();

                // Pass 5: Isolated Selective Bloom over ONLY the emissive acid core & mouth glow (zero CPU rebuild).
                if (hasCore || hasMouth) {
                    BileAcidBloom.apply(emissiveReplay, 1.15F);
                }
            } else {
                // Safe fallback if custom GLSL shaders failed to compile on exotic driver.
                RenderSystem.defaultBlendFunc();
                RenderSystem.setShader(GameRenderer::getPositionColorShader);
                drawFallback(camPos, partialTick, timeSec);
            }

            // Pass 6 (optional): Crisp un-bloomed damage-volume debug wireframe (/hd2biledebug).
            if (debugWireframe) {
                renderDamageDebugWireframes(event.getPoseStack(), camPos, mc.renderBuffers().bufferSource());
            }
        } finally {
            RenderSystem.depthMask(true);
            RenderSystem.enableCull();
            RenderSystem.defaultBlendFunc();
            mvStack.popMatrix();
            RenderSystem.applyModelViewMatrix();
        }
    }

    private interface MeshEmitter {
        void emit(BufferBuilder buf);
    }

    private static MeshData buildAcidMesh(MeshEmitter emitter) {
        BufferBuilder buf = Tesselator.getInstance().begin(
                VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_TEX_COLOR);
        emitter.emit(buf);
        return buf.build();
    }

    private static void drawVboWithAcidShader(VertexBuffer vbo, ShaderInstance shader,
                                              float timeSec, float intensity, float passMode) {
        var params = shader.safeGetUniform("AcidParams");
        params.set(timeSec, intensity, passMode, 0.0F);
        vbo.bind();
        vbo.drawWithShader(RenderSystem.getModelViewMatrix(), RenderSystem.getProjectionMatrix(), shader);
        VertexBuffer.unbind();
    }

    private static void drawWithAcidShader(ShaderInstance shader, float timeSec,
                                           float intensity, float passMode, MeshEmitter emitter) {
        RenderSystem.setShader(() -> shader);
        var params = shader.safeGetUniform("AcidParams");
        params.set(timeSec, intensity, passMode, 0.0F);
        MeshData built = buildAcidMesh(emitter);
        if (built != null) {
            BufferUploader.drawWithShader(built);
        }
    }

    private static void drawFallback(Vec3 camPos, float partialTick, float timeSec) {
        BufferBuilder buf = Tesselator.getInstance().begin(
                VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);
        for (BileAcidClientTracker.TrackedTitan t : BileAcidClientTracker.active()) {
            for (BileAcidStream.AcidNode n : t.stream.nodes()) {
                Vec3 p = n.interpolatedPos(partialTick).subtract(camPos);
                float r = n.coreRadius * 0.9F;
                emitOctahedronColorOnly(buf, p, r, 0.65F, 0.98F, 0.16F, 0.78F);
            }
        }
        var built = buf.build();
        if (built != null) {
            BufferUploader.drawWithShader(built);
        }
    }

    // =========================================================================
    // 1. Dynamic Subdivided Parallel-Transport Liquid Tube Mesh
    // =========================================================================

    private static void emitStreamMeshes(BufferBuilder buf, BileAcidClientTracker.TrackedTitan t,
                                         Vec3 camPos, float partialTick, float timeSec, boolean corePass) {
        List<BileAcidStream.AcidNode> all = t.stream.nodes();
        if (all.isEmpty()) {
            return;
        }
        // Group consecutive airborne/freshly-impacted non-drip packets into continuous chains.
        List<BileAcidStream.AcidNode> chain = new ArrayList<>(32);
        int currentStreamId = Integer.MIN_VALUE;
        for (BileAcidStream.AcidNode n : all) {
            if (n.drip) {
                continue;
            }
            if (!chain.isEmpty()) {
                BileAcidStream.AcidNode prev = chain.get(chain.size() - 1);
                boolean broken = n.streamId != currentStreamId
                        || (prev.impacted && prev.impactAge > 1)
                        || prev.interpolatedPos(partialTick).distanceToSqr(n.interpolatedPos(partialTick))
                        > BileAcidStream.MAX_RIBBON_LINK_DIST * BileAcidStream.MAX_RIBBON_LINK_DIST;
                if (broken) {
                    emitTubeChain(buf, t, chain, camPos, partialTick, timeSec, corePass);
                    chain.clear();
                }
            }
            currentStreamId = n.streamId;
            chain.add(n);
        }
        if (!chain.isEmpty()) {
            emitTubeChain(buf, t, chain, camPos, partialTick, timeSec, corePass);
        }
    }

    private static void emitTubeChain(BufferBuilder buf, BileAcidClientTracker.TrackedTitan t,
                                      List<BileAcidStream.AcidNode> chain, Vec3 camPos,
                                      float partialTick, float timeSec, boolean corePass) {
        // Nodes are stored oldest-first -> newest-last. Build raw control points from newest (mouth) to oldest (tip).
        List<SpineSample> raw = new ArrayList<>(chain.size() + 1);
        BileAcidStream.AcidNode newest = chain.get(chain.size() - 1);
        Vec3 mouth = t.mouthAnchor();
        boolean attachToMouth = mouth != null
                && t.phase.isEmittingStream()
                && newest.streamId == t.activeStreamId
                && newest.age <= 2
                && mouth.distanceToSqr(newest.interpolatedPos(partialTick)) < 25.0D;

        float distAcc = 0.0F;
        Vec3 lastPt = null;
        if (attachToMouth) {
            float nozzleR = BileAcidStream.NOZZLE_CORE_RADIUS * newest.radiusScale * (corePass ? 0.56F : 1.05F);
            raw.add(new SpineSample(mouth, nozzleR, 0.96F, 0.0F, newest.intensity));
            lastPt = mouth;
        }
        for (int i = chain.size() - 1; i >= 0; i--) {
            BileAcidStream.AcidNode n = chain.get(i);
            Vec3 p = n.interpolatedPos(partialTick);
            // A newly received node still starts at the packet's tick pose. Avoid
            // drawing a second nozzle back to that pose as the animated jaw moves.
            if (attachToMouth && i == chain.size() - 1 && !n.impacted && t.serverMouthPos != null) {
                double travelled = p.distanceTo(t.serverMouthPos);
                p = p.add(mouth.subtract(t.serverMouthPos).scale(Math.max(0, 1 - travelled / 1.25)));
                if (p.distanceToSqr(mouth) < .0025) continue;
            }
            if (lastPt != null) {
                distAcc += (float) p.distanceTo(lastPt);
            }
            lastPt = p;
            float baseR = n.coreRadius * (corePass ? 0.56F : 1.14F);
            float alpha = n.impacted ? Math.max(0.15F, 1.0F - n.impactAge * 0.30F) : 0.96F;
            if (n.age > n.maxAge - 6) {
                alpha *= Math.max(0.0F, (n.maxAge - n.age) / 6.0F);
            }
            raw.add(new SpineSample(p, baseR, alpha, distAcc * 0.42F, n.intensity));
        }

        if (raw.size() < 2) {
            // Single newly emitted burst blob — draw as an elongated droplet core.
            SpineSample s = raw.get(0);
            emitStretchedDroplet(buf, s.pos().subtract(camPos), newest.vel,
                    s.radius(), s.radius() * 2.2F, corePass, s.alpha(), timeSec);
            return;
        }

        // Catmull-Rom smooth subdivision so the liquid arc has zero polygonal corners.
        List<SpineSample> smooth = new ArrayList<>(raw.size() * SUBDIVS_PER_SPAN);
        int nPts = raw.size();
        for (int i = 0; i < nPts - 1; i++) {
            SpineSample p0 = raw.get(Math.max(0, i - 1));
            SpineSample p1 = raw.get(i);
            SpineSample p2 = raw.get(i + 1);
            SpineSample p3 = raw.get(Math.min(nPts - 1, i + 2));
            int steps = (i == nPts - 2) ? SUBDIVS_PER_SPAN + 1 : SUBDIVS_PER_SPAN;
            for (int s = 0; s < steps; s++) {
                float u = s / (float) SUBDIVS_PER_SPAN;
                Vec3 pos = catmullRom(p0.pos(), p1.pos(), p2.pos(), p3.pos(), u);
                float rad = lerp(p1.radius(), p2.radius(), u);
                float alpha = lerp(p1.alpha(), p2.alpha(), u);
                float vCoord = lerp(p1.vCoord(), p2.vCoord(), u);
                float inten = lerp(p1.intensity(), p2.intensity(), u);
                // Taper leading nose smoothly so the jet tip forms an organic liquid spearhead.
                if (i == nPts - 2 && u > 0.45F) {
                    float tipT = (u - 0.45F) / 0.55F;
                    rad *= 1.0F - 0.42F * tipT * tipT;
                    alpha *= 1.0F - 0.35F * tipT;
                }
                smooth.add(new SpineSample(pos, rad, alpha, vCoord, inten));
            }
        }

        int sides = corePass ? CORE_SIDES : OUTER_SIDES;
        int ringCount = smooth.size();
        float[] prevX = new float[sides + 1];
        float[] prevY = new float[sides + 1];
        float[] prevZ = new float[sides + 1];
        float prevV = 0.0F;
        float prevAlpha = 0.0F;

        Vec3 prevTangent = null;
        Vec3 frameN = null;
        Vec3 frameB = null;

        for (int i = 0; i < ringCount; i++) {
            SpineSample cur = smooth.get(i);
            Vec3 tangent;
            if (i == 0) {
                tangent = smooth.get(1).pos().subtract(cur.pos());
            } else if (i == ringCount - 1) {
                tangent = cur.pos().subtract(smooth.get(i - 1).pos());
            } else {
                tangent = smooth.get(i + 1).pos().subtract(smooth.get(i - 1).pos());
            }
            if (tangent.lengthSqr() < 1.0E-8D) {
                tangent = prevTangent != null ? prevTangent : new Vec3(0.0D, -1.0D, 0.0D);
            } else {
                tangent = tangent.normalize();
            }

            if (frameN == null) {
                Vec3 ref = Math.abs(tangent.y) < 0.92D ? new Vec3(0.0D, 1.0D, 0.0D) : new Vec3(1.0D, 0.0D, 0.0D);
                frameN = tangent.cross(ref).normalize();
                frameB = tangent.cross(frameN).normalize();
            } else {
                // Parallel transport (Bishop frame) prevents twisting along steep parabolic arcs.
                frameN = frameN.subtract(tangent.scale(frameN.dot(tangent)));
                if (frameN.lengthSqr() < 1.0E-6D) {
                    Vec3 ref = Math.abs(tangent.y) < 0.92D ? new Vec3(0.0D, 1.0D, 0.0D) : new Vec3(1.0D, 0.0D, 0.0D);
                    frameN = tangent.cross(ref).normalize();
                } else {
                    frameN = frameN.normalize();
                }
                frameB = tangent.cross(frameN).normalize();
            }
            prevTangent = tangent;

            float[] curX = new float[sides + 1];
            float[] curY = new float[sides + 1];
            float[] curZ = new float[sides + 1];
            double cx = cur.pos().x - camPos.x;
            double cy = cur.pos().y - camPos.y;
            double cz = cur.pos().z - camPos.z;
            double fromLips = attachToMouth ? cur.pos().distanceTo(mouth) : Double.POSITIVE_INFINITY;

            // Organic surging liquid pulsation along the jet (prevents stiff cylinder silhouette).
            float surge = 1.0F + 0.14F * (float) Math.sin(cur.vCoord() * 3.4F - timeSec * 14.5F)
                    + 0.08F * (float) Math.cos(cur.vCoord() * 6.2F - timeSec * 21.0F);
            float baseR = cur.radius() * surge;

            for (int s = 0; s <= sides; s++) {
                float uFrac = s / (float) sides;
                double ang = uFrac * Math.PI * 2.0D;
                float cosA = (float) Math.cos(ang);
                float sinA = (float) Math.sin(ang);
                // Asymmetric liquid rippling around circumference.
                float ripple = corePass ? 1.0F
                        : (1.0F + 0.15F * (float) Math.sin(ang * 2.0D + cur.vCoord() * 3.0D - timeSec * 11.0D)
                        + 0.09F * (float) Math.cos(ang * 3.0D - cur.vCoord() * 5.0D + timeSec * 16.0D));
                float r = baseR * ripple;
                if (fromLips < .40) r = BileNozzle.radius(r, corePass, fromLips);
                curX[s] = (float) (cx + (frameN.x * cosA + frameB.x * sinA) * r);
                curY[s] = (float) (cy + (frameN.y * cosA + frameB.y * sinA) * r);
                curZ[s] = (float) (cz + (frameN.z * cosA + frameB.z * sinA) * r);
            }

            if (i > 0) {
                float cr = corePass ? 0.94F : 0.88F;
                float cg = 1.00F;
                float cb = corePass ? 0.72F : 0.78F;
                for (int s = 0; s < sides; s++) {
                    float u0 = s / (float) sides;
                    float u1 = (s + 1) / (float) sides;
                    HD2VfxMesh.emitQuadVaried(buf,
                            prevX[s], prevY[s], prevZ[s], u0, prevV, cr, cg, cb, prevAlpha,
                            prevX[s + 1], prevY[s + 1], prevZ[s + 1], u1, prevV, cr, cg, cb, prevAlpha,
                            curX[s + 1], curY[s + 1], curZ[s + 1], u1, cur.vCoord(), cr, cg, cb, cur.alpha(),
                            curX[s], curY[s], curZ[s], u0, cur.vCoord(), cr, cg, cb, cur.alpha());
                }
            }

            System.arraycopy(curX, 0, prevX, 0, sides + 1);
            System.arraycopy(curY, 0, prevY, 0, sides + 1);
            System.arraycopy(curZ, 0, prevZ, 0, sides + 1);
            prevV = cur.vCoord();
            prevAlpha = cur.alpha();
        }
    }

    // =========================================================================
    // 2. Separated Flying Droplets & Oozing Residual Mouth Drips
    // =========================================================================

    private static void emitDropletsAndDrips(BufferBuilder buf, BileAcidClientTracker.TrackedTitan t,
                                             Vec3 camPos, float partialTick, float timeSec, boolean corePass) {
        Vec3 mouth = t.mouthAnchor();
        for (BileAcidStream.AcidNode n : t.stream.nodes()) {
            Vec3 worldPos = n.interpolatedPos(partialTick);
            if (n.drip) {
                if (n.impacted) {
                    continue;
                }
                float alpha = Math.clamp(0.95F * (1.0F - n.age / (float) n.maxAge), 0.15F, 0.95F);
                float r = (corePass ? 0.08F : 0.145F) * n.radiusScale;
                float len = (corePass ? 0.26F : 0.42F) * (0.7F + (float) Math.min(1.8D, n.vel.length() * 2.2D));
                emitStretchedDroplet(buf, worldPos.subtract(camPos), n.vel, r, len, corePass, alpha, timeSec);
                // Viscous glowing saliva thread connecting newly detached buildup/residual drips to the jaw.
                if (mouth != null && n.age <= 5 && mouth.distanceToSqr(worldPos) < 4.0D) {
                    float threadA = alpha * (1.0F - n.age / 6.0F) * (corePass ? 0.55F : 0.72F);
                    emitThinStrand(buf, mouth.subtract(camPos), worldPos.subtract(camPos),
                            corePass ? 0.035F : 0.065F, threadA, timeSec);
                }
                continue;
            }

            // Airborne stream droplet separation: deterministic droplets peeling off due to aerodynamic shear.
            if (n.impacted || n.age < 2) {
                continue;
            }
            int dropCount = corePass ? 1 : 3;
            double spreadFactor = Math.min(1.0D, (n.age - 1) / 14.0D);
            for (int k = 0; k < dropCount; k++) {
                int h = mixHash(n.id * 31 + k * 97);
                double ang = ((h & 0xFF) / 255.0D) * Math.PI * 2.0D + timeSec * 1.6D;
                double radial = n.coreRadius * (0.92D + 0.85D * spreadFactor * (((h >>> 8) & 0xFF) / 255.0D));
                double lag = -0.18D - 0.55D * spreadFactor * (((h >>> 16) & 0xFF) / 255.0D);
                double gravLag = -0.04D * n.age * (((h >>> 24) & 0xFF) / 255.0D);

                Vec3 dir = n.vel.lengthSqr() > 1.0E-5D ? n.vel.normalize() : new Vec3(0.0D, -1.0D, 0.0D);
                Vec3 ref = Math.abs(dir.y) < 0.9D ? new Vec3(0.0D, 1.0D, 0.0D) : new Vec3(1.0D, 0.0D, 0.0D);
                Vec3 sideA = dir.cross(ref).normalize();
                Vec3 sideB = dir.cross(sideA).normalize();

                Vec3 dropWorld = worldPos
                        .add(sideA.scale(Math.cos(ang) * radial))
                        .add(sideB.scale(Math.sin(ang) * radial))
                        .add(dir.scale(lag))
                        .add(0.0D, gravLag, 0.0D);

                float dropR = (corePass ? 0.065F : 0.11F) * (0.75F + 0.5F * (((h >>> 4) & 0xF) / 15.0F));
                float dropLen = dropR * (2.6F + 1.4F * (float) Math.min(1.5D, n.vel.length()));
                float dropAlpha = 0.86F * (1.0F - 0.5F * (float) (n.age / (double) n.maxAge));
                emitStretchedDroplet(buf, dropWorld.subtract(camPos), n.vel, dropR, dropLen, corePass, dropAlpha, timeSec);
            }
        }
    }

    // =========================================================================
    // 3. Oral Cavity Buildup / Active Glow Bound to jaw_upper
    // =========================================================================

    private static void emitMouthGlow(BufferBuilder buf, BileAcidClientTracker.TrackedTitan t,
                                      Vec3 camPos, Vec3 camRight, Vec3 camUp, float timeSec) {
        if (!t.phase.hasMouthGlow()) {
            return;
        }
        Vec3 mouth = t.mouthAnchor();
        if (mouth == null) {
            return;
        }
        float pressure = Math.max(t.mouthIntensity, t.phase.pressureAt(t.phaseTick));
        if (pressure <= 0.04F) {
            return;
        }
        float pulse = 0.90F + 0.14F * (float) Math.sin(timeSec * 18.0F);
        float baseR = (t.phase == BileSpitPhase.BUILDUP ? 0.58F : t.phase == BileSpitPhase.BURST ? 0.92F : 0.72F)
                * (0.45F + 0.65F * pressure) * pulse;

        Vec3 rel = mouth.subtract(camPos);
        // Bright volumetric inner mouth flare billboard + forward pressurized nozzle cone.
        HD2VfxMesh.emitBillboard(buf, rel, camRight, camUp, baseR, 0.90F, 1.00F, 0.42F, Math.min(0.95F, 0.55F + 0.45F * pressure));
        HD2VfxMesh.emitBillboard(buf, rel.add(t.liveMouthForward.scale(0.12D)), camRight, camUp,
                baseR * 0.62F, 1.00F, 1.00F, 0.78F, Math.min(1.0F, 0.70F * pressure));
    }

    // =========================================================================
    // 4. Surface-Aligned Impact Puddles, Splash Crowns & Rising Corrosive Fumes
    // =========================================================================

    private static void emitImpactPuddles(BufferBuilder buf, BileAcidClientTracker.TrackedTitan t,
                                          Vec3 camPos, float partialTick) {
        for (BileAcidStream.ImpactSplash s : t.stream.splashes()) {
            float ageF = s.age + partialTick;
            float life = Math.clamp(ageF / (float) s.maxAge, 0.0F, 1.0F);
            float expand = Math.min(1.0F, ageF / 4.0F);
            float radius = s.outerRadius * (0.42F + 0.58F * (float) Math.sqrt(expand));
            float fade = life < 0.55F ? 1.0F : Math.max(0.0F, 1.0F - (life - 0.55F) / 0.45F);
            float alpha = (s.dripSplash ? 0.68F : 0.90F) * fade;
            if (alpha <= 0.02F) {
                continue;
            }

            Vec3 n = s.normal;
            Vec3 ref = Math.abs(n.y) < 0.9D ? new Vec3(0.0D, 1.0D, 0.0D) : new Vec3(1.0D, 0.0D, 0.0D);
            Vec3 t1 = n.cross(ref).normalize().scale(radius);
            Vec3 t2 = n.cross(t1).normalize().scale(radius);
            Vec3 c = s.pos.add(n.scale(0.035D)).subtract(camPos);

            Vec3 p0 = c.subtract(t1).subtract(t2);
            Vec3 p1 = c.add(t1).subtract(t2);
            Vec3 p2 = c.add(t1).add(t2);
            Vec3 p3 = c.subtract(t1).add(t2);

            HD2VfxMesh.emitQuadVaried(buf,
                    (float) p0.x, (float) p0.y, (float) p0.z, 0.0F, 0.0F, 1.0F, 1.0F, 1.0F, alpha,
                    (float) p1.x, (float) p1.y, (float) p1.z, 1.0F, 0.0F, 1.0F, 1.0F, 1.0F, alpha,
                    (float) p2.x, (float) p2.y, (float) p2.z, 1.0F, 1.0F, 1.0F, 1.0F, 1.0F, alpha,
                    (float) p3.x, (float) p3.y, (float) p3.z, 0.0F, 1.0F, 1.0F, 1.0F, 1.0F, alpha);
        }
    }

    private static void emitSplashCrowns(BufferBuilder buf, BileAcidClientTracker.TrackedTitan t,
                                         Vec3 camPos, float partialTick, boolean corePass) {
        for (BileAcidStream.ImpactSplash s : t.stream.splashes()) {
            float ageF = s.age + partialTick;
            float crownLife = s.dripSplash ? 7.0F : 11.0F;
            if (ageF > crownLife) {
                continue;
            }
            float u = Math.clamp(ageF / crownLife, 0.0F, 1.0F);
            float alpha = (1.0F - u * u) * (corePass ? 0.88F : 0.84F);
            Vec3 n = s.normal;
            Vec3 ref = Math.abs(n.y) < 0.9D ? new Vec3(0.0D, 1.0D, 0.0D) : new Vec3(1.0D, 0.0D, 0.0D);
            Vec3 t1 = n.cross(ref).normalize();
            Vec3 t2 = n.cross(t1).normalize();
            Vec3 base = s.pos.add(n.scale(0.05D)).subtract(camPos);

            int petals = s.dripSplash ? 4 : (corePass ? 5 : 8);
            int seed = (int) (Double.doubleToLongBits(s.pos.x) ^ Double.doubleToLongBits(s.pos.z));
            for (int i = 0; i < petals; i++) {
                double ang = (i / (double) petals) * Math.PI * 2.0D + ((seed & 0x3F) * 0.1D);
                Vec3 radDir = t1.scale(Math.cos(ang)).add(t2.scale(Math.sin(ang)));
                double horiz = s.outerRadius * (0.18D + 0.72D * u) * (0.75D + 0.35D * ((i * 7) % 3) * 0.5D);
                double lift = (s.dripSplash ? 0.45D : 1.35D) * (u * (1.15D - u * 0.85D));
                Vec3 tip = base.add(radDir.scale(horiz)).add(n.scale(Math.max(0.05D, lift)));
                Vec3 vel = radDir.scale(0.6D).add(n.scale(0.5D - u));
                float r = (corePass ? 0.08F : 0.14F) * (s.dripSplash ? 0.55F : 1.0F) * (1.0F - 0.45F * u);
                emitStretchedDroplet(buf, tip, vel, r, r * 2.8F, corePass, alpha, u);
            }
        }
    }

    private static void emitCorrosiveVapor(BufferBuilder buf, BileAcidClientTracker.TrackedTitan t,
                                           Vec3 camPos, Vec3 camRight, Vec3 camUp,
                                           float partialTick, float timeSec) {
        // Rising acid smoke from surface impacts.
        for (BileAcidStream.ImpactSplash s : t.stream.splashes()) {
            if (s.dripSplash) {
                continue;
            }
            float ageF = s.age + partialTick;
            float u = Math.clamp(ageF / (float) s.maxAge, 0.0F, 1.0F);
            float fade = (float) Math.sin(Math.min(1.0F, u * 3.5F) * (Math.PI * 0.5D)) * (1.0F - u);
            if (fade <= 0.02F) {
                continue;
            }
            int seed = (int) (Double.doubleToLongBits(s.pos.x) ^ (Double.doubleToLongBits(s.pos.z) * 13));
            for (int k = 0; k < 3; k++) {
                double ang = ((seed + k * 79) & 0xFF) * (Math.PI * 2.0D / 255.0D) + timeSec * 0.25D;
                double off = s.outerRadius * (0.18D + 0.28D * k);
                double rise = 0.35D + (0.65D + 0.45D * k) * u * 2.4D;
                Vec3 p = s.pos
                        .add(s.normal.scale(0.25D + 0.35D * u))
                        .add(Math.cos(ang) * off, rise, Math.sin(ang) * off)
                        .subtract(camPos);
                float size = (0.75F + 0.35F * k) * (0.65F + 0.95F * u);
                HD2VfxMesh.emitBillboard(buf, p, camRight, camUp, size, 0.85F, 1.00F, 0.55F, fade * 0.48F);
            }
        }

        // Faint corrosive mist wisps trailing off the airborne stream packets.
        for (BileAcidStream.AcidNode n : t.stream.nodes()) {
            if (n.drip || n.impacted || (n.id & 3) != 0) {
                continue;
            }
            float u = Math.clamp(n.age / (float) n.maxAge, 0.0F, 1.0F);
            float alpha = 0.26F * (1.0F - u);
            if (alpha <= 0.02F) {
                continue;
            }
            Vec3 p = n.interpolatedPos(partialTick).add(0.0D, 0.22D + u * 0.9D, 0.0D).subtract(camPos);
            float size = n.outerRadius * (0.85F + 0.55F * u);
            HD2VfxMesh.emitBillboard(buf, p, camRight, camUp, size, 0.78F, 0.98F, 0.42F, alpha);
        }
    }

    // =========================================================================
    // 5. Toggleable Exact Damage-Volume Debug Wireframe (/hd2biledebug)
    // =========================================================================

    private static void renderDamageDebugWireframes(PoseStack poseStack, Vec3 camPos,
                                                    MultiBufferSource.BufferSource buffers) {
        VertexConsumer vc = buffers.getBuffer(RenderType.lines());
        poseStack.pushPose();
        poseStack.translate(-camPos.x, -camPos.y, -camPos.z);
        Matrix4f mat = poseStack.last().pose();

        for (BileAcidClientTracker.TrackedTitan t : BileAcidClientTracker.active()) {
            // Red cross/diamond at live jaw_upper oral cavity bone anchor.
            Vec3 mouth = t.mouthAnchor();
            if (mouth != null) {
                HD2VfxMesh.drawWireSphere(vc, mat, mouth, 0.26D, 12, 1.0F, 0.15F, 0.15F, 1.0F);
                HD2VfxMesh.drawWireLine(vc, mat, mouth, mouth.add(t.liveMouthForward.scale(1.4D)), 1.0F, 0.35F, 0.15F, 1.0F);
            }

            // Every exact swept segment from BileAcidStream.activeDamageSegments() (shared with server!).
            for (BileAcidStream.SweptSegment seg : t.stream.activeDamageSegments()) {
                if (seg.splash()) {
                    // Magenta surface impact marker + normal arrow + yellow outer blast ring.
                    HD2VfxMesh.drawWireSphere(vc, mat, seg.start(), seg.coreRadius(), 12, 1.0F, 0.20F, 1.0F, 1.0F);
                    HD2VfxMesh.drawWireSphere(vc, mat, seg.start(), seg.outerRadius(), 12, 1.0F, 0.92F, 0.15F, 0.95F);
                    if (seg.surfaceNormal() != null) {
                        HD2VfxMesh.drawWireLine(vc, mat, seg.start(), seg.start().add(seg.surfaceNormal().scale(1.25D)),
                                1.0F, 0.20F, 1.0F, 1.0F);
                    }
                } else {
                    // Cyan = inner direct-hit swept capsule; Yellow = outer blast swept capsule.
                    drawWireCapsule(vc, mat, seg.start(), seg.end(), seg.coreRadius(), 0.10F, 0.95F, 1.00F, 1.0F);
                    drawWireCapsule(vc, mat, seg.start(), seg.end(), seg.outerRadius(), 1.00F, 0.90F, 0.15F, 0.72F);
                }
            }
        }

        poseStack.popPose();
        buffers.endBatch(RenderType.lines());
    }

    private static void drawWireCapsule(VertexConsumer vc, Matrix4f mat, Vec3 a, Vec3 b, double radius,
                                        float r, float g, float bl, float alpha) {
        Vec3 axis = b.subtract(a);
        double lenSq = axis.lengthSqr();
        if (lenSq < 1.0E-6D) {
            HD2VfxMesh.drawWireSphere(vc, mat, a, radius, 12, r, g, bl, alpha);
            return;
        }
        Vec3 dir = axis.scale(1.0D / Math.sqrt(lenSq));
        Vec3 ref = Math.abs(dir.y) < 0.9D ? new Vec3(0.0D, 1.0D, 0.0D) : new Vec3(1.0D, 0.0D, 0.0D);
        Vec3 u = dir.cross(ref).normalize().scale(radius);
        Vec3 v = dir.cross(u).normalize().scale(radius);

        HD2VfxMesh.drawWireCircle(vc, mat, a, u, v, 10, r, g, bl, alpha);
        HD2VfxMesh.drawWireCircle(vc, mat, b, u, v, 10, r, g, bl, alpha);
        HD2VfxMesh.drawWireLine(vc, mat, a.add(u), b.add(u), r, g, bl, alpha);
        HD2VfxMesh.drawWireLine(vc, mat, a.subtract(u), b.subtract(u), r, g, bl, alpha);
        HD2VfxMesh.drawWireLine(vc, mat, a.add(v), b.add(v), r, g, bl, alpha);
        HD2VfxMesh.drawWireLine(vc, mat, a.subtract(v), b.subtract(v), r, g, bl, alpha);
    }

    // =========================================================================
    // Geometry Helpers
    // =========================================================================

    private static void emitStretchedDroplet(BufferBuilder buf, Vec3 center, Vec3 vel,
                                             float radius, float halfLen, boolean corePass,
                                             float alpha, float phase) {
        Vec3 dir = vel.lengthSqr() > 1.0E-6D ? vel.normalize() : new Vec3(0.0D, -1.0D, 0.0D);
        Vec3 ref = Math.abs(dir.y) < 0.9D ? new Vec3(0.0D, 1.0D, 0.0D) : new Vec3(1.0D, 0.0D, 0.0D);
        Vec3 u = dir.cross(ref).normalize().scale(radius);
        Vec3 v = dir.cross(u).normalize().scale(radius);

        Vec3 tipFront = center.add(dir.scale(halfLen));
        Vec3 tipBack = center.subtract(dir.scale(halfLen * 1.15D));
        Vec3[] ring = {
                center.add(u),
                center.add(v),
                center.subtract(u),
                center.subtract(v)
        };
        float r = corePass ? 0.96F : 0.90F;
        float g = 1.00F;
        float b = corePass ? 0.72F : 0.76F;

        for (int i = 0; i < 4; i++) {
            Vec3 a = ring[i];
            Vec3 c = ring[(i + 1) & 3];
            float u0 = i * 0.25F;
            float u1 = (i + 1) * 0.25F;
            HD2VfxMesh.emitTriVaried(buf,
                    (float) tipFront.x, (float) tipFront.y, (float) tipFront.z, u0, phase, r, g, b, alpha,
                    (float) a.x, (float) a.y, (float) a.z, u0, phase + 0.5F, r, g, b, alpha,
                    (float) c.x, (float) c.y, (float) c.z, u1, phase + 0.5F, r, g, b, alpha);
            HD2VfxMesh.emitTriVaried(buf,
                    (float) tipBack.x, (float) tipBack.y, (float) tipBack.z, u1, phase + 1.0F, r, g, b, alpha * 0.75F,
                    (float) c.x, (float) c.y, (float) c.z, u1, phase + 0.5F, r, g, b, alpha,
                    (float) a.x, (float) a.y, (float) a.z, u0, phase + 0.5F, r, g, b, alpha);
        }
    }

    private static void emitThinStrand(BufferBuilder buf, Vec3 a, Vec3 b, float radius, float alpha, float timeSec) {
        Vec3 dir = b.subtract(a);
        if (dir.lengthSqr() < 1.0E-5D) return;
        Vec3 n = dir.normalize();
        Vec3 ref = Math.abs(n.y) < 0.9D ? new Vec3(0.0D, 1.0D, 0.0D) : new Vec3(1.0D, 0.0D, 0.0D);
        Vec3 s1 = n.cross(ref).normalize().scale(radius);
        Vec3 s2 = n.cross(s1).normalize().scale(radius);
        HD2VfxMesh.emitQuadVaried(buf,
                (float) (a.x - s1.x), (float) (a.y - s1.y), (float) (a.z - s1.z), 0.0F, timeSec, 0.85F, 1.0F, 0.45F, alpha,
                (float) (a.x + s1.x), (float) (a.y + s1.y), (float) (a.z + s1.z), 0.5F, timeSec, 0.85F, 1.0F, 0.45F, alpha,
                (float) (b.x + s1.x), (float) (b.y + s1.y), (float) (b.z + s1.z), 0.5F, timeSec + 1.0F, 0.85F, 1.0F, 0.45F, alpha * 0.8F,
                (float) (b.x - s1.x), (float) (b.y - s1.y), (float) (b.z - s1.z), 0.0F, timeSec + 1.0F, 0.85F, 1.0F, 0.45F, alpha * 0.8F);
        HD2VfxMesh.emitQuadVaried(buf,
                (float) (a.x - s2.x), (float) (a.y - s2.y), (float) (a.z - s2.z), 0.5F, timeSec, 0.85F, 1.0F, 0.45F, alpha,
                (float) (a.x + s2.x), (float) (a.y + s2.y), (float) (a.z + s2.z), 1.0F, timeSec, 0.85F, 1.0F, 0.45F, alpha,
                (float) (b.x + s2.x), (float) (b.y + s2.y), (float) (b.z + s2.z), 1.0F, timeSec + 1.0F, 0.85F, 1.0F, 0.45F, alpha * 0.8F,
                (float) (b.x - s2.x), (float) (b.y - s2.y), (float) (b.z - s2.z), 0.5F, timeSec + 1.0F, 0.85F, 1.0F, 0.45F, alpha * 0.8F);
    }

    private static void emitOctahedronColorOnly(BufferBuilder buf, Vec3 c, float r,
                                                float cr, float cg, float cb, float ca) {
        float x = (float) c.x, y = (float) c.y, z = (float) c.z;
        float[][] ring = {{x + r, y, z}, {x, y, z + r}, {x - r, y, z}, {x, y, z - r}};
        for (int i = 0; i < 4; i++) {
            float[] a = ring[i];
            float[] b = ring[(i + 1) & 3];
            buf.addVertex(x, y + r, z).setColor(cr, cg, cb, ca);
            buf.addVertex(a[0], a[1], a[2]).setColor(cr, cg, cb, ca);
            buf.addVertex(b[0], b[1], b[2]).setColor(cr, cg, cb, ca);
            buf.addVertex(x, y - r, z).setColor(cr, cg, cb, ca);
            buf.addVertex(b[0], b[1], b[2]).setColor(cr, cg, cb, ca);
            buf.addVertex(a[0], a[1], a[2]).setColor(cr, cg, cb, ca);
        }
    }

    private static Vec3 catmullRom(Vec3 p0, Vec3 p1, Vec3 p2, Vec3 p3, float t) {
        double t2 = t * t;
        double t3 = t2 * t;
        double x = 0.5D * ((2.0D * p1.x) + (-p0.x + p2.x) * t
                + (2.0D * p0.x - 5.0D * p1.x + 4.0D * p2.x - p3.x) * t2
                + (-p0.x + 3.0D * p1.x - 3.0D * p2.x + p3.x) * t3);
        double y = 0.5D * ((2.0D * p1.y) + (-p0.y + p2.y) * t
                + (2.0D * p0.y - 5.0D * p1.y + 4.0D * p2.y - p3.y) * t2
                + (-p0.y + 3.0D * p1.y - 3.0D * p2.y + p3.y) * t3);
        double z = 0.5D * ((2.0D * p1.z) + (-p0.z + p2.z) * t
                + (2.0D * p0.z - 5.0D * p1.z + 4.0D * p2.z - p3.z) * t2
                + (-p0.z + 3.0D * p1.z - 3.0D * p2.z + p3.z) * t3);
        return new Vec3(x, y, z);
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static int mixHash(int x) {
        x ^= x >>> 16;
        x *= 0x7feb352d;
        x ^= x >>> 15;
        x *= 0x846ca68b;
        x ^= x >>> 16;
        return x;
    }
}
