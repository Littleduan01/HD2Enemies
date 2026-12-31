package com.myhd2.hd2enemies.combat.director;

import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.UUID;

/**
 * Wiring between the vanilla/NeoForge event stream and the combat directors
 * (task sections 11, 62, 67, 104).
 * <p>
 * Everything that can change group membership or threat funnels through here, so the
 * director itself never has to poll the world to notice that a Warrior died.
 */
@EventBusSubscriber(modid = HD2Enemies.MOD_ID)
public final class TerminidCombatEvents {

    private TerminidCombatEvents() {
    }

    /** Drives every director. Cheap: directors early-out on non-strategic ticks. */
    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        var levels = event.getServer().getAllLevels();
        for (ServerLevel level : levels) {
            TerminidCombatDirectors.tick(level);
        }
        // Backstop for worlds torn down without a NeoForge unload event (task section
        // 104). Without it a deleted mission world could leave its director - and its
        // groups, breaches and reserved budget - alive for the life of the server.
        TerminidCombatDirectors.reapUnloaded(levels);
    }

    /**
     * A Terminid died: credit the killer's threat, then drop it from its group
     * (task sections 11, 55).
     * <p>
     * Tested against {@link TerminidEntity}, not {@code WarriorEntity}. Typed to the Warrior
     * this silently ignored every other species: a dead Scavenger stayed a group member
     * forever (so the group never dissolved and caller selection kept seeing a corpse), and
     * killing one credited no threat at all. Exactly the class of bug the species registry
     * exists to prevent - and invisible until a second species existed.
     */
    @SubscribeEvent
    public static void onLivingDeath(LivingDeathEvent event) {
        if (!(event.getEntity() instanceof TerminidEntity terminid)) {
            return;
        }
        if (!(terminid.level() instanceof ServerLevel level)) {
            return;
        }
        TerminidCombatDirector director = TerminidCombatDirectors.peek(level);
        if (director == null) {
            return;
        }
        if (event.getSource().getEntity() instanceof ServerPlayer killer) {
            director.onMemberKilledBy(killer);
        }
        director.onMemberRemoved(terminid.getUUID());
    }

    /**
     * A player left: scrub them from every threat map and target slot so no group is
     * left chasing a UUID that will never resolve again (task section 67).
     */
    @SubscribeEvent
    public static void onPlayerLoggedOut(
            net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedOutEvent event) {
        UUID uuid = event.getEntity().getUUID();
        for (TerminidCombatDirector director : TerminidCombatDirectors.all()) {
            director.onPlayerGone(uuid);
        }
    }

    /**
     * A level unloaded - for a mission world that means the mission is over, so the
     * director and everything it owns is released (task sections 61-62, 104).
     */
    @SubscribeEvent
    public static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) {
            TerminidCombatDirectors.closeFor(level);
        }
    }

    /** Last-resort backstop on shutdown. */
    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        TerminidCombatDirectors.closeAll();
    }
}
