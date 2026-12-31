package com.myhd2.hd2enemies.entity;

import com.myhd2.hd2enemies.data.TerminidPartDefinition;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.entity.PartEntity;

/**
 * One body part of a Terminid, as a real entity the engine can raycast against.
 *
 * <p><b>Why this exists.</b> A single entity AABB cannot describe a creature whose width and
 * length differ, because {@code EntityType.Builder.sized} takes ONE horizontal number and
 * applies it to both X and Z - so the Behemoth Charger, 2.70 wide and 3.65 long, is boxed as
 * a 3.65 square. Measured, 35.6% of that box is space the model does not fill, and before
 * this every shot into it did damage. The part volumes were never the problem: they sit
 * within 0.08 blocks of the mesh. The problem was that TaCZ's raycast only ever saw the one
 * big box.
 *
 * <p>Multipart is the platform's own answer to exactly this - the Ender Dragon has had
 * head/neck/body/tail/wing parts since 1.9, and NeoForge exposes {@code PartEntity},
 * {@code IEntityExtension#isMultipartEntity()} and {@code getParts()} as public API. With
 * parts registered, the raycast tests each part's own box, so a shot into the empty corner
 * hits nothing at all instead of resolving to whatever was nearest.
 *
 * <p><b>The parent owns everything.</b> A part is not saved, is not independently tracked
 * between client and server, and is positioned by its parent every tick - that is what
 * {@link PartEntity} means. {@link #tick()} is deliberately empty: a part that ticked on its
 * own would be a second authority on where it is.
 */
public final class TerminidPartEntity extends PartEntity<TerminidEntity> {

    private final TerminidPartDefinition part;

    /**
     * The part's box in world space, recomputed by the parent each tick.
     * <p>
     * Cached rather than derived, because {@code makeBoundingBox()} is called by the engine
     * at times the parent is not involved (position updates, chunk logic) and it must return
     * something valid even then.
     */
    private AABB worldBox;

    public TerminidPartEntity(TerminidEntity parent, TerminidPartDefinition part) {
        super(parent);
        this.part = part;
        this.worldBox = parent.getBoundingBox();
        setBoundingBox(this.worldBox);
    }

    public TerminidPartDefinition part() {
        return part;
    }

    /**
     * Pushes the part's current world box.
     * <p>
     * An axis-aligned envelope of the part's rotated box - {@code AABB} cannot rotate, so at
     * 45 degrees yaw the box is larger than the part. That is unavoidable and it is still a
     * large improvement: the error is now proportional to one limb rather than to the whole
     * creature.
     */
    public void setWorldBox(AABB box) {
        this.worldBox = box;
        setBoundingBox(box);
    }

    @Override
    protected AABB makeBoundingBox() {
        return worldBox != null ? worldBox : super.makeBoundingBox();
    }

    /** Raycastable while parent is alive and not in its dying corpse hold. */
    @Override
    public boolean isPickable() {
        TerminidEntity parent = getParent();
        return parent != null && parent.isAlive() && !parent.isDying();
    }

    /**
     * A part is a HIT DETECTION PROXY, not an obstacle.
     *
     * <p><b>This is what was stopping anyone standing on the Behemoth's back.</b> Since the
     * species went multipart, each part is a real entity with a real bounding box in the level,
     * and {@code Level.getEntityCollisions} collects those boxes when an entity moves. A player
     * standing on the back is inside the torso plate's box, so the engine resolved them
     * sideways out of it every tick - the surface was right and physically unusable, and
     * exempting only the PARENT from pushing (which is all the first fix did) changed nothing,
     * because the parent was never the thing in the way.
     *
     * <p>The creature still blocks: the parent's collision box is what stops a player walking
     * into its flank. The parts only exist so a ray can tell the head from a leg.
     */
    @Override
    public boolean canCollideWith(Entity other) {
        return false;
    }

    /**
     * Never saved on its own - a part is an extension of its parent.
     * <p>
     * Saving one would produce a free-floating body part on the next load, with no parent to
     * follow and no way to know which creature it belonged to.
     */
    @Override
    public boolean shouldBeSaved() {
        return false;
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        // Nothing. Every piece of state a part has lives on the parent, which is the only
        // thing that is synced.
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        // Never saved - see shouldBeSaved().
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        // Never saved - see shouldBeSaved().
    }

    /** The parent drives this part; it must not also drive itself. */
    @Override
    public void tick() {
        // Intentionally empty.
    }

    /**
     * Damage to a part is damage to the creature.
     * <p>
     * The part is recorded on the parent first so the gun handler can name it in its readout
     * and logs. The actual part resolution still runs off TaCZ's exact hit location, which is
     * more precise than "which box did the ray enter" - this only has to make sure the damage
     * reaches the right entity.
     */
    @Override
    public boolean hurt(DamageSource source, float amount) {
        TerminidEntity parent = getParent();
        if (parent == null || !parent.isAlive() || parent.isDying()) {
            return false;
        }
        parent.notePartHit(part);
        return parent.hurt(source, amount);
    }

    /** Parts are not independently tracked, so they are not independently removed either. */
    @Override
    public boolean isMultipartEntity() {
        return false;
    }

    @Override
    public Entity getRootVehicle() {
        return getParent() != null ? getParent().getRootVehicle() : this;
    }
}
