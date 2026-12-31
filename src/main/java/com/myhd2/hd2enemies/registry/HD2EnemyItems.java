package com.myhd2.hd2enemies.registry;

import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.item.AiDebugStickItem;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Item registration for HD2Enemies debug utilities.
 */
public final class HD2EnemyItems {

    public static final DeferredRegister<Item> ITEMS =
            DeferredRegister.create(Registries.ITEM, HD2Enemies.MOD_ID);

    public static final DeferredHolder<Item, AiDebugStickItem> DEBUG_STICK =
            ITEMS.register("debug_stick", () -> new AiDebugStickItem(
                    new Item.Properties().stacksTo(1)));

    private HD2EnemyItems() {
    }

    public static void register(IEventBus modBus) {
        ITEMS.register(modBus);
        modBus.addListener(HD2EnemyItems::addToCreativeTabs);
    }

    private static void addToCreativeTabs(BuildCreativeModeTabContentsEvent event) {
        if (event.getTabKey() == CreativeModeTabs.TOOLS_AND_UTILITIES
                || event.getTabKey() == CreativeModeTabs.OP_BLOCKS) {
            event.accept(DEBUG_STICK.get());
        }
    }
}
