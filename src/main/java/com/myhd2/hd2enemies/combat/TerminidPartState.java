package com.myhd2.hd2enemies.combat;

import com.myhd2.hd2enemies.data.TerminidDefinition;
import com.myhd2.hd2enemies.data.TerminidPartDefinition;

import java.util.ArrayList;
import java.util.List;

/**
 * Per-entity runtime state of every body part of one Terminid.
 * <p>
 * Owned by the entity itself - deliberately NOT a static {@code Map<Entity, State>}, so a
 * world unload cannot leak it.
 * <p>
 * <b>Separated from the definition on purpose.</b> The definition is immutable, shared and
 * hot-reloadable; this holds what actually happened to <i>this</i> creature (current part
 * HP, which limbs are gone). Reloading a species therefore re-arms the armour model without
 * resurrecting anyone's severed leg - the single most important property of the split.
 * <p>
 * Broken-ness is a {@code long} bitmask indexed by each part's <b>local</b> index, not by a
 * global enum ordinal. That is what lets a 4-part creature and a 40-part creature coexist;
 * the index is assigned by the definition at load time and is the only thing that travels
 * over the wire.
 * <p>
 * <b>Shared HP pools.</b> Several parts may declare the same {@code hpGroup}, in which case
 * they share one pool: damaging <i>any</i> of them subtracts from the same number, and when
 * that number reaches zero <b>every</b> member breaks together. This is how "one leg, three
 * hitboxes" is expressed without giving a part more than one volume - see
 * {@link TerminidPartDefinition#hpGroup()}.
 * <p>
 * The HP array is still indexed by part index, but only a pool's <b>representative</b>
 * (lowest-index member) slot is ever written; the other members' slots stay zero and are
 * never read, because every accessor below goes through
 * {@link TerminidDefinition#hpSlotOf}. With no groups declared the mapping is the identity
 * and this class behaves exactly as it did before pools existed.
 */
public final class TerminidPartState {

    private final TerminidDefinition definition;
    private final float[] hp;

    /** Bit i set = the part with local index i is destroyed. Authoritative on the server. */
    private long brokenMask;

    public TerminidPartState(TerminidDefinition definition) {
        this.definition = definition;
        // partIndexSpan(), NOT partCount(): indices may be sparse (see the method's doc),
        // so sizing by the number of parts leaves the highest-indexed part out of bounds.
        this.hp = new float[definition.partIndexSpan()];
        // `seen` matters: parts() is index-ascending, so the FIRST member of a pool is its
        // representative and its partHp is the pool's. Without the guard, the second member
        // would overwrite the pool with its own number, and which one won would depend on
        // declaration order rather than on the documented rule.
        boolean[] seen = new boolean[hp.length];
        for (TerminidPartDefinition part : definition.parts()) {
            int slot = definition.hpSlotOf(part);
            if (slot < 0 || slot >= hp.length || seen[slot]) {
                continue;
            }
            seen[slot] = true;
            hp[slot] = part.partHp();
        }
    }

    public TerminidDefinition definition() {
        return definition;
    }

    public long brokenMask() {
        return brokenMask;
    }

    /**
     * Adopts the server's broken mask wholesale.
     * <p>
     * Client-side only, called when the synced value changes. HP is never synced - the
     * client has no business knowing how much of a leg is left, only whether it is there.
     */
    public void applySyncedMask(long mask) {
        this.brokenMask = mask;
    }

    public boolean isBroken(TerminidPartDefinition part) {
        return part != null && (brokenMask & part.bit()) != 0;
    }

    /** Remaining HP of the part's <b>pool</b> - two members of one group report the same number. */
    public float hpOf(TerminidPartDefinition part) {
        int slot = definition.hpSlotOf(part);
        if (slot < 0 || slot >= hp.length) {
            return 0.0F;
        }
        return hp[slot];
    }

    /** Restore one saved HP pool without re-triggering attacks, stagger or rewards. */
    public void restorePool(TerminidPartDefinition representative, float remaining) {
        int slot = definition.hpSlotOf(representative);
        if (slot < 0 || slot >= hp.length || slot != representative.index()
                || !Float.isFinite(remaining) || remaining < 0 || !(representative.partHp() > 0)) return;
        hp[slot] = Math.min(remaining, representative.partHp());
        if (remaining == 0) breakPool(slot);
    }

    /**
     * Applies damage to a part's pool.
     *
     * @return the parts <b>this call</b> broke, so the caller fires each break effect exactly
     *         once (task section 74). Empty when nothing broke - which is also what a repeat
     *         hit on an already-empty pool returns, so a break can never re-trigger.
     *         <p>
     *         A list rather than a boolean because one hit can empty a shared pool and take
     *         several parts with it; a boolean would have to pick one of them to report and
     *         the others' bones would stay attached.
     */
    public List<TerminidPartDefinition> damage(TerminidPartDefinition part, float amount) {
        if (part != null && part.hasTag("main_relay")) return List.of();
        int slot = definition.hpSlotOf(part);
        if (slot < 0 || slot >= hp.length) {
            return List.of();
        }
        float left = hp[slot] - amount;
        hp[slot] = Math.max(0.0F, left);
        if (left > 0.0F) {
            return List.of();
        }
        return breakPool(slot);
    }

    /**
     * Marks a part broken without touching its HP (debug / forced states).
     * <p>
     * Breaks the whole pool, not just the named part: a half-broken group is a state nothing
     * else in this class produces, and the debug command that drives this ("break this
     * movement limb") means the limb, not one of its boxes.
     */
    public List<TerminidPartDefinition> markBroken(TerminidPartDefinition part) {
        if (part != null && part.hasTag("main_relay")) return List.of();
        int slot = definition.hpSlotOf(part);
        if (slot < 0) {
            return List.of();
        }
        hp[slot] = 0.0F;
        return breakPool(slot);
    }

    /**
     * Sets the broken bits of every member of {@code slot} that is not broken yet.
     *
     * @return the ones newly broken, or an empty list when the pool was already fully broken
     */
    private List<TerminidPartDefinition> breakPool(int slot) {
        List<TerminidPartDefinition> newly = null;
        for (TerminidPartDefinition member : definition.hpPoolMembers(slot)) {
            if ((brokenMask & member.bit()) != 0) {
                continue;
            }
            brokenMask |= member.bit();
            if (newly == null) {
                newly = new ArrayList<>(2);
            }
            newly.add(member);
        }
        return newly == null ? List.of() : newly;
    }

    /**
     * Debug only (0005H section 250): clear a part's broken bit AND restore its HP.
     * <p>
     * Restoring the HP is the whole point. Clearing only the mask would leave the pool at
     * zero, so the next real hit re-breaks the part on contact - which looks like the reset
     * did nothing and sends you looking for a bug in the renderer instead.
     * <p>
     * Resets the <b>whole pool</b> for the same reason, one level up: putting back a single
     * member of a shared group would leave the other two broken, and the next hit on any of
     * them would break the whole group again - the reset would look like it half worked.
     */
    public boolean resetPart(TerminidPartDefinition part) {
        int slot = definition.hpSlotOf(part);
        if (slot < 0 || slot >= hp.length) {
            return false;
        }
        TerminidPartDefinition representative = definition.partByIndex(slot);
        hp[slot] = representative == null ? 0.0F : representative.partHp();
        for (TerminidPartDefinition member : definition.hpPoolMembers(slot)) {
            brokenMask &= ~member.bit();
        }
        return true;
    }

    /** How many destroyed parts carry the given tag. */
    public int brokenCountWithTag(String tag) {
        if (brokenMask == 0L) {
            return 0;
        }
        int n = 0;
        for (TerminidPartDefinition part : definition.parts()) {
            if ((brokenMask & part.bit()) != 0 && part.hasTag(tag)) {
                n++;
            }
        }
        return n;
    }

    /**
     * Movement multiplier derived from the CURRENT broken count - never compounded per tick.
     * <p>
     * The table lives in the species JSON, so a 6-legged creature can define its own
     * thresholds instead of inheriting the Warrior's "1 leg / 2+ legs" rule.
     * <p>
     * ⚠️ This counts <b>parts</b>, not pools, and that is deliberate: the Bile Titan's table
     * is written as 3 / 6 / 9 precisely because one leg is three parts. A grouped leg breaks
     * all three at once, so it lands on the 3rd entry exactly as "all three segments gone"
     * did before - the end state is identical, only the two intermediate steps disappear.
     */
    public double movementMultiplier(String movementTag) {
        return definition.settings().movementMultiplier(brokenCountWithTag(movementTag));
    }

    /** True when at least one part with the tag is destroyed. */
    public boolean anyBrokenWithTag(String tag) {
        return brokenCountWithTag(tag) > 0;
    }
}
