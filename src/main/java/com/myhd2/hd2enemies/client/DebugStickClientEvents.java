package com.myhd2.hd2enemies.client;

import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.item.DebugDuelStickEvents;
import com.myhd2.hd2enemies.network.DebugStickActionPayload;
import com.myhd2.hd2enemies.registry.HD2EnemyItems;
import net.minecraft.client.Minecraft;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * Client-side click handler for {@link com.myhd2.hd2enemies.item.AiDebugStickItem}.
 * <p>
 * Intercepts left- and right-click while holding the debug stick, performs a multipart-aware
 * raycast (up to 48 blocks), unwraps any {@code PartEntity} to its synced parent
 * {@link LivingEntity}, and sends {@link DebugStickActionPayload} to the server.
 */
@EventBusSubscriber(modid = HD2Enemies.MOD_ID, value = Dist.CLIENT)
public final class DebugStickClientEvents {

    private DebugStickClientEvents() {
    }

    @SubscribeEvent
    public static void onInteraction(InputEvent.InteractionKeyMappingTriggered event) {
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        if (player == null || mc.level == null || mc.screen != null) {
            return;
        }
        if (!player.getMainHandItem().is(HD2EnemyItems.DEBUG_STICK.get())) {
            return;
        }
        boolean isLeft = event.isAttack();
        boolean isRight = event.isUseItem();
        if (!isLeft && !isRight) {
            return;
        }
        if (isRight && event.getHand() != InteractionHand.MAIN_HAND) {
            event.setCanceled(true);
            event.setSwingHand(false);
            return;
        }

        event.setCanceled(true);
        event.setSwingHand(true);

        LivingEntity picked = DebugDuelStickEvents.raycastLiving(player, DebugDuelStickEvents.MAX_PICK_RANGE);
        int entityId = picked != null ? picked.getId() : -1;
        byte action = isLeft ? DebugStickActionPayload.ACTION_LEFT : DebugStickActionPayload.ACTION_RIGHT;
        PacketDistributor.sendToServer(new DebugStickActionPayload(action, entityId));
    }
}
