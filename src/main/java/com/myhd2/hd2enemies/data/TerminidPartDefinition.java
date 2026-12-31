package com.myhd2.hd2enemies.data;

import net.minecraft.world.phys.AABB;

import java.util.List;
import java.util.Set;

/**
 * Immutable definition of one hit region of one Terminid species.
 * <p>
 * <b>Why this replaced the {@code BodyPart} enum.</b> The enum worked while the project had
 * exactly one enemy. It does not survive a roster: a Scavenger has no claws, a Hive Guard
 * has front plates, a future flyer has wings and a tail. Every new creature would have
 * meant new enum constants, and every {@code switch} over that enum would have had to grow
 * a branch. Parts are now identified by a <b>stable string id</b> that comes from the
 * species JSON, and each definition assigns its own local bit index - so a species is free
 * to have 4 parts or 40 without touching any shared code.
 * <p>
 * The id is the contract. {@code "leg_fl"} means the same thing to the JSON, the commands,
 * the balance editor and the renderer; the index is an implementation detail of the wire
 * format and may differ between species.
 * <p>
 * Loaded once per resource reload and cached - never parsed on the hit path.
 *
 * @param id               stable identifier, lowercase, e.g. {@code "leg_fl"}
 * @param index            local bit index within its species (0..63), assigned at load
 * @param bones            GeckoLib bone names that make up this part
 * @param armor            armor value (AV) tested against weapon penetration, 0..10
 * @param partHp           independent HP pool for this part
 * @param durability       HD2 "Durable%": fraction of incoming damage resolved with the
 *                         weapon's DURABLE damage instead of its standard damage
 * @param toMain           HD2 "% to Main": fraction of the damage dealt here that is
 *                         <b>also</b> passed through to the main health pool
 * @param damageMultiplier per-part escape hatch; 1.0 in the HD2 1:1 data
 * @param onDestroyed      what happens when partHp reaches zero
 * @param tags             behaviour labels ({@code limb}, {@code movement_limb},
 *                         {@code attack_limb}, {@code weak_point}, ...). Used to express
 *                         "anything tagged movement_limb slows the creature" without
 *                         hardcoding four leg names
 * @param brokenHideBones  bones to skip rendering once this part is destroyed
 * @param armorPenaltyFrom id of a part that protects this one. When that part is destroyed,
 *                         this part's AV drops by 1. The Warrior's head plate is the only
 *                         user today, and it is data rather than a {@code part == HEAD}
 *                         check so that "armour plate over a weak spot" stays a property of
 *                         the creature instead of a fact about one enum constant
 * @param brokenShowBones  damage-variant bones to REVEAL when this part breaks, e.g.
 *                         {@code front_leg_1_l__dmg}. The exporter puts variant geometry on
 *                         child bones named {@code <bone>__dmg} / {@code <bone>__gib} because
 *                         a Bedrock bone carries exactly one {@code poly_mesh}. The renderer
 *                         hides every {@code __} bone unless the part named here is broken,
 *                         so a variant nothing references can never be drawn on top of the
 *                         intact mesh. Empty for parts whose break is expressed by hiding
 *                         bones instead (armour plates over flesh).
 * @param hitVolume        precomputed local-space AABB (relative to entity origin)
 * @param crawlVolume      the same box re-baked for the crawl/crawl_front collapse pose.
 *                         The resolver applies no bone transform, so the mesh is the only
 *                         thing an animation moves - while the creature is collapsed the
 *                         bind-pose box no longer describes what the player is looking at,
 *                         and aiming at one leg takes a different one off. Falls back to
 *                         {@code hitVolume} when the species has no collapse pose, which
 *                         is why it is allowed to be null.
 * @param overflowCap      HD2 "Overflow Cap": maximum damage this part may pass to main
 *                         health in one hit. {@code <= 0} means uncapped, which is what
 *                         the Warrior uses for every part - do not change it to a positive
 *                         number without the wiki saying so.
 */
public record TerminidPartDefinition(
        String id,
        int index,
        List<String> bones,
        int armor,
        float partHp,
        /**
         * 共享血量组名。**留空 = 自己一个池子**，行为和以前完全一样。
         * <p>
         * <b>为什么是"组"而不是"一个部位多个箱子"。</b>箱子和部位是一一对应的
         * （{@code hitVolumes} 是 {@code {partId: {min,max}}}，一个部位一个 AABB），
         * 想用多个箱子盖住一条腿，最省事的做法是**给这条腿建多个部位**，各自一个箱子；
         * 缺的只是"它们算一条腿的血"这件事。所以这里加的是血池归属，不是几何。
         * <p>
         * 同组的部位：**打任何一个都扣同一个池子**；池子空了**整组一起断**
         * （各自的骨骼都会隐藏、各自的 {@code onDestroyed} 都会触发）。
         * <p>
         * 组的血量取**组里 index 最小那个部位**的 {@code partHp}，其余成员的值被忽略 ——
         * 组内 {@code partHp} 不一致时 {@code verify_enemy_defs.py} 会告警。
         * <p>
         * ⚠️ <b>这是平衡改动，不只是重构。</b>以前三个部位是三个池子，要打三份血；
         * 分组之后是**一个池子**，总血量变成一份。分组时 {@code partHp} 要按"整条腿"
         * 的量来给，不是按每段。
         */
        String hpGroup,
        float durability,
        float toMain,
        float damageMultiplier,
        OnDestroyed onDestroyed,
        Set<String> tags,
        List<String> brokenHideBones,
        List<String> brokenShowBones,
        String armorPenaltyFrom,
        AABB hitVolume,
        AABB crawlVolume,
        float overflowCap,
        /**
         * Fraction of incoming EXPLOSION damage this part shrugs off, 0..1 (HD2 爆抗).
         * <p>
         * The chart puts 25% on most of a Behemoth and <b>100% on the core</b> - which is why
         * it says explosive weapons other than the grenade are poor against an exposed core
         * even though the core is only AV1. Not modelling it meant every blast landed at full
         * value, so a grenade launcher could grind a Behemoth down from the front with its
         * splash alone while its AP3 rounds ricocheted off the plate.
         * <p>
         * Applies to EXPLOSION and SHRAPNEL only, never to a direct gun hit: this is what the
         * armour does to a blast wave, not a general damage reduction.
         */
        float explosionResistance
) {

    /**
     * Effect of losing this part.
     * <p>
     * Kept as a small enum rather than free-form scripting because these six cover every
     * behaviour the project has needed, and an enum keeps the JSON readable and typo-proof.
     * The base entity handles the universal three ({@code NONE}, {@code HIDE_BONE},
     * {@code KILL_ENTITY}, {@code SLOW_MOVEMENT}); anything genuinely species-specific
     * (disabling one claw rather than the other) goes through
     * {@code TerminidEntity#onSpeciesPartDestroyed} so the base class never has to know
     * about claws.
     */
    public enum OnDestroyed {
        NONE,
        /** Hide the bone (e.g. a head plate knocked off). */
        HIDE_BONE,
        /** Stop choosing the left-side attack. Species hook. */
        DISABLE_ATTACK_LEFT,
        /** Stop choosing the right-side attack. Species hook. */
        DISABLE_ATTACK_RIGHT,
        /** Reduce movement speed according to the definition's movement penalty table. */
        SLOW_MOVEMENT,
        /** Losing this part is fatal. */
        KILL_ENTITY,
        /**
         * Losing this part starts the creature bleeding out rather than killing it.
         * <p>
         * HD2's chart is explicit that a leg or the tail does not kill a Behemoth
         * outright: it puts the creature into a bleeding state with its own 1000-point
         * pool that drains at 100 per second, during which it will not die from main
         * health loss - the bleed is what finishes it. Modelled as its own effect rather
         * than as KILL_ENTITY with a delay so the two are distinguishable in the data:
         * losing the HEAD is instant, losing a LEG is a clock.
         */
        BLEED,
        /**
         * Losing this part stops the creature's ranged attack for good. Species hook.
         * <p>
         * <b>This is HD2's own rule, not an invention.</b> The Bile Titan's chart marks
         * {@code Upper Sac} and {@code Lower Sac} (750 HP each, AV1) as ordinary parts -
         * not fatal - and the behaviour section says destroying them leaves it able to
         * fight with its legs only. So a sac is a cheap, unarmoured, non-lethal target
         * that removes the thing the unit is named after.
         * <p>
         * It is a separate enum member rather than a reuse of {@code DISABLE_ATTACK_LEFT}
         * because it disables a <em>whole</em> attack mode, not one side of a symmetric
         * pair: killing the left sac must not leave a working half-spray. Like the other
         * species hooks it is consumed in {@code onSpeciesPartDestroyed}, so the base
         * class still knows nothing about bile.
         */
        DISABLE_BILE
    }

    /** Max bit index supported by the {@code long} broken mask. */
    public static final int MAX_PARTS = 64;

    public TerminidPartDefinition {
        bones = bones == null ? List.of() : List.copyOf(bones);
        tags = tags == null ? Set.of() : Set.copyOf(tags);
        brokenHideBones = brokenHideBones == null ? List.of() : List.copyOf(brokenHideBones);
        brokenShowBones = brokenShowBones == null ? List.of() : List.copyOf(brokenShowBones);
        // 空串 = 不分组。归一化（去空白 + 小写）是为了 "Leg_FL" 和 "leg_fl" 不会变成两个池子。
        hpGroup = hpGroup == null ? "" : hpGroup.trim().toLowerCase(java.util.Locale.ROOT);
        hitVolume = hitVolume == null ? new AABB(0, 0, 0, 0, 0, 0) : hitVolume;
        // A species with no collapse pose keeps one volume for every state.
        crawlVolume = crawlVolume == null ? hitVolume : crawlVolume;
    }

    /** 血池键：有组名就用组名，没有就是自己的 id —— 也就是独立血池。 */
    public String hpKey() {
        return hpGroup.isEmpty() ? id : hpGroup;
    }

    /** 是否和别的部位共享血池。 */
    public boolean sharesHp() {
        return !hpGroup.isEmpty();
    }

    /** The box that describes this part right now. */
    public AABB volume(boolean collapsed) {
        return collapsed ? crawlVolume : hitVolume;
    }

    public boolean hasTag(String tag) {
        return tags.contains(tag);
    }

    /** True when this part's AV is reduced by 1 while {@code brokenPartId} is destroyed. */
    public boolean isProtectedBy(String brokenPartId) {
        return armorPenaltyFrom != null && !armorPenaltyFrom.isBlank()
                && armorPenaltyFrom.equals(brokenPartId);
    }

    /** True when this part's AV depends on another part still being intact. */
    public boolean hasArmorDependency() {
        return armorPenaltyFrom != null && !armorPenaltyFrom.isBlank();
    }

    /** True when this volume can actually be hit (a zero-size box means "not modelled yet"). */
    public boolean hasVolume() {
        return hasVolume(false);
    }

    public boolean hasVolume(boolean collapsed) {
        AABB box = volume(collapsed);
        return box.getXsize() > 0 && box.getYsize() > 0 && box.getZsize() > 0;
    }

    /** Convenience: the part's own bit, for mask arithmetic. */
    public long bit() {
        return 1L << index;
    }
}
