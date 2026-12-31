package com.myhd2.hd2enemies.item;

import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.entity.terminid.BileTitanEntity;
import com.myhd2.hd2enemies.network.DebugStickActionPayload;
import com.myhd2.hd2enemies.registry.HD2EnemyItems;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.entity.PartEntity;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Server-side handler and shared multipart raycaster for {@link AiDebugStickItem}.
 * <p>
 * Stores only player UUID -> entity UUID mappings (no strong Entity references, per)
 * and cleans up on player logout and server stop.
 */
public final class DebugDuelStickEvents {

    public static final double MAX_PICK_RANGE = 48.0D;
    private static final double MAX_VERIFY_RANGE_SQR = 64.0D * 64.0D;

    private static final Map<UUID, UUID> SELECTED_FIRST = new ConcurrentHashMap<>();

    private DebugDuelStickEvents() {
    }

    public static void register(IEventBus forgeBus) {
        forgeBus.addListener(DebugDuelStickEvents::onEntityInteract);
        forgeBus.addListener(DebugDuelStickEvents::onPlayerLogout);
        forgeBus.addListener(DebugDuelStickEvents::onServerStopped);
    }

    public static void handleClientAction(ServerPlayer player, byte action, int targetEntityId) {
        if (!player.getMainHandItem().is(HD2EnemyItems.DEBUG_STICK.get())) {
            return;
        }
        LivingEntity target = resolveTarget(player, targetEntityId);
        if (action == DebugStickActionPayload.ACTION_LEFT) {
            if (target == null) {
                send(player, ChatFormatting.RED, "未瞄准到存活生物（最远 48 格）。");
                return;
            }
            handleLeftClick(player, target);
            return;
        }
        if (action == DebugStickActionPayload.ACTION_RIGHT) {
            if (target == null) {
                if (player.isShiftKeyDown()) {
                    clearSelection(player);
                } else {
                    send(player, ChatFormatting.RED, "未瞄准到存活生物（最远 48 格）。");
                }
                return;
            }
            if (player.isShiftKeyDown()) {
                inspectOrTrigger(player, target);
            } else {
                handleRightClickPair(player, target);
            }
        }
    }

    private static LivingEntity resolveTarget(ServerPlayer player, int targetEntityId) {
        ServerLevel level = player.serverLevel();
        if (targetEntityId >= 0) {
            Entity raw = level.getEntity(targetEntityId);
            LivingEntity living = unwrapLiving(raw);
            if (living != null && living != player && living.isAlive()
                    && player.distanceToSqr(living) <= MAX_VERIFY_RANGE_SQR) {
                return living;
            }
        }
        return raycastLiving(player, MAX_PICK_RANGE);
    }

    /**
     * Multipart-aware raycast for the debug stick.
     * <p>
     * Tests both {@link PartEntity} child hitboxes (e.g. Bile Titan / Behemoth Charger legs, head,
     * torso) and {@link LivingEntity} bounding boxes directly (ignoring {@code isPickable()} so
     * multipart parents are always selectable even if aimed at the center mass).
     */
    public static LivingEntity raycastLiving(Player player, double range) {
        Level level = player.level();
        Vec3 eye = player.getEyePosition(1.0F);
        Vec3 look = player.getViewVector(1.0F);
        Vec3 maxEnd = eye.add(look.scale(range));

        BlockHitResult blockHit = level.clip(new ClipContext(
                eye, maxEnd, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
        Vec3 end = blockHit.getType() != HitResult.Type.MISS ? blockHit.getLocation() : maxEnd;
        double bestDistSqr = eye.distanceToSqr(end);
        LivingEntity best = null;

        AABB searchBox = player.getBoundingBox().expandTowards(look.scale(range)).inflate(2.5D);
        List<Entity> candidates = level.getEntities(player, searchBox,
                e -> e != player && !e.isSpectator());

        for (Entity candidate : candidates) {
            LivingEntity owner = unwrapLiving(candidate);
            if (owner == null || owner == player || !owner.isAlive()) {
                continue;
            }
            if (candidate instanceof PartEntity<?>) {
                AABB partBox = candidate.getBoundingBox().inflate(0.25D);
                double hitDistSqr = clipDistanceSqr(partBox, eye, end);
                if (hitDistSqr < bestDistSqr) {
                    bestDistSqr = hitDistSqr;
                    best = owner;
                }
                continue;
            }

            // Test multipart children explicitly as well as the parent's own bounding box.
            if (candidate.isMultipartEntity()) {
                PartEntity<?>[] parts = candidate.getParts();
                if (parts != null) {
                    for (PartEntity<?> part : parts) {
                        if (part == null) {
                            continue;
                        }
                        AABB partBox = part.getBoundingBox().inflate(0.25D);
                        double hitDistSqr = clipDistanceSqr(partBox, eye, end);
                        if (hitDistSqr < bestDistSqr) {
                            bestDistSqr = hitDistSqr;
                            best = owner;
                        }
                    }
                }
            }

            double inflate = Math.max(0.2D, candidate.getPickRadius());
            AABB box = candidate.getBoundingBox().inflate(inflate);
            double hitDistSqr = clipDistanceSqr(box, eye, end);
            if (hitDistSqr < bestDistSqr) {
                bestDistSqr = hitDistSqr;
                best = owner;
            }
        }
        return best;
    }

    private static double clipDistanceSqr(AABB box, Vec3 start, Vec3 end) {
        if (box.contains(start)) {
            return 0.0D;
        }
        Optional<Vec3> hit = box.clip(start, end);
        return hit.map(start::distanceToSqr).orElse(Double.POSITIVE_INFINITY);
    }

    public static void handleLeftClick(Player player, Entity rawTarget) {
        LivingEntity target = unwrapLiving(rawTarget);
        if (target == null || !target.isAlive()) {
            send(player, ChatFormatting.RED, "只能选择存活的生物。");
            return;
        }
        SELECTED_FIRST.put(player.getUUID(), target.getUUID());
        send(player, ChatFormatting.YELLOW,
                "已选中生物 1：" + describe(target) + "（右键第二个生物开始对战）");
    }

    public static void clearSelection(Player player) {
        UUID removed = SELECTED_FIRST.remove(player.getUUID());
        if (removed != null) {
            send(player, ChatFormatting.GRAY, "已清空当前选中的生物 1。");
        } else {
            send(player, ChatFormatting.GRAY, "当前没有选中的生物。");
        }
    }

    private static void onEntityInteract(PlayerInteractEvent.EntityInteract event) {
        if (event.getHand() != InteractionHand.MAIN_HAND) {
            return;
        }
        Player player = event.getEntity();
        if (!player.getMainHandItem().is(HD2EnemyItems.DEBUG_STICK.get())) {
            return;
        }
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.SUCCESS);

        if (player.level().isClientSide()) {
            return;
        }
        LivingEntity clicked = unwrapLiving(event.getTarget());
        if (clicked == null || !clicked.isAlive()) {
            send(player, ChatFormatting.RED, "只能选择存活的生物。");
            return;
        }
        if (player.isShiftKeyDown()) {
            inspectOrTrigger(player, clicked);
            return;
        }
        handleRightClickPair(player, clicked);
    }

    private static void inspectOrTrigger(Player player, LivingEntity target) {
        if (target instanceof BileTitanEntity titan) {
            LivingEntity currentTarget = titan.getTarget();
            String extra = "";
            if (currentTarget != null && currentTarget.isAlive() && !titan.isSpittingBile()) {
                boolean started = titan.forceStartBile(currentTarget);
                extra = started ? " | 已强制触发吐酸" : " | 强制吐酸未启动";
            }
            send(player, ChatFormatting.AQUA,
                    describe(titan) + " | " + titan.aiDebugStatus() + extra);
            return;
        }
        if (target instanceof Mob mob) {
            LivingEntity mobTarget = mob.getTarget();
            String targetText = mobTarget == null ? "none" : mobTarget.getName().getString();
            send(player, ChatFormatting.AQUA, String.format(java.util.Locale.ROOT,
                    "%s | hp=%.0f/%.0f target=%s",
                    describe(mob), mob.getHealth(), mob.getMaxHealth(), targetText));
            return;
        }
        send(player, ChatFormatting.AQUA, String.format(java.util.Locale.ROOT,
                "%s | hp=%.0f/%.0f", describe(target), target.getHealth(), target.getMaxHealth()));
    }

    private static void handleRightClickPair(Player player, LivingEntity second) {
        if (!(player.level() instanceof ServerLevel serverLevel)) {
            return;
        }
        UUID firstId = SELECTED_FIRST.get(player.getUUID());
        if (firstId == null) {
            send(player, ChatFormatting.RED, "请先左键选择第一个生物。");
            return;
        }
        Entity firstRaw = serverLevel.getEntity(firstId);
        LivingEntity first = unwrapLiving(firstRaw);
        if (first == null || !first.isAlive()) {
            SELECTED_FIRST.remove(player.getUUID());
            send(player, ChatFormatting.RED, "生物 1 已死亡或不在当前维度，请重新左键选择。");
            return;
        }
        if (first == second) {
            send(player, ChatFormatting.RED, "不能选择同一个生物，请右键另一个生物。");
            return;
        }

        engage(first, second);
        engage(second, first);
        SELECTED_FIRST.remove(player.getUUID());

        send(player, ChatFormatting.GREEN,
                "已开战：" + describe(first) + " vs " + describe(second));
    }

    private static void engage(LivingEntity attacker, LivingEntity opponent) {
        if (attacker instanceof TerminidEntity terminid) {
            terminid.setDebugDuelTarget(opponent);
            return;
        }
        if (attacker instanceof Mob mob) {
            mob.setTarget(opponent);
            mob.setLastHurtByMob(opponent);
            if (mob instanceof NeutralMob neutral) {
                neutral.setPersistentAngerTarget(opponent.getUUID());
                neutral.setRemainingPersistentAngerTime(2400);
            }
            if (mob instanceof Warden warden) {
                warden.increaseAngerAt(opponent, 150, true);
            }
            mob.getBrain().setMemory(MemoryModuleType.ATTACK_TARGET, opponent);
        }
    }

    public static LivingEntity unwrapLiving(Entity entity) {
        if (entity instanceof PartEntity<?> part && part.getParent() instanceof LivingEntity parent) {
            return parent;
        }
        if (entity instanceof LivingEntity living) {
            return living;
        }
        return null;
    }

    private static String describe(LivingEntity entity) {
        if (entity instanceof TerminidEntity terminid) {
            return terminid.debugName();
        }
        return entity.getName().getString() + "#" + entity.getId();
    }

    private static void send(Player player, ChatFormatting color, String text) {
        player.sendSystemMessage(Component.literal("[调试棒] " + text).withStyle(color));
    }

    private static void onPlayerLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        SELECTED_FIRST.remove(event.getEntity().getUUID());
    }

    private static void onServerStopped(ServerStoppedEvent event) {
        SELECTED_FIRST.clear();
    }
}
