package com.myhd2.hd2enemies.client.ricochet;

import com.myhd2.hd2core.client.vfx.HD2VfxMesh;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.myhd2.hd2core.client.vfx.HD2VfxPipeline;
import com.myhd2.hd2core.client.vfx.HD2VfxQuality;
import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.network.RicochetVfxPayload;
import net.minecraft.Util;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterShadersEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.event.level.LevelEvent;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;

/**
 * Custom GLSL procedural ricochet VFX renderer.
 *
 * <p>Replaces vanilla {@code ELECTRIC_SPARK} / {@code CRIT} dotted lines with:
 * <ul>
 *   <li>Surface-normal-aligned incandescent carapace graze flash & starburst (no square edges).</li>
 *   <li>High-speed camera-facing glowing tracer ribbon travelling along the server-clipped
 *       reflection ray (distinguishing real deflections from non-bounced armor blocks).</li>
 *   <li>3D ballistic stretched metallic sparks with gravity, drag, and client-side block bounce.</li>
 *   <li>Secondary impact flash & sparks when the deflected round hits a block or another target.</li>
 *   <li>Isolated Selective Bloom reusing {@link BileAcidBloom}'s depth-tested 5-target pipeline.</li>
 * </ul>
 */
@EventBusSubscriber(modid = HD2Enemies.MOD_ID, value = Dist.CLIENT)
public final class RicochetVfxClient {

    private static final int MAX_ACTIVE = 96;
    private static final float GRAVITY_PER_TICK = 0.042F;
    private static final float AIR_DRAG = 0.92F;

    private static ShaderInstance ricochetShader;
    private static boolean shaderFailed;
    private static final Deque<ActiveRicochet> ACTIVE = new ArrayDeque<>();

    private RicochetVfxClient() {
    }

    private static final class Spark {
        Vec3 prevPos;
        Vec3 pos;
        Vec3 vel;
        float radius;
        float lengthScale;
        int age;
        int maxAge;
        boolean bouncedOnce;

        Spark(Vec3 pos, Vec3 vel, float radius, float lengthScale, int maxAge) {
            this.prevPos = pos;
            this.pos = pos;
            this.vel = vel;
            this.radius = radius;
            this.lengthScale = lengthScale;
            this.maxAge = maxAge;
        }

        boolean tick(ClientLevel level) {
            this.prevPos = this.pos;
            this.age++;
            if (this.age > this.maxAge) {
                return false;
            }
            Vec3 nextVel = new Vec3(
                    this.vel.x * AIR_DRAG,
                    (this.vel.y - GRAVITY_PER_TICK) * AIR_DRAG,
                    this.vel.z * AIR_DRAG);
            Vec3 nextPos = this.pos.add(nextVel);

            // Lightweight loaded-chunk block bounce so sparks skitter naturally off terrain/walls.
            BlockPos bp = BlockPos.containing(nextPos.x, nextPos.y, nextPos.z);
            if (level.hasChunkAt(bp) && !level.getBlockState(bp).getCollisionShape(level, bp).isEmpty()) {
                if (this.bouncedOnce) {
                    return false;
                }
                this.bouncedOnce = true;
                BlockPos prevBp = BlockPos.containing(this.pos.x, this.pos.y, this.pos.z);
                double vx = (bp.getX() != prevBp.getX()) ? -nextVel.x * 0.42D : nextVel.x * 0.65D;
                double vy = (bp.getY() != prevBp.getY()) ? -nextVel.y * 0.38D : nextVel.y * 0.65D;
                double vz = (bp.getZ() != prevBp.getZ()) ? -nextVel.z * 0.42D : nextVel.z * 0.65D;
                this.vel = new Vec3(vx, vy, vz);
                this.pos = this.pos.add(this.vel.scale(0.35D));
            } else {
                this.vel = nextVel;
                this.pos = nextPos;
            }
            return true;
        }

        Vec3 lerped(float pt) {
            return new Vec3(
                    prevPos.x + (pos.x - prevPos.x) * pt,
                    prevPos.y + (pos.y - prevPos.y) * pt,
                    prevPos.z + (pos.z - prevPos.z) * pt);
        }
    }

    private static final class ActiveRicochet {
        final Vec3 hitPos;
        final Vec3 normal;
        final Vec3 bounceDir;
        final Vec3 endPos;
        final double length;
        final boolean bounced;
        final boolean hitEnd;
        final int tier;
        final float maxLifeTicks;
        final float tracerArriveTicks;
        final List<Spark> sparks;
        final List<Spark> endSparks;
        boolean endTriggered;
        int ageTicks;

        ActiveRicochet(RicochetVfxPayload p) {
            this.hitPos = new Vec3(p.hitX(), p.hitY(), p.hitZ());
            this.normal = HD2VfxMesh.safeNormalize(new Vec3(p.normX(), p.normY(), p.normZ()), new Vec3(0, 1, 0));
            this.bounceDir = HD2VfxMesh.safeNormalize(new Vec3(p.bounceX(), p.bounceY(), p.bounceZ()), this.normal);
            this.endPos = new Vec3(p.endX(), p.endY(), p.endZ());
            this.length = this.hitPos.distanceTo(this.endPos);
            this.bounced = p.bounced();
            this.hitEnd = p.hitEnd() && this.bounced && this.length > 0.15D;
            this.tier = Math.clamp(p.caliberTier(), 0, 2);
            this.maxLifeTicks = this.bounced ? (12.0F + this.tier * 2.5F) : (8.0F + this.tier * 1.5F);
            // High-speed tracer head reaches endPos within 0.8..2.6 ticks (~40..130 ms).
            this.tracerArriveTicks = (float) Math.clamp(this.length / 8.5D, 0.75D, 2.6D);

            RandomSource rng = RandomSource.create(p.seed() == 0 ? Double.doubleToLongBits(p.hitX()) : p.seed());
            int qualityScale = activeQualityScale();
            int sparkCount = Math.max(3, Math.round((this.bounced ? (8 + tier * 4) : (6 + tier * 2)) * (qualityScale / 3.0F)));
            this.sparks = new ArrayList<>(sparkCount);
            this.endSparks = this.hitEnd ? new ArrayList<>(6) : List.of();

            Vec3 ref = Math.abs(this.normal.y) < 0.9D ? new Vec3(0, 1, 0) : new Vec3(1, 0, 0);
            Vec3 t1 = this.normal.cross(ref).normalize();
            Vec3 t2 = this.normal.cross(t1).normalize();
            Vec3 start = this.hitPos.add(this.normal.scale(0.05D));

            for (int i = 0; i < sparkCount; i++) {
                double ang = rng.nextDouble() * Math.PI * 2.0D;
                Vec3 tanDir = t1.scale(Math.cos(ang)).add(t2.scale(Math.sin(ang)));
                Vec3 dir;
                if (this.bounced && i < sparkCount / 2) {
                    // Tight cone hugging the true reflected direction.
                    double spread = 0.16D + rng.nextDouble() * 0.34D;
                    dir = this.bounceDir.add(tanDir.scale(spread)).add(this.normal.scale(rng.nextDouble() * 0.18D)).normalize();
                } else {
                    // Tangential carapace graze fan.
                    double lift = 0.15D + rng.nextDouble() * 0.55D;
                    dir = tanDir.scale(0.75D + rng.nextDouble() * 0.45D).add(this.normal.scale(lift)).normalize();
                }
                double speed = (0.28D + rng.nextDouble() * 0.52D) * (1.0D + tier * 0.22D);
                float r = (0.018F + rng.nextFloat() * 0.016F) * (1.0F + tier * 0.25F);
                int life = 6 + rng.nextInt(6 + tier * 2);
                this.sparks.add(new Spark(start, dir.scale(speed), r, 3.2F + rng.nextFloat() * 2.4F, life));
            }

            if (this.hitEnd) {
                int endCount = Math.max(3, Math.round((5 + tier * 2) * (qualityScale / 3.0F)));
                Vec3 backDir = this.bounceDir.scale(-1.0D);
                Vec3 eRef = Math.abs(backDir.y) < 0.9D ? new Vec3(0, 1, 0) : new Vec3(1, 0, 0);
                Vec3 e1 = backDir.cross(eRef).normalize();
                Vec3 e2 = backDir.cross(e1).normalize();
                for (int i = 0; i < endCount; i++) {
                    double ang = rng.nextDouble() * Math.PI * 2.0D;
                    Vec3 spray = backDir.scale(0.45D + rng.nextDouble() * 0.45D)
                            .add(e1.scale(Math.cos(ang) * 0.85D))
                            .add(e2.scale(Math.sin(ang) * 0.85D)).normalize();
                    double speed = 0.18D + rng.nextDouble() * 0.32D;
                    this.endSparks.add(new Spark(this.endPos, spray.scale(speed), 0.018F + tier * 0.004F, 2.8F, 5 + rng.nextInt(5)));
                }
            }
        }

        boolean tick(ClientLevel level) {
            this.ageTicks++;
            Iterator<Spark> it = this.sparks.iterator();
            while (it.hasNext()) {
                if (!it.next().tick(level)) {
                    it.remove();
                }
            }
            if (this.hitEnd && this.ageTicks >= Math.floor(this.tracerArriveTicks)) {
                if (!this.endTriggered) {
                    this.endTriggered = true;
                } else {
                    Iterator<Spark> eit = this.endSparks.iterator();
                    while (eit.hasNext()) {
                        if (!eit.next().tick(level)) {
                            eit.remove();
                        }
                    }
                }
            }
            return this.ageTicks <= this.maxLifeTicks || !this.sparks.isEmpty() || (this.endTriggered && !this.endSparks.isEmpty());
        }
    }

    @SubscribeEvent
    public static void onRegisterShaders(RegisterShadersEvent event) {
        ricochetShader = null;
        shaderFailed = false;
        try {
            event.registerShader(new ShaderInstance(
                    event.getResourceProvider(),
                    ResourceLocation.fromNamespaceAndPath(HD2Enemies.MOD_ID, "ricochet_vfx"),
                    DefaultVertexFormat.POSITION_TEX_COLOR), shader -> ricochetShader = shader);
        } catch (IOException | RuntimeException ex) {
            shaderFailed = true;
            HD2Enemies.logger().warn("[HD2Enemies] ricochet_vfx shader failed to load; using fallback", ex);
        }
    }

    public static void accept(RicochetVfxPayload payload) {
        if (payload == null) return;
        while (ACTIVE.size() >= MAX_ACTIVE) {
            ACTIVE.pollFirst();
        }
        ACTIVE.addLast(new ActiveRicochet(payload));
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        if (ACTIVE.isEmpty()) return;
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) {
            ACTIVE.clear();
            return;
        }
        Iterator<ActiveRicochet> it = ACTIVE.iterator();
        while (it.hasNext()) {
            if (!it.next().tick(level)) {
                it.remove();
            }
        }
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        ACTIVE.clear();
    }

    @SubscribeEvent
    public static void onWorldUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ClientLevel) {
            ACTIVE.clear();
        }
    }

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL || ACTIVE.isEmpty()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;

        Camera cam = event.getCamera();
        Vec3 camPos = cam.getPosition();
        Vec3 camRight = new Vec3(cam.getLeftVector()).scale(-1.0D);
        Vec3 camUp = new Vec3(cam.getUpVector());
        float pt = event.getPartialTick().getGameTimeDeltaPartialTick(true);
        float timeSec = (Util.getMillis() % 1_000_000L) * 0.001F;
        boolean lowQuality = activeQualityScale() <= 1;

        var mvStack = RenderSystem.getModelViewStack();
        mvStack.pushMatrix();
        try {
            mvStack.mul(event.getModelViewMatrix());
            RenderSystem.applyModelViewMatrix();

            RenderSystem.enableDepthTest();
            RenderSystem.depthMask(false);
            RenderSystem.disableCull();
            RenderSystem.enableBlend();

            ShaderInstance shader = shaderFailed ? null : ricochetShader;
            if (shader != null) {
                // Pass 1: Soft graze vapor wisps (alpha blend, non-bloomed).
                RenderSystem.defaultBlendFunc();
                drawWithShader(shader, timeSec, 1.0F, 3.0F, buf -> {
                    for (ActiveRicochet r : ACTIVE) {
                        emitVapor(buf, r, camPos, camRight, camUp, pt);
                    }
                });

                // Pass 2: Incandescent graze flash, high-speed tracer ribbon, 3D sparks, secondary hits (additive).
                RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE);
                Runnable emissivePass = () -> {
                    drawWithShader(shader, timeSec, 1.45F, 0.0F, buf -> {
                        for (ActiveRicochet r : ACTIVE) {
                            emitImpactFlashes(buf, r, camPos, camRight, camUp, pt);
                        }
                    });
                    drawWithShader(shader, timeSec, 1.40F, 1.0F, buf -> {
                        for (ActiveRicochet r : ACTIVE) {
                            emitTracerRibbon(buf, r, camPos, pt);
                        }
                    });
                    drawWithShader(shader, timeSec, 1.35F, 2.0F, buf -> {
                        for (ActiveRicochet r : ACTIVE) {
                            emitSparks(buf, r, camPos, pt);
                        }
                    });
                };
                emissivePass.run();

                // Pass 3: Submit emissive metallic core & sparks to HD2Core's batched Selective Bloom.
                if (!lowQuality) {
                    HD2VfxPipeline.submitEmissive(emissivePass, 1.05F);
                }
            } else {
                RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE);
                RenderSystem.setShader(GameRenderer::getPositionColorShader);
                drawFallback(camPos, pt);
            }
        } finally {
            RenderSystem.depthMask(true);
            RenderSystem.enableCull();
            RenderSystem.defaultBlendFunc();
            mvStack.popMatrix();
            RenderSystem.applyModelViewMatrix();
        }
    }

    private interface Emitter {
        void emit(BufferBuilder buf);
    }

    private static void drawWithShader(ShaderInstance shader, float timeSec, float intensity, float mode, Emitter emitter) {
        RenderSystem.setShader(() -> shader);
        shader.safeGetUniform("RicochetParams").set(timeSec, intensity, mode, 0.0F);
        BufferBuilder buf = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_TEX_COLOR);
        emitter.emit(buf);
        var built = buf.build();
        if (built != null) {
            BufferUploader.drawWithShader(built);
        }
    }

    private static void emitImpactFlashes(BufferBuilder buf, ActiveRicochet r, Vec3 camPos,
                                          Vec3 camRight, Vec3 camUp, float pt) {
        float age = r.ageTicks + pt;
        float flashLife = 3.2F + r.tier * 0.8F;
        if (age <= flashLife) {
            float u = Math.clamp(age / flashLife, 0.0F, 1.0F);
            float alpha = (1.0F - u * u);
            float baseSize = (r.bounced ? 0.44F : 0.34F) * (1.0F + r.tier * 0.32F) * (0.65F + 0.55F * u);
            Vec3 pos = r.hitPos.add(r.normal.scale(0.06D)).subtract(camPos);

            // Camera-facing bright starburst core.
            HD2VfxMesh.emitBillboard(buf, pos, camRight, camUp, baseSize, 1.0F, 0.96F, 0.82F, alpha);

            // Surface-normal-aligned grazing scorch flare on the armor plate.
            Vec3 ref = Math.abs(r.normal.y) < 0.9D ? new Vec3(0, 1, 0) : new Vec3(1, 0, 0);
            Vec3 t1 = r.normal.cross(ref).normalize();
            Vec3 t2 = r.normal.cross(t1).normalize();
            HD2VfxMesh.emitQuadOriented(buf, pos, t1.scale(baseSize * 1.15F), t2.scale(baseSize * 1.15F),
                    1.0F, 0.78F, 0.34F, alpha * 0.78F);
        }

        // Secondary impact flash at endPos when the ricochet struck a wall or second enemy.
        if (r.hitEnd && age >= r.tracerArriveTicks) {
            float endAge = age - r.tracerArriveTicks;
            float endLife = 3.0F + r.tier * 0.6F;
            if (endAge <= endLife) {
                float u = Math.clamp(endAge / endLife, 0.0F, 1.0F);
                float alpha = (1.0F - u * u) * 0.92F;
                float size = (0.30F + r.tier * 0.10F) * (0.6F + 0.5F * u);
                HD2VfxMesh.emitBillboard(buf, r.endPos.subtract(camPos), camRight, camUp, size, 1.0F, 0.88F, 0.55F, alpha);
            }
        }
    }

    private static void emitTracerRibbon(BufferBuilder buf, ActiveRicochet r, Vec3 camPos, float pt) {
        if (!r.bounced || r.length < 0.08D) {
            return;
        }
        float age = r.ageTicks + pt;
        float ribbonLife = 5.5F + r.tier * 1.5F;
        if (age > ribbonLife) {
            return;
        }

        // Fast-advancing head fraction [0 -> 1] followed by smoothly catching-up tail [0 -> 1].
        float headT = Math.clamp(age / Math.max(0.45F, r.tracerArriveTicks), 0.0F, 1.0F);
        float tailDelay = r.tracerArriveTicks * 0.32F;
        float tailT = Math.clamp((age - tailDelay) / Math.max(1.0F, ribbonLife - tailDelay), 0.0F, 1.0F);
        tailT = tailT * tailT;
        if (headT - tailT < 0.015F) {
            return;
        }

        float lifeAlpha = 1.0F - Math.clamp((age - r.tracerArriveTicks * 0.5F) / Math.max(1.0F, ribbonLife), 0.0F, 1.0F);
        lifeAlpha = lifeAlpha * lifeAlpha * 0.98F;
        if (lifeAlpha < 0.02F) {
            return;
        }

        Vec3 pTail = r.hitPos.lerp(r.endPos, tailT);
        Vec3 pHead = r.hitPos.lerp(r.endPos, headT);
        Vec3 axis = pHead.subtract(pTail);
        double segLen = axis.length();
        if (segLen < 0.03D) {
            return;
        }
        Vec3 dir = axis.scale(1.0D / segLen);

        // Camera-facing ribbon width scaled by caliber tier (never a thick cartoonish beam).
        float baseWidth = (0.042F + r.tier * 0.022F) * (0.75F + 0.35F * lifeAlpha);
        int segs = 6;
        Vec3 prevL = null, prevR = null;
        float prevV = 0.0F;
        for (int i = 0; i <= segs; i++) {
            float v = i / (float) segs;
            Vec3 wPos = pTail.lerp(pHead, v);
            Vec3 rel = wPos.subtract(camPos);
            Vec3 toCam = rel.lengthSqr() > 1.0E-6D ? rel.normalize().scale(-1.0D) : new Vec3(0, 1, 0);
            Vec3 side = dir.cross(toCam);
            if (side.lengthSqr() < 1.0E-6D) {
                Vec3 ref = Math.abs(dir.y) < 0.9D ? new Vec3(0, 1, 0) : new Vec3(1, 0, 0);
                side = dir.cross(ref);
            }
            side = side.normalize();
            // Taper tail thin and slightly flare leading head.
            float w = baseWidth * (0.28F + 0.82F * (float) Math.sqrt(v));
            Vec3 left = rel.subtract(side.scale(w));
            Vec3 right = rel.add(side.scale(w));

            if (prevL != null) {
                HD2VfxMesh.emitQuad(buf, prevL, 0.0F, prevV, prevR, 1.0F, prevV, right, 1.0F, v, left, 0.0F, v,
                        1.0F, 0.92F, 0.68F, lifeAlpha);
            }
            prevL = left;
            prevR = right;
            prevV = v;
        }
    }

    private static void emitSparks(BufferBuilder buf, ActiveRicochet r, Vec3 camPos, float pt) {
        emitSparkList(buf, r.sparks, camPos, pt);
        if (r.endTriggered) {
            emitSparkList(buf, r.endSparks, camPos, pt);
        }
    }

    private static void emitSparkList(BufferBuilder buf, List<Spark> list, Vec3 camPos, float pt) {
        for (Spark s : list) {
            float u = Math.clamp((s.age + pt) / (float) s.maxAge, 0.0F, 1.0F);
            float alpha = 1.0F - u * u;
            if (alpha < 0.02F) continue;
            double centerX = (s.prevPos.x + (s.pos.x - s.prevPos.x) * pt) - camPos.x;
            double centerY = (s.prevPos.y + (s.pos.y - s.prevPos.y) * pt) - camPos.y;
            double centerZ = (s.prevPos.z + (s.pos.z - s.prevPos.z) * pt) - camPos.z;
            double spd = s.vel.length();
            float rad = s.radius * (1.0F - 0.35F * u);
            float halfLen = Math.max(rad * 2.5F, (float) Math.min(0.45D, spd * s.lengthScale * 0.22D));
            HD2VfxMesh.emitSpindleEx(buf, centerX, centerY, centerZ, s.vel.x, s.vel.y, s.vel.z,
                    rad, halfLen, 1.4D, 1.0F, 0.94F, 0.72F, alpha, 1.0F, 0.85F, 0.55F, alpha * 0.7F);
        }
    }

    private static void emitVapor(BufferBuilder buf, ActiveRicochet r, Vec3 camPos,
                                  Vec3 camRight, Vec3 camUp, float pt) {
        float age = r.ageTicks + pt;
        float life = 9.0F + r.tier * 2.0F;
        if (age > life) return;
        float u = Math.clamp(age / life, 0.0F, 1.0F);
        float alpha = (float) Math.sin(Math.min(1.0F, u * 4.0F) * (Math.PI * 0.5D)) * (1.0F - u) * 0.34F;
        if (alpha < 0.015F) return;
        float size = (0.28F + r.tier * 0.12F) * (0.65F + 1.15F * u);
        Vec3 pos = r.hitPos.add(r.normal.scale(0.08D + u * 0.22D)).add(0.0D, u * 0.18D, 0.0D).subtract(camPos);
        HD2VfxMesh.emitBillboard(buf, pos, camRight, camUp, size, 0.92F, 0.88F, 0.82F, alpha);
    }

    private static void drawFallback(Vec3 camPos, float pt) {
        BufferBuilder buf = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);
        for (ActiveRicochet r : ACTIVE) {
            if (!r.bounced || r.length < 0.08D) continue;
            float age = r.ageTicks + pt;
            if (age > 5.0F) continue;
            float alpha = 1.0F - age / 5.0F;
            Vec3 a = r.hitPos.subtract(camPos);
            Vec3 b = r.endPos.subtract(camPos);
            Vec3 d = b.subtract(a).normalize();
            Vec3 s = d.cross(Math.abs(d.y) < 0.9D ? new Vec3(0, 1, 0) : new Vec3(1, 0, 0)).normalize().scale(0.04D);
            buf.addVertex((float) (a.x - s.x), (float) (a.y - s.y), (float) (a.z - s.z)).setColor(1.0F, 0.9F, 0.4F, alpha);
            buf.addVertex((float) (a.x + s.x), (float) (a.y + s.y), (float) (a.z + s.z)).setColor(1.0F, 0.9F, 0.4F, alpha);
            buf.addVertex((float) (b.x + s.x), (float) (b.y + s.y), (float) (b.z + s.z)).setColor(1.0F, 0.95F, 0.8F, alpha);
            buf.addVertex((float) (a.x - s.x), (float) (a.y - s.y), (float) (a.z - s.z)).setColor(1.0F, 0.9F, 0.4F, alpha);
            buf.addVertex((float) (b.x + s.x), (float) (b.y + s.y), (float) (b.z + s.z)).setColor(1.0F, 0.95F, 0.8F, alpha);
            buf.addVertex((float) (b.x - s.x), (float) (b.y - s.y), (float) (b.z - s.z)).setColor(1.0F, 0.95F, 0.8F, alpha);
        }
        var built = buf.build();
        if (built != null) {
            BufferUploader.drawWithShader(built);
        }
    }

    private static int activeQualityScale() {
        return switch (HD2VfxQuality.current()) {
            case LOW -> 1;
            case MEDIUM -> 2;
            case HIGH -> 3;
        };
    }

}
