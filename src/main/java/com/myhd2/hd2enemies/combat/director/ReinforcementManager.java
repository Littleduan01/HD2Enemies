package com.myhd2.hd2enemies.combat.director;

import com.myhd2.hd2enemies.combat.FarParticles;
import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.combat.composition.CompositionPlan;
import com.myhd2.hd2enemies.combat.encounter.EncounterConfig;
import com.myhd2.hd2enemies.combat.encounter.EncounterReservation;
import com.myhd2.hd2enemies.combat.encounter.EncounterType;
import com.myhd2.hd2enemies.combat.encounter.EncounterWavePlan;
import com.myhd2.hd2enemies.combat.group.CallState;
import com.myhd2.hd2enemies.combat.group.GroupState;
import com.myhd2.hd2enemies.combat.group.TerminidGroup;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;

/**
 * Owns the whole reinforcement chain (task sections 25-36, 56-61).
 * <p>
 * Kept out of {@code WarriorEntity} deliberately: the entity plays an animation and
 * reports that it is still alive, nothing more. Everything about who calls, whether the
 * call survived, where the breach opens and which wave spawns next lives here.
 * <p>
 * The chain is: pick caller -> animate -> survive the window -> request breach ->
 * warn -> wave 1 -> wave 2. <b>Only a completed window requests a breach</b>, so
 * killing the caller mid-animation really does prevent the reinforcement.
 */
public final class ReinforcementManager {

    /** Ticks a caller must survive; matches the 3s call_reinforcement clip. */
    private static final int CALL_WINDOW_TICKS = 60;

    /** A caller will not be picked closer to the target than this. */
    private static final double MIN_CALLER_TARGET_DISTANCE = 6.0D;

    /**
     * Yellow dust for the reinforcement call.
     * <p>
     * Dust rather than a coloured vanilla particle because it is the only stock type
     * whose colour can actually be chosen - "yellow smoke" is otherwise not expressible.
     */
    static final net.minecraft.core.particles.DustParticleOptions CALL_DUST =
            new net.minecraft.core.particles.DustParticleOptions(
                    new org.joml.Vector3f(1.0F, 0.82F, 0.12F), 1.4F);

    private final TerminidCombatDirector director;
    private final List<BugBreach> breaches = new ArrayList<>();
    private boolean invasionActive;

    /** A single level-wide signal. Ending one concurrent call must not clear another. */
    void updateInvasion(boolean calling, long now) {
        boolean active = calling || !breaches.isEmpty();
        // Refresh the local listener if the mission crew was installed after the first event.
        if (invasionActive == active && (!active || now % 20 != 0)) return;
        invasionActive = active;
        var kind = active ? com.myhd2.hd2weapons.audio.CombatAudioEvent.Kind.INVASION_ACTIVE
                : com.myhd2.hd2weapons.audio.CombatAudioEvent.Kind.INVASION_ENDED;
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.post(
                new com.myhd2.hd2weapons.audio.CombatAudioEvent(director.level(), kind, Vec3.ZERO, false));
    }

    public ReinforcementManager(TerminidCombatDirector director) {
        this.director = director;
    }

    public int activeBreachCount() {
        return breaches.size();
    }

    public int pendingBreachCount() {
        int n = 0;
        for (BugBreach breach : breaches) {
            if (!breach.isComplete()) {
                n++;
            }
        }
        return n;
    }

    // ------------------------------------------------------------------ call

    /** Advances (or starts) the reinforcement call for a group in COMBAT. */
    public void tickCall(TerminidGroup group, long now, CombatConfig config) {
        switch (group.callState()) {
            case SUCCESS -> {
                // One successful call per encounter (task section 30). Nothing further.
            }
            case CALLING -> advanceCall(group, now, config);
            case IDLE, INTERRUPTED -> tryStartCall(group, now, config);
        }
    }

    private void tryStartCall(TerminidGroup group, long now, CombatConfig config) {
        // A reinforcement group must NEVER call for more reinforcements. Without this
        // guard a breach-spawned group starts its own call the moment it exists (its
        // caller selection falls back to "any member" when there is no target yet),
        // producing a chain that is only stopped by the budget - not by design.
        if (group.isReinforcementGroup()) {
            return;
        }
        if (group.reinforcementCalled()) {
            return;
        }
        if (group.callAttempts() >= config.maxCallAttempts()) {
            return;
        }
        if (!director.reinforcementCooldownElapsed(now, config)) {
            return;
        }

        TerminidEntity caller = pickCaller(group, config);
        if (caller == null) {
            return;
        }

        group.incrementCallAttempts();
        group.setCallState(CallState.CALLING);
        group.setReinforcementCaller(caller.getUUID(), now);
        // Baseline: only parts lost AFTER this point count as an interrupt, otherwise a
        // Warrior that already lost a leg could never complete a call.
        group.setCallStartBrokenMask(caller.brokenMask());
        caller.beginReinforcementCall();

        HD2Enemies.logger().info(
                "[HD2Enemies][Group {}] caller={} species={} weight={} attempt {}/{}",
                group.shortId(), caller.getUUID().toString().substring(0, 8),
                caller.speciesId(), caller.reinforcementCallerWeight(),
                group.callAttempts(), config.maxCallAttempts());
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.post(
                new com.myhd2.hd2weapons.audio.CombatAudioEvent(
                        director.level(),
                        com.myhd2.hd2weapons.audio.CombatAudioEvent.Kind.BREACH,
                        caller.position(), true));
    }

    private void advanceCall(TerminidGroup group, long now, CombatConfig config) {
        UUID callerId = group.reinforcementCaller();
        if (callerId == null) {
            onCallerLost(group, "caller vanished");
            return;
        }
        net.minecraft.world.entity.Entity entity = director.level().getEntity(callerId);
        if (!(entity instanceof TerminidEntity caller) || !caller.isAlive()) {
            onCallerLost(group, "death");
            return;
        }
        // Interrupts (task section 28): stagger, or a part destroyed DURING the window.
        if (caller.isStaggered() || caller.isDying()) {
            onCallerLost(group, "stagger/dying");
            return;
        }
        long newBreaks = caller.brokenMask() & ~group.callStartBrokenMask();
        if (newBreaks != 0) {
            onCallerLost(group, "part destroyed mid-call");
            return;
        }

        if (now - group.callStartedTick() < CALL_WINDOW_TICKS) {
            // Visible tell while the call is running: yellow dust pouring from the
            // mouth, so the player can see WHICH creature is calling and react.
            emitCallSmoke(caller, now, group.callStartedTick());
            return;
        }

        // A patrol and a garrison can start together. Only the first successful call owns
        // the mission-wide cooldown and may reserve a full minute of waves.
        if (!director.reinforcementCooldownElapsed(now, config)) {
            onCallerLost(group, "another group completed its call");
            return;
        }
        // Survived the whole window - only now is the breach authorised.
        caller.endReinforcementCall();
        group.markReinforcementCalled();
        director.noteSuccessfulCall(now);

        ServerPlayer target = resolveTarget(group);
        Vec3 origin = caller.position();
        HD2Enemies.logger().info(
                "[HD2Enemies][Group {}] reinforcement call SUCCESS - requesting breach",
                group.shortId());
        requestBreach(group, origin, target, config);
    }

    /**
     * The call did not survive (task sections 28, 56).
     * <p>
     * The caller is released either way; whether another attempt is allowed is decided
     * by {@code maxCallAttempts}, which is what stops "kill one caller, another steps
     * up, forever".
     */
    public void onCallerLost(TerminidGroup group, String reason) {
        if (group.callState() != CallState.CALLING) {
            return;
        }
        UUID callerId = group.reinforcementCaller();
        if (callerId != null) {
            net.minecraft.world.entity.Entity entity = director.level().getEntity(callerId);
            if (entity instanceof TerminidEntity caller) {
                caller.endReinforcementCall();
            }
        }
        group.setCallState(CallState.INTERRUPTED);
        group.setReinforcementCaller(null, director.level().getGameTime());
        HD2Enemies.logger().info(
                "[HD2Enemies][Group {}] reinforcement call INTERRUPTED ({}) - attempts used {}",
                group.shortId(), reason, group.callAttempts());
    }

    /**
     * Caller selection (task sections 26, 31-34).
     * <p>
     * Eligibility: alive, not staggered, not dying, not mid-swing, able to patrol (a frenzied
     * Warrior is charging, not calling), and not standing on top of the target.
     * <p>
     * <b>Among eligible members the highest {@code reinforcementCallerWeight} wins; ties are
     * broken by distance to the target.</b> Weight first rather than distance first, because
     * the roster has opinions about this that distance cannot express: a Scavenger is
     * supposed to be the one that runs off, and a Hive Guard is supposed to never do it.
     * With weight 0 a species is simply never a candidate - which is why the Hive Guard can
     * have the animation and still not use it.
     * <p>
     * The weight is data ({@code global.reinforcementCallerWeight}, default 1.0), so
     * re-balancing who calls does not touch this file.
     */
    private TerminidEntity pickCaller(TerminidGroup group, CombatConfig config) {
        ServerPlayer target = resolveTarget(group);
        // No target means nothing to call about. Falling back to "any member" here was
        // what let a targetless group start a call.
        if (target == null) {
            return null;
        }
        List<TerminidEntity> members = director.liveMembers(group);
        TerminidEntity best = null;
        double bestWeight = Double.NEGATIVE_INFINITY;
        double bestDistance = Double.MAX_VALUE;

        for (TerminidEntity candidate : members) {
            double weight = candidate.reinforcementCallerWeight();
            if (weight <= 0.0D) {
                continue; // this species does not call
            }
            if (candidate.isStaggered() || candidate.isDying() || !candidate.canPatrol()) {
                continue;
            }
            if (candidate.isAttacking()) {
                continue;
            }
            double distance = candidate.position().distanceTo(target.position());
            if (distance < MIN_CALLER_TARGET_DISTANCE) {
                continue; // too close - it would be a free kill, not a call
            }
            if (weight > bestWeight || (weight == bestWeight && distance < bestDistance)) {
                best = candidate;
                bestWeight = weight;
                bestDistance = distance;
            }
        }
        return best;
    }

    /**
     * Yellow dust pouring from the caller's mouth (task feedback).
     * <p>
     * Emitted from a point in FRONT of the head rather than the body centre, because
     * the howl pose throws the snout up and back - spawning at the entity position
     * would put the smoke inside the chest.
     * <p>
     * <b>Rising, not hanging.</b> Minecraft's particle packet cannot set a direction -
     * the "speed" argument only scales a random spread - and dust particles fall under
     * gravity. So the plume is faked by walking the emission point upward as the call
     * progresses: over the 3s window the source climbs 2.5 blocks, which reads as
     * smoke rising out of the mouth.
     * <p>
     * Throttled to every other tick: at 20 tps an unthrottled stream is ~4x the
     * particles for no visible gain.
     */
    private void emitCallSmoke(TerminidEntity caller, long now, long callStartTick) {
        if (now % 2L != 0L) {
            return;
        }
        if (!(caller.level() instanceof net.minecraft.server.level.ServerLevel level)) {
            return;
        }
        net.minecraft.world.phys.Vec3 look = caller.getLookAngle();
        double reach = 1.3D;
        double x = caller.getX() + look.x * reach;
        double baseY = caller.getY() + caller.getBbHeight() * 0.85D;
        double z = caller.getZ() + look.z * reach;

        // 0..1 through the call window; the source climbs with it.
        double progress = Math.min(1.0D, (now - callStartTick) / (double) CALL_WINDOW_TICKS);
        double lift = progress * 2.5D;

        // Main plume, biased upward: a taller y spread plus a little downward speed so
        // the puffs linger above the head instead of shooting away.
        // The call is a beacon - its whole point is to be noticed from a distance, and
        // Level#sendParticles was capping it at 32 blocks.
        FarParticles.send(level, CALL_DUST, x, baseY + lift, z,
                5, 0.16D, 0.32D, 0.16D, 0.004D);
        // A thin smoke trail riding the same column for volume.
        FarParticles.send(level, net.minecraft.core.particles.ParticleTypes.CAMPFIRE_COSY_SMOKE,
                x, baseY + lift * 0.8D, z, 1, 0.08D, 0.24D, 0.08D, 0.002D);
    }

    private ServerPlayer resolveTarget(TerminidGroup group) {
        UUID uuid = group.targetPlayerUuid();
        if (uuid == null) {
            return null;
        }
        ServerPlayer player = director.level().getServer().getPlayerList().getPlayer(uuid);
        return player != null && player.isAlive() && player.level() == director.level()
                ? player : null;
    }

    // ------------------------------------------------------------------ breach

    /**
     * Creates and schedules a breach (task sections 32-36; ).
     *
     * <p>The roster is now a single frozen {@link EncounterWavePlan} instead of the POC wave
     * table: one planner call for the whole breach, one deterministic partition, and no
     * re-planning afterwards - so a reload landing mid-breach cannot change the species of the
     * next wave, and the entity count reserved here is exactly what the waves will add up to.
     *
     * <p>The runtime reservation is taken for the entire plan before anything is placed, which
     * is what makes a breach all-or-nothing. {@link EncounterReservation} then tracks the
     * hand-backs so the mixed path cannot leak reservation the way it used to.
     */
    public void requestBreach(TerminidGroup sourceGroup, Vec3 origin, ServerPlayer target,
                              CombatConfig config) {
        EncounterConfig encounterConfig = config.encounters();
        long seed = director.nextEncounterSeed(EncounterType.BREACH, origin);

        EncounterWavePlan plan = null;
        int plannedEntities;
        int plannedCost;
        if (director.spawns().ready()) {
            try {
                CompositionPlan composition = director.spawns().plan(EncounterType.BREACH,
                        encounterConfig.breachBaseBudget(), seed);
                plan = EncounterWavePlan.of(EncounterType.BREACH, composition,
                        encounterConfig.breachEntitiesPerWave(), encounterConfig.maxBreachWaves(),
                        seed);
            } catch (IllegalArgumentException e) {
                // The planner refused (unknown profile, bad budget). Refusing the whole breach is
                // correct: falling back to the legacy table here would silently produce a
                // different roster than the one the difficulty asked for.
                director.metrics().recordPlanRefusal();
                HD2Enemies.logger().warn(
                        "[HD2Enemies] breach plan refused, call wasted: {}", e.getMessage());
                return;
            }
            plannedEntities = plan.plannedEntities();
            plannedCost = plan.plannedCost();
        } else {
            // Composition snapshot not published yet (mission started mid-reload). Loud, and
            // marked in every line it produces.
            plannedEntities = config.reinforcementWaveTotal();
            plannedCost = 0;
        }
        if (plannedEntities <= 0) {
            director.metrics().recordPlanRefusal();
            HD2Enemies.logger().info(
                    "[HD2Enemies] breach plan is empty (encounterSeed={}) - call wasted", seed);
            return;
        }
        if (!director.budget().tryReserve(plannedEntities, 1, true)) {
            director.metrics().recordPlanRefusal();
            HD2Enemies.logger().info(
                    "[HD2Enemies] breach refused by budget ({})", director.budget().describe());
            return;
        }
        Vec3 pos = BugBreach.findBreachPosition(director.level(), origin, config);
        if (pos == null) {
            director.budget().release(plannedEntities, 1);
            director.metrics().recordPlanRefusal();
            HD2Enemies.logger().info("[HD2Enemies] breach position not found - call wasted");
            return;
        }
        EncounterReservation reservation = EncounterReservation.open(plannedEntities, plannedCost, 1);
        director.metrics().recordPlanned(reservation.accounting());
        BugBreach breach = new BugBreach(director,
                sourceGroup == null ? null : sourceGroup.groupId(), pos,
                target == null ? null : target.getUUID(), config, plan, reservation);
        breaches.add(breach);
        director.metrics().recordBreachStarted();
        HD2Enemies.logger().info(
                "[HD2Enemies] breach started at ({}, {}, {}) legacy={} {} budget={}",
                String.format("%.0f", pos.x), String.format("%.0f", pos.y),
                String.format("%.0f", pos.z), plan == null,
                plan == null ? "waveSizes=" + config.waveSizes() + " plannedEntities="
                        + plannedEntities : plan.describe(),
                director.budget().describe());
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.post(
                new com.myhd2.hd2weapons.audio.CombatAudioEvent(
                        director.level(),
                        com.myhd2.hd2weapons.audio.CombatAudioEvent.Kind.BREACH,
                        pos, true));
    }

    /**
     * True when a group belongs to a live breach - either it called the breach in, or the breach
     * created it.
     *
     * <p>The patrol scheduler asks this before recycling anything: deleting a breach's own group
     * would abort reinforcements that are already on their way.
     */
    public boolean isGroupTiedToActiveBreach(UUID groupId) {
        if (groupId == null) {
            return false;
        }
        for (BugBreach breach : breaches) {
            if (breach.isComplete()) {
                continue;
            }
            if (groupId.equals(breach.sourceGroupId())
                    || groupId.equals(breach.ownedGroupId())) {
                return true;
            }
        }
        return false;
    }

    /** Advances every live breach. Called every server tick. */
    public void tick(long now) {
        if (breaches.isEmpty()) {
            return;
        }
        Iterator<BugBreach> it = breaches.iterator();
        while (it.hasNext()) {
            BugBreach breach = it.next();
            breach.tick(now);
            if (breach.isComplete()) {
                // "complete" and "cancelled" are different outcomes and the log has to say which:
                // a breach that was cancelled during its warning introduced nothing, and reading
                // "breach complete" for it would hide every mission-close cancellation.
                HD2Enemies.logger().info("[HD2Enemies] breach {} ({})",
                        breach.wasCancelled() ? "removed after cancellation" : "complete",
                        breach.accounting().describe());
                it.remove();
            }
        }
    }

    /**
     * Mission close: abort every breach and release whatever it still holds
     * (task sections 61-62, 104). Without this a scheduled wave could fire into a
     * world that no longer exists.
     */
    public void cancelAll() {
        for (BugBreach breach : breaches) {
            breach.cancel();
        }
        breaches.clear();
        updateInvasion(false, director.level().getGameTime());
    }
}
