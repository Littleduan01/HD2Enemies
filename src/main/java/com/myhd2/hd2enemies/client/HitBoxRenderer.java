package com.myhd2.hd2enemies.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.combat.TerminidHitResolver;
import com.myhd2.hd2enemies.data.TerminidDefinition;
import com.myhd2.hd2enemies.data.TerminidPartDefinition;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.minecraft.commands.Commands;

/**
 * {@code /hd2hitbox} —— 把每个 Terminid 的**命中体积**画成线框。
 *
 * <p><b>为什么需要它。</b>2026-10-02 用户报「瞄着头打了半天，没有一发打在脑袋上，
 * 甚至有的打到后面的酸囊」。查出来是 {@code bone_volumes.json} 的单位错了一层
 * （{@code bile_titan_rebuild_geo.py} 多除了 16），于是**所有体积都小 16 倍** ——
 * {@code head} 只剩 0.05 格，射线直接穿过去落到背后的 {@code underside_2}。
 *
 * <p>F3+B 帮不上忙：它画的是 MC 的**碰撞箱**（泰坦只有 2.0×2.2 格），
 * 而这个 mod 的命中判定用的是**命中体积**（模型高 6.29 格）—— 两者差一个数量级，
 * 而且这个差距是**故意**的（碰撞箱做小是为了让玩家能钻到肚子下面）。
 * 所以必须单独把命中体积画出来。
 *
 * <p><b>颜色</b>：绿色 = 完好，红色 = 已破坏，白色 = 实体碰撞箱（对照用）。
 * 破坏状态的来源是**已同步的**部位掩码，所以这个显示在客户端是准的。
 *
 * <p>纯客户端，不需要服务端配合，也不需要 OP。
 */
@EventBusSubscriber(modid = HD2Enemies.MOD_ID, value = Dist.CLIENT)
public final class HitBoxRenderer {

    private HitBoxRenderer() {
    }

    /** 显示开关。默认关 —— 这是调试用的，不该常驻。 */
    private static boolean on = false;

    @SubscribeEvent
    public static void onRegister(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(
                Commands.literal("hd2hitbox")
                        .executes(c -> {
                            on = !on;
                            say(on ? "命中体积显示：开（绿=完好 红=已破坏 白=碰撞箱）"
                                   : "命中体积显示：关");
                            return 1;
                        })
                        .then(Commands.literal("on").executes(c -> {
                            on = true;
                            say("命中体积显示：开");
                            return 1;
                        }))
                        .then(Commands.literal("off").executes(c -> {
                            on = false;
                            say("命中体积显示：关");
                            return 1;
                        })));
    }

    private static void say(String msg) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.player.displayClientMessage(Component.literal("[hd2hitbox] " + msg), false);
        }
    }

    /**
     * 在实体之后、粒子之前画 —— 那时深度缓冲已经填好，线框会被模型正确遮挡，
     * 近处的盒压在远处盒的上面，一眼能看出前后关系。
     */
    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        if (!on || event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) {
            return;
        }
        PoseStack ps = event.getPoseStack();
        Vec3 cam = event.getCamera().getPosition();
        MultiBufferSource.BufferSource buf = mc.renderBuffers().bufferSource();
        VertexConsumer vc = buf.getBuffer(RenderType.lines());

        ps.pushPose();
        // 相机相对坐标：世界的原点搬到相机位置。
        ps.translate(-cam.x, -cam.y, -cam.z);

        for (Entity e : mc.level.entitiesForRendering()) {
            if (!(e instanceof TerminidEntity t) || !t.isAlive()) {
                continue;
            }
            TerminidDefinition def = t.definition();
            if (def == null) {
                continue;
            }
            // 实体碰撞箱（白）—— 对照用，就是 F3+B 那个。
            LevelRenderer.renderLineBox(ps, vc, t.getBoundingBox(), 1.0F, 1.0F, 1.0F, 1.0F);

            for (TerminidPartDefinition part : def.parts()) {
                if (!part.hasVolume(false)) {
                    continue;
                }
                AABB local = part.volume(false);
                AABB world = TerminidHitResolver.localBoxToWorld(
                        def.hitTransform(), t.position(), t.yBodyRot, local);
                boolean broken = t.isPartBroken(part);
                if (broken) {
                    LevelRenderer.renderLineBox(ps, vc, world, 1.0F, 0.25F, 0.25F, 1.0F);
                } else {
                    LevelRenderer.renderLineBox(ps, vc, world, 0.25F, 1.0F, 0.35F, 1.0F);
                }
            }
        }
        ps.popPose();
        buf.endBatch(RenderType.lines());
    }
}
