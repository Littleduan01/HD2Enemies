package com.myhd2.hd2enemies.surface;

import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2physicslab.collision.ChargerDeck;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;

/**
 * The client's half of the ride surface: it carries the local player by the same amount the
 * server does, so the server never has to move them.
 *
 * <p><b>Why this exists at all.</b> The server-only version worked but was unusable, and the
 * reason is worth stating plainly: {@code ServerGamePacketListenerImpl#teleport} sets
 * {@code awaitingTeleport}, which makes the server IGNORE the client's movement packets until
 * the client confirms. Doing that every tick meant the player's own WASD never reached the
 * server - the server kept putting them back where they had been - so they could stand on the
 * creature but not walk on it, and the camera stuttered because the client was being yanked
 * back twenty times a second.
 *
 * <p>The research report's own guidance is that the client predicts and the server stays
 * authoritative (sections 113-118). Predicting the CARRIER's motion - not the player's own
 * position - is what that means here: the client adds the same delta the server would have
 * added, its own physics and input then produce a position that already includes it, and the
 * server simply accepts that position as it accepts any other. No teleport, no blocked input,
 * no stutter.
 *
 * <p>Client-only by construction: the class is annotated {@code Dist.CLIENT} and lives in the
 * client event bus, so a dedicated server never loads it.
 */
@EventBusSubscriber(modid = HD2Enemies.MOD_ID, value = Dist.CLIENT)
public final class RideClientPrediction {

    private RideClientPrediction() {
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null || player.isSpectator()) {
            return;
        }
        if (ChargerDeck.ENABLED) {
            ChargerDeck.predict(player);
            return;
        }
        // Every carrier the client can see. Normally zero or one, so this is a walk over a
        // handful of entities rather than anything resembling a scan.
        for (Entity entity : mc.level.entitiesForRendering()) {
            if (entity instanceof IRideableCarrier carrier) {
                RideableSurfaceComponent surface = carrier.rideableSurface();
                if (surface != null) {
                    applyCarrierMotion(player, surface.clientTick(carrier.asMob(), player),
                            surface.surfaceYFor(player));
                }
            }
        }
    }

    /**
     * Applies a carrier delta to the local player.
     *
     * <p>Added to {@code deltaMovement} rather than written to the position: the client's own
     * physics, collisions and step-up then run on top of it, exactly as they would for any other
     * force, and the result is a position the server has no reason to correct. Writing the
     * position directly is what the report warns against, and it is also what makes the camera
     * judder.
     */
    static void applyCarrierMotion(LocalPlayer player, Vec3 motion, double surfaceY) {
        boolean onSurface = !Double.isNaN(surfaceY);
        if (onSurface) {
            // ---- hold the player UP, exactly as the server would ----
            //
            // The horizontal carry alone is not enough and the symptom was specific: "the view
            // keeps getting pulled back". The client predicted the sideways motion, gravity
            // still pulled it down, the server saw a rider below the surface and corrected -
            // and a correction is a teleport, which sets awaitingTeleport and drags the camera.
            // Holding the height here means the server has nothing to correct.
            if (player.getY() < surfaceY - 1.0E-3D) {
                player.setPos(player.getX(), surfaceY, player.getZ());
            }
            Vec3 v = player.getDeltaMovement();
            if (v.y < 0.0D) {
                // Standing on something: no downward velocity, exactly like a solid block.
                // Upward is left alone so a jump still works.
                player.setDeltaMovement(v.x + motion.x, 0.0D, v.z + motion.z);
                player.hurtMarked = true;
                return;
            }
        }
        if (motion.lengthSqr() < 1.0E-9D) {
            return;
        }
        Vec3 v = player.getDeltaMovement();
        player.setDeltaMovement(v.x + motion.x, v.y, v.z + motion.z);
        player.hurtMarked = true;
    }
}
