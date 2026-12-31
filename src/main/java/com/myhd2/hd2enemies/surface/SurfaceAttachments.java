package com.myhd2.hd2enemies.surface;

import com.myhd2.hd2enemies.HD2Enemies;
import net.minecraft.world.entity.player.Player;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.attachment.AttachmentType;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.NeoForgeRegistries;

import java.util.function.Supplier;

/**
 * Where a player's ride state lives.
 *
 * <p><b>An attachment, and deliberately not a persistent one.</b> Work order section 93: a
 * player who logs out, dies, respawns or changes dimension must come back with no ride state
 * at all. That is exactly what an attachment with no {@code serialize} does - it is dropped
 * with the entity. Making it persistent would mean writing code to clear it in four places
 * and getting one of them wrong, and the failure mode is a player who respawns still attached
 * to a creature in another world.
 *
 * <p>Per-player rather than per-carrier: section 111 requires each rider to have their own
 * carrier id, surface id and anchor, and no seat slots.
 */
public final class SurfaceAttachments {

    public static final DeferredRegister<AttachmentType<?>> ATTACHMENTS =
            DeferredRegister.create(NeoForgeRegistries.ATTACHMENT_TYPES, HD2Enemies.MOD_ID);

    /**
     * Not serialized on purpose - see the class Javadoc. A fresh {@link RideState} is created
     * on demand for a player who has none.
     */
    public static final Supplier<AttachmentType<RideState>> RIDE_STATE =
            ATTACHMENTS.register("ride_state",
                    () -> AttachmentType.builder(RideState::new).build());

    private SurfaceAttachments() {
    }

    public static void register(IEventBus modBus) {
        ATTACHMENTS.register(modBus);
    }

    /** The player's ride state, created on first use. Never null. */
    public static RideState stateOf(Player player) {
        return player.getData(RIDE_STATE);
    }
}
