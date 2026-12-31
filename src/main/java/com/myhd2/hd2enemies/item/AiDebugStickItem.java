package com.myhd2.hd2enemies.item;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;

import java.util.List;

/**
 * Debug stick for quickly testing Bile Titan attacks, Terminid AI, and mob-vs-mob duels.
 *
 * <ul>
 *   <li>Left-click an entity: select combatant #1 (cancels melee damage).</li>
 *   <li>Right-click an entity: select combatant #2 and make both fight each other.</li>
 *   <li>Shift + right-click an entity: print AI/attack diagnostics (for a Bile Titan with a live
 *       target, also force-triggers its 5-phase acid spit).</li>
 *   <li>Shift + right-click in air: clear the pending selection.</li>
 * </ul>
 */
public final class AiDebugStickItem extends Item {

    public AiDebugStickItem(Properties properties) {
        super(properties);
    }

    @Override
    public boolean isFoil(ItemStack stack) {
        return true;
    }

    @Override
    public boolean onLeftClickEntity(ItemStack stack, Player player, Entity entity) {
        if (!player.level().isClientSide()) {
            DebugDuelStickEvents.handleLeftClick(player, entity);
        }
        // Always cancel vanilla punch damage when holding the debug stick.
        return true;
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (player.isShiftKeyDown()) {
            if (!level.isClientSide()) {
                DebugDuelStickEvents.clearSelection(player);
            }
            return InteractionResultHolder.sidedSuccess(stack, level.isClientSide());
        }
        return InteractionResultHolder.pass(stack);
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context,
                                List<Component> tooltipComponents, TooltipFlag tooltipFlag) {
        tooltipComponents.add(Component.literal("左键生物：选中生物 1")
                .withStyle(ChatFormatting.YELLOW));
        tooltipComponents.add(Component.literal("右键生物：选中生物 2 并立即开战")
                .withStyle(ChatFormatting.GREEN));
        tooltipComponents.add(Component.literal("潜行+右键生物：查看 AI 状态（泰坦有目标时强制吐酸）")
                .withStyle(ChatFormatting.AQUA));
        tooltipComponents.add(Component.literal("潜行+右键空气：清空当前选择")
                .withStyle(ChatFormatting.GRAY));
    }
}
