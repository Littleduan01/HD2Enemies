package com.myhd2.hd2enemies.client;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.combat.TerminidHitResolver;
import com.myhd2.hd2enemies.data.TerminidDefinition;
import com.myhd2.hd2enemies.data.TerminidPartDefinition;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@code /hd2watch} —— 把相机钉在最近的 Terminid 身上，方便盯着看动画。
 *
 * <p><b>为什么需要它。</b>2026-10-01 的胆汁泰坦几何重建第一版交付时，
 * 三次自动化检查全部通过、而模型是散的：{@code Unit} 的 ratio 只看 pivot、
 * {@code verify()} 只比骨骼原点、IoU 是拿"同样算错的顶点"自比。**只有人的眼睛能拦。**
 * 但实机验证当时的做法是"跑过去、边跑边看"，泰坦还在动 —— 静态渲染图与实机之间
 * 隔着这一层。这个命令把它去掉：站定了，相机自己跟着脑袋，动画循环播。
 *
 * <p><b>纯客户端。</b>不改任何服务端状态、不需要 OP（除非要转发 {@code /hd2enemy anim}）。
 * 视角锁定靠每 tick 覆写 {@code yRot/xRot}（连同 {@code yRotO/xRotO} 一起写，
 * 否则渲染插值会把相机拖回去产生抖动）。玩家自己的鼠标移动会被覆盖 ——
 * 这正是"锁定"的意思，{@code /hd2watch off} 放开。
 *
 * <p><b>瞄准点是"头部体积的世界中心"</b>，不是 {@code bbHeight}。
 * 这个 mod 的碰撞箱故意做得比模型小得多（泰坦 2.2 格 vs 模型 6.29 格，
 * 为了让玩家能钻到肚子下面），所以按 {@code bbHeight * 0.9} 算出来的是腹部。
 * 正确做法是取 {@code hitVolumes} 里 {@code head} 那个盒，
 * 再用 {@link TerminidHitResolver#localBoxToWorld} 转到世界坐标。
 */
@EventBusSubscriber(modid = HD2Enemies.MOD_ID, value = Dist.CLIENT)
public final class HD2WatchCommand {

    private HD2WatchCommand() {
    }

    /** 物种 -> 它的走路片段键。取不到就只锁视角、不播动画。 */
    private static final Map<String, String> WALK_CLIP = new LinkedHashMap<>();

    static {
        WALK_CLIP.put("bile_titan", "cha_strider.animations.walk");
        WALK_CLIP.put("warrior", "animation.warrior.walk");
        WALK_CLIP.put("scavenger", "animation.scavenger.walk");
        WALK_CLIP.put("hive_guard", "animation.hive_guard.walk");
        WALK_CLIP.put("behemoth_charger", "0x44837b21d770c26f");
    }

    private static int targetId = -1;
    private static String targetSpecies = "";
    private static String aimPart = "head";
    private static String lastClip = "";

    // ------------------------------------------------------------------ 命令

    @SubscribeEvent
    public static void onRegister(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(
                Commands.literal("hd2watch")
                        .executes(c -> lock("bile_titan"))
                        .then(Commands.literal("off").executes(c -> unlock()))
                        .then(Commands.literal("status").executes(c -> status()))
                        .then(Commands.literal("clip")
                                .then(Commands.argument("name", StringArgumentType.greedyString())
                                        .executes(c -> play(StringArgumentType.getString(c, "name")))))
                        .then(Commands.literal("part")
                                .then(Commands.argument("id", StringArgumentType.word())
                                        .executes(c -> {
                                            aimPart = StringArgumentType.getString(c, "id");
                                            say("瞄准部位 -> " + aimPart);
                                            return 1;
                                        })))
                        .then(Commands.argument("species", StringArgumentType.word())
                                .executes(c -> lock(StringArgumentType.getString(c, "species")))));
    }

    // ------------------------------------------------------------------ 锁定

    private static int lock(String species) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer p = mc.player;
        if (p == null || mc.level == null) {
            return 0;
        }
        Entity best = null;
        double bd = Double.MAX_VALUE;
        for (Entity e : mc.level.entitiesForRendering()) {
            if (!(e instanceof TerminidEntity t) || !t.isAlive()) {
                continue;
            }
            if (!species.isEmpty() && !species.equals(t.speciesId().getPath())) {
                continue;
            }
            double d = t.distanceToSqr(p);
            if (d < bd) {
                bd = d;
                best = t;
            }
        }
        if (best == null) {
            say("附近没有 " + species + " —— 先 /hd2enemy summon " + species);
            return 0;
        }
        targetId = best.getId();
        targetSpecies = species;
        say(String.format("锁定 %s（%.1f 格）· 瞄准 %s · /hd2watch off 解锁",
                species, Math.sqrt(bd), aimPart));
        String clip = WALK_CLIP.get(species);
        if (clip != null) {
            play(clip);
        }
        return 1;
    }

    private static int unlock() {
        targetId = -1;
        say("已解锁");
        return 1;
    }

    private static int status() {
        if (targetId < 0) {
            say("未锁定");
            return 1;
        }
        say(String.format("锁定 id=%d species=%s 部位=%s 片段=%s",
                targetId, targetSpecies, aimPart, lastClip.isEmpty() ? "(未改)" : lastClip));
        return 1;
    }

    /** 转发给服务端命令 —— 动画状态是服务端权威的，客户端改不了。 */
    private static int play(String clip) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            return 0;
        }
        lastClip = clip;
        mc.player.connection.sendCommand("hd2enemy anim " + clip);
        say("播放 " + clip);
        return 1;
    }

    private static void say(String msg) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.player.displayClientMessage(Component.literal("[hd2watch] " + msg), false);
        }
    }

    // ------------------------------------------------------------------ 每 tick 锁视角

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        if (targetId < 0) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer p = mc.player;
        if (p == null || mc.level == null) {
            return;
        }
        Entity e = mc.level.getEntity(targetId);
        if (!(e instanceof TerminidEntity t) || !t.isAlive()) {
            targetId = -1;
            say("目标消失，已解锁");
            return;
        }
        Vec3 aim = aimPoint(t);
        if (aim == null) {
            return;
        }
        Vec3 eye = p.getEyePosition();
        Vec3 d = aim.subtract(eye);
        double horiz = Math.sqrt(d.x * d.x + d.z * d.z);
        float yaw = (float) Math.toDegrees(Math.atan2(-d.x, d.z));
        float pitch = (float) -Math.toDegrees(Math.atan2(d.y, horiz));
        // yRotO / xRotO 一起写：渲染时相机在旧值和新值之间插值，
        // 只写新值会让画面每 tick 从上一帧的朝向滑过来 —— 看起来就是抖动。
        p.setYRot(yaw);
        p.setXRot(pitch);
        p.yRotO = yaw;
        p.xRotO = pitch;
    }

    /**
     * 瞄准点的世界坐标：优先用命中体积里那个部位盒的中心，拿不到再退回碰撞箱。
     *
     * <p>退回分支是给"还没解析出定义"的情况（资源重载的瞬间）。用 {@code bbHeight}
     * 会让相机对着腹部而不是头 —— 这个 mod 的碰撞箱比模型小得多，见类注释。
     */
    private static Vec3 aimPoint(TerminidEntity t) {
        TerminidDefinition def = t.definition();
        if (def != null) {
            TerminidPartDefinition part = def.part(aimPart);
            if (part != null && part.hasVolume(false)) {
                AABB local = part.volume(false);
                AABB world = TerminidHitResolver.localBoxToWorld(
                        def.hitTransform(), t.position(), t.yBodyRot, local);
                return world.getCenter();
            }
        }
        return t.position().add(0.0D, t.getBbHeight() * 0.9D, 0.0D);
    }
}
