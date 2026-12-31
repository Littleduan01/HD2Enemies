package com.myhd2.hd2enemies.surface;

import net.minecraft.world.phys.Vec3;

/**
 * One player's relationship to one carrier's back.
 *
 * <p><b>Holds no entity reference.</b> Only the carrier's id. A strong reference kept in an
 * attachment would keep a dead or unloaded creature alive, and would survive exactly the
 * events that must clear it - logout, death, respawn, dimension change (work order section
 * 94). Resolving the id to an entity every tick also makes "the carrier is gone" a case the
 * code has to handle rather than one it silently keeps a stale pointer through.
 *
 * <p>Mutable by design: this is per-tick working state, and allocating a new record every
 * tick for every rider is the kind of thing that only shows up as GC noise in a profile.
 */
public final class RideState {

    /** Carrier entity id, or -1 when unattached. */
    private int carrierId = -1;

    /** Which patch of that carrier's surface, or -1. */
    private int surfaceId = -1;

    /**
     * The player's position in carrier-local space.
     * <p>
     * <b>Not a fixed value.</b> The player walks around on the back, so this is re-projected
     * from the world position every tick after their own movement has been applied. Treating
     * it as constant is the bug that makes WASD on the back impossible.
     */
    private Vec3 localAnchor = Vec3.ZERO;

    private RideMode mode = RideMode.NONE;

    /**
     * Ticks during which re-acquiring is refused.
     * <p>
     * Set on jump and on eject. Without it the very next acquire scan finds the player 0.1
     * blocks above the surface and puts them straight back - which reads as "you cannot jump
     * off" and "the shake did nothing".
     */
    private int reacquireCooldown;

    /** Monotonic counter, so a stale client packet can be ignored (work order section 115). */
    private int sequence;

    public int carrierId() {
        return carrierId;
    }

    public int surfaceId() {
        return surfaceId;
    }

    public Vec3 localAnchor() {
        return localAnchor;
    }

    public RideMode mode() {
        return mode;
    }

    public int reacquireCooldown() {
        return reacquireCooldown;
    }

    public int sequence() {
        return sequence;
    }

    public boolean isSupported() {
        return mode == RideMode.SUPPORTED;
    }

    public boolean isAttached() {
        return carrierId >= 0;
    }

    public void attach(int carrierId, int surfaceId, Vec3 localAnchor) {
        this.carrierId = carrierId;
        this.surfaceId = surfaceId;
        this.localAnchor = localAnchor;
        this.mode = RideMode.SUPPORTED;
        this.sequence++;
    }

    public void setLocalAnchor(Vec3 anchor) {
        this.localAnchor = anchor;
    }

    public void setMode(RideMode mode) {
        this.mode = mode;
    }

    public void setReacquireCooldown(int ticks) {
        this.reacquireCooldown = Math.max(0, ticks);
    }

    private int cooldownTick = Integer.MIN_VALUE;

    public void tickCooldownOnce(int tick) {
        if (tick == cooldownTick) return;
        cooldownTick = tick;
        tickCooldown();
    }

    public void tickCooldown() {
        if (reacquireCooldown > 0) {
            reacquireCooldown--;
        }
    }

    /** Back to unattached, keeping the cooldown so a detach cannot be undone immediately. */
    public void clear(int cooldownTicks) {
        this.carrierId = -1;
        this.surfaceId = -1;
        this.localAnchor = Vec3.ZERO;
        this.mode = cooldownTicks > 0 ? RideMode.FORCED_DETACH : RideMode.NONE;
        this.reacquireCooldown = Math.max(0, cooldownTicks);
        this.sequence++;
    }
}
