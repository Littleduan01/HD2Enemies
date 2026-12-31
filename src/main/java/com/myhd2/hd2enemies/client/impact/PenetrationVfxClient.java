package com.myhd2.hd2enemies.client.impact;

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
import com.myhd2.hd2enemies.network.PenetrationVfxPayload;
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
import net.neoforged.api.distmarker.OnlyIn;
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
 * Custom GLSL armor-penetration & Terminid impact VFX renderer integrated into {@link HD2VfxPipeline}.
 *
 * <p>Provides unmistakable instant visual feedback distinct from gold/white ricochet deflections:
 * <ul>
 *   <li><b>Full armor penetration ({@code AP > AV}, {@code AV >= 2})</b>: intense white-orange/crimson
 *       entry punch flash, expanding surface-aligned fracture shock-ring, superheated AP spall sparks,
 *       tumbling dark chitin armor chips, pressurized luminescent yellow-green Terminid ichor burst,
 *       and micro screen-space punch refraction for heavy anti-tank rounds ({@code AP >= 5}).</li>
 *   <li><b>Matched armor penetration ({@code AP == AV}, 65%)</b>: tight silver-amber entry flash,
 *       compact stress ring, short AP grind sparks, and moderate ichor spray.</li>
 *   <li><b>Soft flesh / weakpoint hit ({@code AV <= 1})</b>: crisp entry flash + rich pressurized
 *       3D yellow-green Terminid ichor droplets and translucent bio-mist (no vanilla flame puffs).</li>
 *   <li><b>Armor plate shatter / limb sever ({@code partBroke})</b>: amplified breach shock-ring,
 *       chitin armor shatter cloud, glowing internal ichor eruption, and shared Selective Bloom surge.</li>
 * </ul>
 */
@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(modid = HD2Enemies.MOD_ID, value = Dist.CLIENT)
public final class PenetrationVfxClient {

    private static final int MAX_ACTIVE = 96;
    private static final float SPARK_GRAVITY = 0.040F;
    private static final float ICHOR_GRAVITY = 0.064F;
    private static final float SHARD_GRAVITY = 0.058F;
    private static final float AIR_DRAG = 0.92F;

    private static ShaderInstance penetrationShader;
    private static boolean shaderFailed;
    private static final Deque<ActivePenetration> ACTIVE = new ArrayDeque<>();

    private PenetrationVfxClient() {
    }

    private static final class BallisticNode {
        Vec3 prevPos;
        Vec3 pos;
        Vec3 vel;
        final float radius;
        final float stretch;
        final float gravity;
        final float spin;
        final float spinPhase;
        int age;
        final int maxAge;
        boolean bouncedOnce;

        BallisticNode(Vec3 pos, Vec3 vel, float radius, float stretch, float gravity,
                      float spin, float spinPhase, int maxAge) {
            this.prevPos = pos;
            this.pos = pos;
            this.vel = vel;
            this.radius = radius;
            this.stretch = stretch;
            this.gravity = gravity;
            this.spin = spin;
            this.spinPhase = spinPhase;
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
                    (this.vel.y - this.gravity) * AIR_DRAG,
                    this.vel.z * AIR_DRAG);
            Vec3 nextPos = this.pos.add(nextVel);

            BlockPos bp = BlockPos.containing(nextPos.x, nextPos.y, nextPos.z);
            if (level.hasChunkAt(bp) && !level.getBlockState(bp).getCollisionShape(level, bp).isEmpty()) {
                if (this.bouncedOnce) {
                    return false;
                }
                this.bouncedOnce = true;
                BlockPos prevBp = BlockPos.containing(this.pos.x, this.pos.y, this.pos.z);
                double vx = (bp.getX() != prevBp.getX()) ? -nextVel.x * 0.34D : nextVel.x * 0.56D;
                double vy = (bp.getY() != prevBp.getY()) ? -nextVel.y * 0.28D : nextVel.y * 0.56D;
                double vz = (bp.getZ() != prevBp.getZ()) ? -nextVel.z * 0.34D : nextVel.z * 0.56D;
                this.vel = new Vec3(vx, vy, vz);
                this.pos = this.pos.add(this.vel.scale(0.30D));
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

    private static final class ActivePenetration {
        final Vec3 hitPos;
        final Vec3 inDir;
        final Vec3 normal;
        final Vec3 outSprayDir;
        final boolean fullPen;
        final boolean armored;
        final boolean partBroke;
        final boolean gibbed;
        final int tier;
        final int armorLevel;
        final float maxLifeTicks;
        final List<BallisticNode> spallSparks;
        final List<BallisticNode> ichorDrops;
        final List<BallisticNode> chitinShards;
        int ageTicks;

        ActivePenetration(PenetrationVfxPayload p) {
            this.hitPos = new Vec3(p.hitX(), p.hitY(), p.hitZ());
            this.inDir = HD2VfxMesh.safeNormalize(new Vec3(p.inX(), p.inY(), p.inZ()), new Vec3(0, -1, 0));
            this.normal = HD2VfxMesh.safeNormalize(new Vec3(p.normX(), p.normY(), p.normZ()), this.inDir.scale(-1.0D));
            // Outward spray blends surface normal with bullet rebound axis so blood/spall always flies into open air.
            Vec3 back = this.inDir.scale(-1.0D);
            this.outSprayDir = HD2VfxMesh.safeNormalize(this.normal.scale(0.65D).add(back.scale(0.35D)), this.normal);
            this.fullPen = p.fullPen();
            this.armored = p.armored();
            this.partBroke = p.partBroke();
            this.gibbed = p.gibbed();
            this.tier = Math.clamp(p.caliberTier(), 0, 2);
            this.armorLevel = Math.clamp(p.armorLevel(), 0, 10);
            this.maxLifeTicks = (this.partBroke || this.gibbed) ? 16.0F : (10.0F + this.tier * 2.5F);

            RandomSource rng = RandomSource.create(p.seed() == 0 ? Double.doubleToLongBits(p.hitX()) : p.seed());
            float qMul = activeQualityScale() / 3.0F;

            Vec3 ref = Math.abs(this.outSprayDir.y) < 0.9D ? new Vec3(0, 1, 0) : new Vec3(1, 0, 0);
            Vec3 t1 = this.outSprayDir.cross(ref).normalize();
            Vec3 t2 = this.outSprayDir.cross(t1).normalize();
            Vec3 start = this.hitPos.add(this.normal.scale(0.05D));

            // 1. Armor-piercing spall sparks: STRICTLY ONLY on heavy/medium hard armor (AV >= 3)!
            // Soft bugs (Scavenger AV0, Warrior AV0-2, exposed flesh) NEVER throw metallic steel sparks.
            int spallBase = this.armored
                    ? (this.fullPen ? (8 + tier * 5) : (5 + tier * 3)) + (this.partBroke ? 6 : 0)
                    : 0;
            int spallCount = spallBase <= 0 ? 0 : Math.max(2, Math.round(spallBase * qMul));
            this.spallSparks = spallCount == 0 ? List.of() : new ArrayList<>(spallCount);
            for (int i = 0; i < spallCount; i++) {
                double ang = rng.nextDouble() * Math.PI * 2.0D;
                Vec3 tan = t1.scale(Math.cos(ang)).add(t2.scale(Math.sin(ang)));
                double cone = this.fullPen ? (0.28D + rng.nextDouble() * 0.65D) : (0.45D + rng.nextDouble() * 0.70D);
                Vec3 dir = this.outSprayDir.scale(0.70D + rng.nextDouble() * 0.55D)
                        .add(tan.scale(cone)).normalize();
                double speed = (0.24D + rng.nextDouble() * 0.44D)
                        * (1.0D + tier * 0.24D) * (this.partBroke ? 1.25D : 1.0D);
                float r = (0.016F + rng.nextFloat() * 0.015F) * (1.0F + tier * 0.26F);
                int life = 5 + rng.nextInt(5 + tier * 2);
                this.spallSparks.add(new BallisticNode(
                        start, dir.scale(speed), r, 3.0F + rng.nextFloat() * 2.4F,
                        SPARK_GRAVITY, 0.0F, 0.0F, life));
            }

            // 2. Heavy dark viscous Terminid blood/hemolymph globs & sticky droplets (stronger on full pen, flesh, or break).
            int ichorBase = this.fullPen
                    ? (this.armored ? (8 + tier * 3) : (12 + tier * 3))
                    : (6 + tier * 2);
            if (this.partBroke) ichorBase += 9;
            if (this.gibbed) ichorBase += 12;
            int ichorCount = Math.max(4, Math.round(ichorBase * qMul));
            this.ichorDrops = new ArrayList<>(ichorCount);
            for (int i = 0; i < ichorCount; i++) {
                double ang = rng.nextDouble() * Math.PI * 2.0D;
                Vec3 tan = t1.scale(Math.cos(ang)).add(t2.scale(Math.sin(ang)));
                // Heavy sticky spray cone with varied glob weights and organic arc.
                double spread = 0.24D + rng.nextDouble() * 0.88D;
                Vec3 dir = this.outSprayDir.scale(0.55D + rng.nextDouble() * 0.60D)
                        .add(tan.scale(spread))
                        .add(0.0D, 0.16D + rng.nextDouble() * 0.24D, 0.0D).normalize();
                double speed = (0.14D + rng.nextDouble() * 0.26D)
                        * (this.fullPen ? 1.10D : 0.85D) * (this.partBroke ? 1.28D : 1.0D);
                float r = (0.034F + rng.nextFloat() * 0.034F)
                        * (1.0F + tier * 0.14F) * (this.partBroke ? 1.26F : 1.0F);
                int life = 9 + rng.nextInt(8 + (this.partBroke ? 6 : 0));
                this.ichorDrops.add(new BallisticNode(
                        start, dir.scale(speed), r, 1.8F + rng.nextFloat() * 2.0F,
                        ICHOR_GRAVITY, 0.0F, 0.0F, life));
            }

            // 3. Tumbling angular dark chitin armor shards (only on hard armor AV >= 3, or limb/plate shatter).
            int shardBase = this.armored
                    ? (this.partBroke ? (10 + tier * 3) : (this.fullPen ? (4 + tier * 2) : 2))
                    : (this.partBroke ? 4 : 0);
            int shardCount = shardBase <= 0 ? 0 : Math.max(2, Math.round(shardBase * qMul));
            this.chitinShards = shardCount == 0 ? List.of() : new ArrayList<>(shardCount);
            for (int i = 0; i < shardCount; i++) {
                double ang = rng.nextDouble() * Math.PI * 2.0D;
                Vec3 tan = t1.scale(Math.cos(ang)).add(t2.scale(Math.sin(ang)));
                Vec3 dir = this.outSprayDir.scale(0.45D + rng.nextDouble() * 0.55D)
                        .add(tan.scale(0.55D + rng.nextDouble() * 0.75D))
                        .add(0.0D, 0.18D + rng.nextDouble() * 0.30D, 0.0D).normalize();
                double speed = (0.14D + rng.nextDouble() * 0.26D) * (this.partBroke ? 1.35D : 1.0D);
                float r = (0.048F + rng.nextFloat() * 0.046F) * (this.partBroke ? 1.45F : 1.0F);
                int life = 9 + rng.nextInt(8 + (this.partBroke ? 5 : 0));
                float spin = (rng.nextBoolean() ? 1.0F : -1.0F) * (0.28F + rng.nextFloat() * 0.42F);
                this.chitinShards.add(new BallisticNode(
                        start, dir.scale(speed), r, 1.0F,
                        SHARD_GRAVITY, spin, rng.nextFloat() * 6.283F, life));
            }
        }

        boolean tick(ClientLevel level) {
            this.ageTicks++;
            tickList(this.spallSparks, level);
            tickList(this.ichorDrops, level);
            tickList(this.chitinShards, level);
            return this.ageTicks <= this.maxLifeTicks
                    || !this.spallSparks.isEmpty()
                    || !this.ichorDrops.isEmpty()
                    || !this.chitinShards.isEmpty();
        }

        private static void tickList(List<BallisticNode> list, ClientLevel level) {
            Iterator<BallisticNode> it = list.iterator();
            while (it.hasNext()) {
                if (!it.next().tick(level)) {
                    it.remove();
                }
            }
        }
    }

    @SubscribeEvent
    public static void onRegisterShaders(RegisterShadersEvent event) {
        penetrationShader = null;
        shaderFailed = false;
        try {
            event.registerShader(new ShaderInstance(
                    event.getResourceProvider(),
                    ResourceLocation.fromNamespaceAndPath(HD2Enemies.MOD_ID, "penetration_vfx"),
                    DefaultVertexFormat.POSITION_TEX_COLOR), shader -> penetrationShader = shader);
        } catch (IOException | RuntimeException ex) {
            shaderFailed = true;
            HD2Enemies.logger().warn("[HD2Enemies] penetration_vfx shader failed to load; using fallback", ex);
        }
    }

    public static void accept(PenetrationVfxPayload payload) {
        if (payload == null) return;
        while (ACTIVE.size() >= MAX_ACTIVE) {
            ACTIVE.pollFirst();
        }
        ACTIVE.addLast(new ActivePenetration(payload));
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        if (ACTIVE.isEmpty()) return;
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) {
            ACTIVE.clear();
            return;
        }
        Iterator<ActivePenetration> it = ACTIVE.iterator();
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

            ShaderInstance shader = shaderFailed ? null : penetrationShader;
            if (shader != null) {
                // Pass 1 (Alpha blend, NON-BLOOMED): Dark viscous Terminid blood mist, wet dark splatter,
                // heavy viscous 3D blood globs/strands, and tumbling chitin armor shards.
                RenderSystem.defaultBlendFunc();
                drawWithShader(shader, timeSec, 1.0F, 5.0F, 0.0F, buf -> {
                    for (ActivePenetration p : ACTIVE) {
                        emitBioMist(buf, p, camPos, camRight, camUp, pt);
                    }
                });
                drawWithShader(shader, timeSec, 1.0F, 0.0F, 1.0F, buf -> {
                    for (ActivePenetration p : ACTIVE) {
                        if (!p.armored) {
                            emitSoftEntrySplash(buf, p, camPos, camRight, camUp, pt);
                        }
                    }
                });
                drawWithShader(shader, timeSec, 1.0F, 3.0F, 0.0F, buf -> {
                    for (ActivePenetration p : ACTIVE) {
                        emitIchorStreaks(buf, p, camPos, pt);
                    }
                });
                drawWithShader(shader, timeSec, 1.0F, 4.0F, 0.85F, buf -> {
                    for (ActivePenetration p : ACTIVE) {
                        if (p.armored) {
                            emitChitinShards(buf, p, camPos, camRight, camUp, pt);
                        }
                    }
                });
                drawWithShader(shader, timeSec, 1.0F, 4.0F, 0.0F, buf -> {
                    for (ActivePenetration p : ACTIVE) {
                        if (!p.armored) {
                            emitChitinShards(buf, p, camPos, camRight, camUp, pt);
                        }
                    }
                });

                // Pass 2 (Additive emissive, ONLY for heavy-armor metal penetrations AV >= 3):
                // Heavy-armor punch flash, surface armor shock-ring, and hot AP spall sparks.
                RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE);
                Runnable emissivePass = () -> {
                    drawWithShader(shader, timeSec, 1.40F, 0.0F, 0.0F, buf -> {
                        for (ActivePenetration p : ACTIVE) {
                            if (p.armored) {
                                emitEntryFlashes(buf, p, camPos, camRight, camUp, pt);
                            }
                        }
                    });
                    drawWithShader(shader, timeSec, 1.35F, 1.0F, 0.5F, buf -> {
                        for (ActivePenetration p : ACTIVE) {
                            emitPunchRings(buf, p, camPos, pt);
                        }
                    });
                    drawWithShader(shader, timeSec, 1.35F, 2.0F, 0.0F, buf -> {
                        for (ActivePenetration p : ACTIVE) {
                            emitSpallSparks(buf, p, camPos, pt);
                        }
                    });
                };
                emissivePass.run();

                // Pass 3: Submit ONLY heavy-armor hot emissive bursts to HD2Core batched Selective Bloom.
                if (!lowQuality) {
                    HD2VfxPipeline.submitEmissive(emissivePass, 0.96F);
                    submitHeavyPunchShockwaves(pt);
                }
            } else {
                RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE);
                RenderSystem.setShader(GameRenderer::getPositionColorShader);
                drawFallback(camPos, camRight, camUp, pt);
            }
        } finally {
            RenderSystem.depthMask(true);
            RenderSystem.enableCull();
            RenderSystem.defaultBlendFunc();
            mvStack.popMatrix();
            RenderSystem.applyModelViewMatrix();
        }
    }

    private static void submitHeavyPunchShockwaves(float pt) {
        for (ActivePenetration p : ACTIVE) {
            boolean heavyBreak = p.armored && (p.partBroke || p.gibbed);
            boolean heavyApPunch = p.fullPen && p.armored && p.tier >= 2;
            if (!heavyBreak && !heavyApPunch) {
                continue;
            }
            float age = p.ageTicks + pt;
            float life = heavyBreak ? 5.5F : 4.0F;
            if (age > life) {
                continue;
            }
            float u = Math.clamp(age / life, 0.0F, 1.0F);
            float maxR = heavyBreak ? (1.85F + p.tier * 0.45F) : 1.35F;
            float radius = maxR * (0.20F + 0.80F * (float) Math.sqrt(u));
            float strength = (1.0F - u) * (1.0F - u) * (heavyBreak ? 0.022F : 0.015F);
            float rCol = heavyBreak ? 0.85F : 1.00F;
            float gCol = heavyBreak ? 0.98F : 0.52F;
            float bCol = heavyBreak ? 0.30F : 0.20F;
            HD2VfxPipeline.submitShockwave(
                    p.hitPos, radius, radius * 0.32F, strength,
                    0.35F, (1.0F - u) * 0.38F, rCol, gCol, bCol, heavyBreak);
        }
    }

    private interface Emitter {
        void emit(BufferBuilder buf);
    }

    private static void drawWithShader(ShaderInstance shader, float timeSec, float intensity,
                                       float mode, float extra, Emitter emitter) {
        RenderSystem.setShader(() -> shader);
        shader.safeGetUniform("PenParams").set(timeSec, intensity, mode, extra);
        BufferBuilder buf = Tesselator.getInstance().begin(
                VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_TEX_COLOR);
        emitter.emit(buf);
        var built = buf.build();
        if (built != null) {
            BufferUploader.drawWithShader(built);
        }
    }

    /** Dark viscous organic blood/hemolymph splash for unarmored/light bugs (AV <= 2) — zero metallic flash, zero fluorescent glow. */
    private static void emitSoftEntrySplash(BufferBuilder buf, ActivePenetration p, Vec3 camPos,
                                            Vec3 camRight, Vec3 camUp, float pt) {
        float age = p.ageTicks + pt;
        float life = (p.partBroke || p.gibbed) ? 5.2F : 3.6F;
        if (age > life) return;
        float u = Math.clamp(age / life, 0.0F, 1.0F);
        float alpha = (1.0F - u * u) * 0.92F;
        float size = (p.partBroke || p.gibbed ? 0.38F : 0.25F) * (0.58F + 0.68F * u);
        Vec3 pos = p.hitPos.add(p.normal.scale(0.05D)).subtract(camPos);
        // Dark murky olive-green viscous gore tint (non-emissive).
        HD2VfxMesh.emitBillboard(buf, pos, camRight, camUp, size, 0.16F, 0.23F, 0.06F, alpha);
    }

    private static void emitEntryFlashes(BufferBuilder buf, ActivePenetration p, Vec3 camPos,
                                         Vec3 camRight, Vec3 camUp, float pt) {
        if (!p.armored) return;
        float age = p.ageTicks + pt;
        float life = (p.partBroke ? 4.8F : 3.0F) + p.tier * 0.8F;
        if (age > life) return;

        float u = Math.clamp(age / life, 0.0F, 1.0F);
        float alpha = (1.0F - u * u);
        float baseSize = 0.38F
                * (1.0F + p.tier * 0.36F)
                * (p.partBroke ? 1.55F : (p.fullPen ? 1.15F : 0.85F))
                * (0.55F + 0.65F * u);
        Vec3 pos = p.hitPos.add(p.normal.scale(0.05D)).subtract(camPos);

        // Distinct heavy-armor color coding vs golden ricochet:
        // - Full AP armor punch: incandescent crimson-orange rim + white core
        // - Matched AP==AV (65%): tight crisp silver-white/pale-amber punch
        float r = p.fullPen ? 1.00F : 0.94F;
        float g = p.fullPen ? 0.44F : 0.92F;
        float b = p.fullPen ? 0.16F : 0.82F;
        HD2VfxMesh.emitBillboard(buf, pos, camRight, camUp, baseSize, r, g, b, alpha);

        if (p.fullPen || p.partBroke) {
            Vec3 ref = Math.abs(p.normal.y) < 0.9D ? new Vec3(0, 1, 0) : new Vec3(1, 0, 0);
            Vec3 t1 = p.normal.cross(ref).normalize();
            Vec3 t2 = p.normal.cross(t1).normalize();
            HD2VfxMesh.emitQuadOriented(buf, pos, t1.scale(baseSize * 1.10F), t2.scale(baseSize * 1.10F),
                    1.00F, p.fullPen ? 0.36F : 0.86F, p.fullPen ? 0.12F : 0.72F, alpha * 0.72F);
        }
    }

    private static void emitPunchRings(BufferBuilder buf, ActivePenetration p, Vec3 camPos, float pt) {
        // Crisp surface-aligned shock-ring STRICTLY for hard armor penetrations (AV >= 3)!
        if (!p.armored) {
            return;
        }
        float age = p.ageTicks + pt;
        float life = (p.partBroke ? 6.5F : 4.2F) + p.tier * 1.0F;
        if (age > life) return;

        float u = Math.clamp(age / life, 0.0F, 1.0F);
        float ease = 1.0F - (1.0F - u) * (1.0F - u);
        float maxRadius = (p.partBroke ? 1.15F : (p.fullPen ? 0.62F : 0.44F)) * (1.0F + p.tier * 0.34F);
        float radius = maxRadius * (0.20F + 0.80F * ease);
        float alpha = (1.0F - u) * (1.0F - u * 0.55F) * (p.partBroke ? 0.98F : 0.88F);

        Vec3 pos = p.hitPos.add(p.normal.scale(0.06D + ease * 0.08D)).subtract(camPos);
        Vec3 ref = Math.abs(p.normal.y) < 0.9D ? new Vec3(0, 1, 0) : new Vec3(1, 0, 0);
        Vec3 t1 = p.normal.cross(ref).normalize();
        Vec3 t2 = p.normal.cross(t1).normalize();

        float r, g, b;
        if (p.partBroke) {
            r = 0.88F; g = 1.00F; b = 0.36F;
        } else if (p.fullPen) {
            r = 1.00F; g = 0.48F; b = 0.18F;
        } else {
            r = 0.92F; g = 0.95F; b = 0.98F;
        }
        HD2VfxMesh.emitQuadOriented(buf, pos, t1.scale(radius), t2.scale(radius), r, g, b, alpha);
    }

    private static void emitSpallSparks(BufferBuilder buf, ActivePenetration p, Vec3 camPos, float pt) {
        if (p.spallSparks.isEmpty()) return;
        float r = p.fullPen ? 1.00F : 0.94F;
        float g = p.fullPen ? 0.52F : 0.88F;
        float b = p.fullPen ? 0.18F : 0.70F;
        emitStretchedNodes(buf, p.spallSparks, camPos, pt, r, g, b, 0.42D);
    }

    private static void emitIchorStreaks(BufferBuilder buf, ActivePenetration p, Vec3 camPos, float pt) {
        if (p.ichorDrops.isEmpty()) return;
        // Dark viscous Terminid hemolymph globs (alpha-blended, zero bloom).
        emitStretchedNodes(buf, p.ichorDrops, camPos, pt, 0.92F, 0.95F, 0.85F, 0.28D);
    }

    private static void emitStretchedNodes(BufferBuilder buf, List<BallisticNode> list, Vec3 camPos,
                                           float pt, float rCol, float gCol, float bCol, double maxLen) {
        for (BallisticNode s : list) {
            float u = Math.clamp((s.age + pt) / (float) s.maxAge, 0.0F, 1.0F);
            float alpha = 1.0F - u * u;
            if (alpha < 0.02F) continue;
            double centerX = (s.prevPos.x + (s.pos.x - s.prevPos.x) * pt) - camPos.x;
            double centerY = (s.prevPos.y + (s.pos.y - s.prevPos.y) * pt) - camPos.y;
            double centerZ = (s.prevPos.z + (s.pos.z - s.prevPos.z) * pt) - camPos.z;
            double spd = s.vel.length();
            float rad = s.radius * (1.0F - 0.32F * u);
            float halfLen = Math.max(rad * 1.9F, (float) Math.min(maxLen, spd * s.stretch * 0.24D));
            HD2VfxMesh.emitSpindleEx(buf, centerX, centerY, centerZ, s.vel.x, s.vel.y, s.vel.z,
                    rad, halfLen, 1.35D, rCol, gCol, bCol, alpha, rCol, gCol, bCol, alpha * 0.72F);
        }
    }

    private static void emitChitinShards(BufferBuilder buf, ActivePenetration p, Vec3 camPos,
                                         Vec3 camRight, Vec3 camUp, float pt) {
        if (p.chitinShards.isEmpty()) return;
        for (BallisticNode s : p.chitinShards) {
            float u = Math.clamp((s.age + pt) / (float) s.maxAge, 0.0F, 1.0F);
            float alpha = 1.0F - u * u * 0.85F;
            if (alpha < 0.03F) continue;
            Vec3 pos = s.lerped(pt).subtract(camPos);
            float ang = s.spinPhase + (s.age + pt) * s.spin;
            float cs = (float) Math.cos(ang);
            float sn = (float) Math.sin(ang);
            Vec3 rx = camRight.scale(cs).add(camUp.scale(sn)).scale(s.radius);
            Vec3 uy = camUp.scale(cs).subtract(camRight.scale(sn)).scale(s.radius * 0.72F);
            HD2VfxMesh.emitQuadOriented(buf, pos, rx, uy, 0.88F, 0.86F, 0.76F, alpha);
        }
    }

    private static void emitBioMist(BufferBuilder buf, ActivePenetration p, Vec3 camPos,
                                    Vec3 camRight, Vec3 camUp, float pt) {
        float age = p.ageTicks + pt;
        float life = (p.partBroke ? 14.0F : 9.5F) + p.tier * 2.0F;
        if (age > life) return;
        float u = Math.clamp(age / life, 0.0F, 1.0F);
        float alpha = (float) Math.sin(Math.min(1.0F, u * 4.0F) * (Math.PI * 0.5D))
                * (1.0F - u) * (p.partBroke ? 0.58F : 0.44F);
        if (alpha < 0.015F) return;

        float size = (p.partBroke ? 0.52F : 0.30F) * (1.0F + p.tier * 0.16F) * (0.58F + 1.15F * u);
        Vec3 pos = p.hitPos.add(p.outSprayDir.scale(0.08D + u * 0.28D))
                .add(0.0D, u * 0.08D, 0.0D).subtract(camPos);
        // Dark murky olive-brown/dark-green Terminid hemolymph aerosol (non-fluorescent).
        float r = p.armored ? 0.13F : 0.11F;
        float g = p.armored ? 0.17F : 0.16F;
        float b = p.armored ? 0.07F : 0.04F;
        HD2VfxMesh.emitBillboard(buf, pos, camRight, camUp, size, r, g, b, alpha);
    }

    private static void drawFallback(Vec3 camPos, Vec3 camRight, Vec3 camUp, float pt) {
        BufferBuilder buf = Tesselator.getInstance().begin(
                VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);
        for (ActivePenetration p : ACTIVE) {
            float age = p.ageTicks + pt;
            if (age > 4.0F) continue;
            float alpha = 1.0F - age / 4.0F;
            float sz = 0.25F * (1.0F + p.tier * 0.3F);
            Vec3 c = p.hitPos.subtract(camPos);
            Vec3 rx = camRight.scale(sz);
            Vec3 uy = camUp.scale(sz);
            float r = p.armored ? 1.0F : 0.14F;
            float g = p.armored ? 0.55F : 0.20F;
            float b = p.armored ? 0.20F : 0.05F;
            Vec3 p0 = c.subtract(rx).subtract(uy);
            Vec3 p1 = c.add(rx).subtract(uy);
            Vec3 p2 = c.add(rx).add(uy);
            Vec3 p3 = c.subtract(rx).add(uy);
            buf.addVertex((float) p0.x, (float) p0.y, (float) p0.z).setColor(r, g, b, alpha);
            buf.addVertex((float) p1.x, (float) p1.y, (float) p1.z).setColor(r, g, b, alpha);
            buf.addVertex((float) p2.x, (float) p2.y, (float) p2.z).setColor(r, g, b, alpha);
            buf.addVertex((float) p0.x, (float) p0.y, (float) p0.z).setColor(r, g, b, alpha);
            buf.addVertex((float) p2.x, (float) p2.y, (float) p2.z).setColor(r, g, b, alpha);
            buf.addVertex((float) p3.x, (float) p3.y, (float) p3.z).setColor(r, g, b, alpha);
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
