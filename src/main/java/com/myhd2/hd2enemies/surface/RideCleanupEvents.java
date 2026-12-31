package com.myhd2.hd2enemies.surface;

import com.myhd2.hd2enemies.HD2Enemies;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;

/**
 * Every path that must leave a player with no ride state.
 *
 * <p>Work order sections 93, 122, 168, 169. These are listed as separate requirements but
 * they are the same requirement: <b>a player must never come out of a transition still
 * pointing at a carrier.</b> The failure modes are all the same shape and all bad - a player
 * who respawns still "supported" by a creature in the world they died in, or who logs out and
 * back in standing on something that has since been removed.
 *
 * <p>The attachment is deliberately non-persistent, so most of these are belt and braces.
 * They are here because "the attachment is not saved" is a property of the registry and
 * "this player is not in anyone's rider set" is a property of the carriers - and the second
 * one is the one that leaves a ghost id behind.
 */
@EventBusSubscriber(modid = HD2Enemies.MOD_ID)
public final class RideCleanupEvents {

    private RideCleanupEvents() {
    }

    /** Section 168: disconnect. */
    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        clear(event.getEntity());
    }

    /**
     * Section 122: dimension change.
     * <p>
     * The carrier is in the old dimension. Carrying the state across would leave the player
     * "supported" by an entity the server can no longer resolve, and the carrier's rider set
     * would hold an id that is now in another world.
     */
    @SubscribeEvent
    public static void onChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        clear(event.getEntity());
    }

    /**
     * Section 169: the player died.
     * <p>
     * Cleared on death rather than on respawn because the corpse is still a valid entity that
     * the carrier's per-tick update would otherwise keep trying to carry.
     */
    @SubscribeEvent
    public static void onPlayerDeath(LivingDeathEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            clear(player);
        }
    }

    /**
     * Section 122: respawn.
     * <p>
     * The respawned player is a NEW entity with a new id. The old id may still be in a
     * carrier's rider set if death was missed for any reason, so this clears the fresh one
     * too - cheap, and it closes the case where a player respawns into a carrier's set by
     * id reuse.
     */
    @SubscribeEvent
    public static void onRespawn(PlayerEvent.PlayerRespawnEvent event) {
        clear(event.getEntity());
    }

    private static void clear(net.minecraft.world.entity.player.Player player) {
        if (player == null) {
            return;
        }
        RideState state = SurfaceAttachments.stateOf(player);
        if (state.isAttached()) {
            HD2Enemies.logger().debug("[HD2Enemies] ride state cleared for {} (carrier {})",
                    player.getName().getString(), state.carrierId());
            // No cooldown: the player is leaving, not being thrown off.
            state.clear(0);
        }
    }
}
