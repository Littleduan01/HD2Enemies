package com.myhd2.hd2enemies.entity.terminid.goal;

import com.myhd2.hd2enemies.entity.terminid.WarriorEntity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.Goal;

import java.util.EnumSet;

/**
 * A short lunge that closes a gap - the "dash" the Warrior's imported 冲刺 clip belongs to.
 * <p>
 * <b>Why this is a goal and not a locomotion state.</b> The locomotion state machine answers
 * "what does the creature look like right now" from speed and yaw, and the dash needs to be
 * an <i>event</i>: it starts, it runs for a fixed time, and it goes on cooldown. Folding it
 * into {@code computeLocomotion()} would make it a function of speed, and any Warrior that
 * happened to run fast would dash forever.
 * <p>
 * It is deliberately separate from enrage, which is what the user asked for: enrage is a
 * last-stand state that raises speed AND attack rate for as long as it lasts, while this is a
 * 0.6 s burst available to any healthy Warrior. Reusing the frenzy clip for both would have
 * meant the two were indistinguishable in game.
 * <p>
 * The lunge drives {@code MoveControl} rather than setting delta movement directly, so
 * collisions, step-up and water are all still handled by the engine. Writing
 * {@code setDeltaMovement} here would have looked fine in an empty field and gone through
 * walls everywhere else.
 */
public class DashGoal extends Goal {

    /** 0.6 s. Long enough to read as a lunge, short enough not to be a second locomotion mode. */
    private static final int DASH_TICKS = 12;
    /** 6 s. Without a cooldown this replaces walking entirely, which is what a burst must not do. */
    private static final int COOLDOWN_TICKS = 120;
    private static final double MIN_RANGE = 4.0D;
    private static final double MAX_RANGE = 14.0D;
    /** MoveControl speed modifier. Above the 1.2 the melee goal uses, below "teleporting". */
    private static final double DASH_SPEED = 1.9D;

    private final WarriorEntity mob;
    private int ticksLeft;
    private int cooldown;

    // setFlags() is not final on Goal, so javac flags the constructor as letting `this`
    // escape. It is the only way to declare goal flags, and every goal in this package does
    // it - GroupPatrolGoal carries the same un-suppressed warning. Suppressed here rather
    // than left in, so a new warning in this file stays meaningful.
    @SuppressWarnings("this-escape")
    public DashGoal(WarriorEntity mob) {
        this.mob = mob;
        // MOVE + LOOK: it steers, so it must not run alongside another goal that steers.
        setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
    }

    @Override
    public boolean canUse() {
        if (mob.collapsed()) return false;
        if (cooldown > 0) {
            cooldown--;
            return false;
        }
        if (com.myhd2.hd2enemies.climb.ClimbController.reserveStep(mob)) return false;
        if (!mob.canFight() || mob.isEmerging() || mob.isEnraged()) {
            return false;
        }
        LivingEntity target = mob.getTarget();
        if (target == null || !target.isAlive()) {
            return false;
        }
        double distance = mob.distanceTo(target);
        return distance >= MIN_RANGE && distance <= MAX_RANGE;
    }

    @Override
    public void start() {
        ticksLeft = DASH_TICKS;
        mob.beginDash(DASH_TICKS);
    }

    @Override
    public boolean canContinueToUse() {
        LivingEntity target = mob.getTarget();
        return ticksLeft > 0 && target != null && target.isAlive() && mob.canFight() && !mob.collapsed();
    }

    @Override
    public void tick() {
        // A running goal may tick again before the selector checks continuation.
        if (mob.collapsed()) {
            ticksLeft = 0;
            mob.endDash();
            return;
        }
        ticksLeft--;
        LivingEntity target = mob.getTarget();
        if (target == null) {
            return;
        }
        mob.getLookControl().setLookAt(target, 30.0F, 30.0F);
        mob.getMoveControl().setWantedPosition(
                target.getX(), target.getY(), target.getZ(), DASH_SPEED);
    }

    @Override
    public void stop() {
        // The dash window is owned by the entity (it drives the locomotion state), so it is
        // ended here rather than left to expire - otherwise cancelling the goal early would
        // leave the creature playing the charge clip while standing still.
        mob.endDash();
        cooldown = COOLDOWN_TICKS;
    }
}
