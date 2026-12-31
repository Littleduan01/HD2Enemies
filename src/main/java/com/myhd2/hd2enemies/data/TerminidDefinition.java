package com.myhd2.hd2enemies.data;

import com.myhd2.hd2enemies.combat.composition.SpeciesSpawnProfile;
import com.myhd2.hd2enemies.combat.composition.SpawnRole;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Everything one Terminid species needs at runtime, loaded from
 * {@code data/hd2enemies/enemies/<name>.json} (or its {@code config/} overlay).
 * <p>
 * Immutable and shared by every entity of the species - entities keep only their own
 * runtime state ({@link com.myhd2.hd2enemies.combat.TerminidPartState}). That split is
 * what makes hot reload sane: swapping the definition changes armour, durability and
 * hit volumes for everyone, while nobody's current part HP or missing leg is touched.
 * <p>
 * All lookup tables are built <b>once at load time</b> so the hit path never walks the
 * JSON structures and never allocates a {@code ResourceLocation}.
 */
public final class TerminidDefinition {

    private final ResourceLocation speciesId;
    private final String displayName;
    private final TerminidSettings settings;
    private final TerminidHitTransform hitTransform;
    private final SpeciesSpawnProfile spawnProfile;

    /** Parts in index order; {@code byIndex[i].index() == i}. */
    private final List<TerminidPartDefinition> parts;
    private final Map<String, TerminidPartDefinition> byId;
    private final TerminidPartDefinition[] byIndex;

    /** Bone name -> the part that owns it, for resolving a bone to a part. */
    private final Map<String, TerminidPartDefinition> byBone;

    /** Bone name -> part to hide when that part is destroyed (renderer's skip list). */
    private final Map<String, TerminidPartDefinition> hideByBone;

    /** Variant bone name -> the part that reveals it when broken (renderer's show list). */
    private final Map<String, TerminidPartDefinition> showByBone;
    private final SwarmVisuals visuals;

    /** Where this definition came from, so "why is the number not what I expect" is answerable. */
    private final String source;

    /** Non-fatal problems found while loading (see {@code TerminidDefinitionRegistry}). */
    private final List<String> warnings;

    /**
     * 共享血池归属：{@code partIndex -> 该血池的代表部位 index}。
     * <p>
     * 代表 = 组内 <b>index 最小</b>的那个部位，它的 {@code partHp} 就是整个池子的血量。
     * 没分组的部位代表就是自己 —— 所以这个数组在"没人用分组"时是恒等映射，
     * 老数据的行为一字不变。
     */
    private final int[] hpSlotByIndex;

    /** 血池内容：代表 index -> 该池的全部成员（按 index 升序）。 */
    private final Map<Integer, List<TerminidPartDefinition>> hpPoolMembers;

    /** 血池总数。 */
    private final int hpPoolCount;

    public TerminidDefinition(ResourceLocation speciesId, String displayName,
                              TerminidSettings settings, TerminidHitTransform hitTransform,
                              List<TerminidPartDefinition> parts, String source,
                              List<String> warnings) {
        this(speciesId, displayName, settings, hitTransform,
                disabledSpawnProfile(speciesId), parts, source, warnings);
    }

    public TerminidDefinition(ResourceLocation speciesId, String displayName,
                              TerminidSettings settings, TerminidHitTransform hitTransform,
                              SpeciesSpawnProfile spawnProfile,
                              List<TerminidPartDefinition> parts, String source,
                              List<String> warnings) {
        this.speciesId = speciesId;
        this.displayName = displayName == null || displayName.isBlank()
                ? speciesId.getPath() : displayName;
        this.settings = settings == null ? TerminidSettings.DEFAULT : settings;
        this.hitTransform = hitTransform == null ? TerminidHitTransform.DEFAULT : hitTransform;
        this.spawnProfile = spawnProfile == null ? disabledSpawnProfile(speciesId) : spawnProfile;
        this.source = source == null ? "packaged" : source;
        this.warnings = warnings == null ? List.of() : List.copyOf(warnings);

        List<TerminidPartDefinition> ordered = new ArrayList<>(parts == null ? List.of() : parts);
        ordered.sort((a, b) -> Integer.compare(a.index(), b.index()));
        this.parts = Collections.unmodifiableList(ordered);

        Map<String, TerminidPartDefinition> ids = new HashMap<>();
        Map<String, TerminidPartDefinition> bones = new HashMap<>();
        Map<String, TerminidPartDefinition> hides = new HashMap<>();
        Map<String, TerminidPartDefinition> shows = new HashMap<>();
        int maxIndex = -1;
        for (TerminidPartDefinition p : ordered) {
            ids.put(p.id(), p);
            for (String bone : p.bones()) {
                bones.put(bone, p);
            }
            for (String bone : p.brokenHideBones()) {
                hides.put(bone, p);
            }
            for (String bone : p.brokenShowBones()) {
                shows.put(bone, p);
            }
            maxIndex = Math.max(maxIndex, p.index());
        }
        this.byId = Collections.unmodifiableMap(ids);
        this.byBone = Collections.unmodifiableMap(bones);
        this.hideByBone = Collections.unmodifiableMap(hides);
        this.showByBone = Collections.unmodifiableMap(shows);
        long occupied = 0;
        for (TerminidPartDefinition part : ordered) occupied |= part.bit();
        this.visuals = ordered.isEmpty() || !"hd2enemies".equals(speciesId.getNamespace())
                ? SwarmVisuals.LEGACY
                : SwarmVisuals.packaged(speciesId.getPath(),
                        id -> ids.containsKey(id) ? ids.get(id).bit() : 0, occupied);
        this.byIndex = new TerminidPartDefinition[Math.max(0, maxIndex + 1)];
        for (TerminidPartDefinition p : ordered) {
            this.byIndex[p.index()] = p;
        }

        // ---- 共享血池（TASK: 一条腿多个箱子共享一条腿的血）----
        //
        // 按 hpKey 归组。**没写 hpGroup 的部位，hpKey 就是它自己的 id，于是自成一池** ——
        // 这是刻意的：所有老数据（5 个物种）都不带这个字段，走的就是这条路径，
        // 行为与分组功能加入之前逐位相同。分组是纯增量。
        int span = Math.max(0, maxIndex + 1);
        this.hpSlotByIndex = new int[span];
        java.util.Arrays.fill(this.hpSlotByIndex, -1);
        Map<String, Integer> slotOfKey = new HashMap<>();
        Map<Integer, List<TerminidPartDefinition>> pools = new LinkedHashMap<>();
        for (TerminidPartDefinition p : ordered) {
            String key = p.hpKey();
            Integer slot = slotOfKey.get(key);
            if (slot == null) {
                // 代表 = 组内 index 最小的那个（ordered 已按 index 升序，所以第一个就是）。
                slot = p.index();
                slotOfKey.put(key, slot);
            }
            this.hpSlotByIndex[p.index()] = slot;
            pools.computeIfAbsent(slot, k -> new ArrayList<>()).add(p);
        }
        Map<Integer, List<TerminidPartDefinition>> frozen = new LinkedHashMap<>();
        for (Map.Entry<Integer, List<TerminidPartDefinition>> e : pools.entrySet()) {
            frozen.put(e.getKey(), Collections.unmodifiableList(e.getValue()));
        }
        this.hpPoolMembers = Collections.unmodifiableMap(frozen);
        this.hpPoolCount = frozen.size();
    }

    /** 该部位属于哪个血池（返回代表部位的 index）；不属于任何池时 -1。 */
    public int hpSlotOf(TerminidPartDefinition part) {
        if (part == null || part.index() < 0 || part.index() >= hpSlotByIndex.length) {
            return -1;
        }
        return hpSlotByIndex[part.index()];
    }

    /** 某个血池的全部成员，按 index 升序；槽位不存在时是空表。 */
    public List<TerminidPartDefinition> hpPoolMembers(int slot) {
        return hpPoolMembers.getOrDefault(slot, List.of());
    }

    /** 血池总数。没有分组时等于部位数。 */
    public int hpPoolCount() {
        return hpPoolCount;
    }

    /** 有共享血池的池子数（>0 说明这个物种用了分组）。 */
    public int sharedHpPoolCount() {
        int n = 0;
        for (List<TerminidPartDefinition> members : hpPoolMembers.values()) {
            if (members.size() > 1) {
                n++;
            }
        }
        return n;
    }

    public ResourceLocation speciesId() {
        return speciesId;
    }

    /**
     * A definition with no parts, used when a species has no usable JSON.
     * <p>
     * Exists so that a data mistake degrades into "this creature cannot be hit or drawn
     * wrong" rather than a NullPointerException on the first shot or the first frame.
     */
    public static TerminidDefinition empty(ResourceLocation speciesId, String source) {
        return new TerminidDefinition(speciesId, speciesId.getPath(),
                TerminidSettings.DEFAULT, TerminidHitTransform.DEFAULT,
                disabledSpawnProfile(speciesId), List.of(),
                source, List.of("no usable definition was loaded for this species"));
    }

    private static SpeciesSpawnProfile disabledSpawnProfile(ResourceLocation speciesId) {
        return new SpeciesSpawnProfile(speciesId.toString(), 1, 0.0D, 1, -1,
                0, 0, SpawnRole.SPECIAL, java.util.Set.of());
    }

    public String displayName() {
        return displayName;
    }

    public TerminidSettings settings() {
        return settings;
    }

    public TerminidHitTransform hitTransform() {
        return hitTransform;
    }

    /** Data-driven, immutable spawn metadata used by the composition planner. */
    public SpeciesSpawnProfile spawnProfile() {
        return spawnProfile;
    }

    /**
     * A copy of this definition drawn at a different render scale.
     * <p>
     * Used by {@link TerminidScaleOverrides} so {@code /hd2enemy scale} can resize a species
     * without writing a whole definition to disk. Everything else - parts, armour, hit
     * volumes, warnings - is shared by reference, so this is cheap and cannot lose a field
     * the way a serialise/deserialise round trip can.
     * <p>
     * The lookup tables are rebuilt in the constructor. That is fine here and would not be
     * if this ran per frame: it only runs on load, on {@code /hd2enemy reload}, and when the
     * scale command is used.
     */
    public TerminidDefinition withScale(double scale) {
        if (scale <= 0.0 || scale == hitTransform.scale()) {
            return this;
        }
        TerminidHitTransform t = hitTransform;
        return new TerminidDefinition(speciesId, displayName, settings,
                new TerminidHitTransform(t.mirrorX(), t.mirrorZ(), t.yawOffsetDeg(), scale),
                spawnProfile, parts, source, warnings);
    }

    public List<TerminidPartDefinition> parts() {
        return parts;
    }

    public int partCount() {
        return parts.size();
    }

    /**
     * How many index slots this definition occupies - {@code max(index) + 1}, which is
     * <b>not</b> the same as {@link #partCount()}.
     * <p>
     * Part indices are deliberately allowed to be sparse. Deleting a part must not
     * renumber the survivors, because the index is a bit position in the synced broken
     * mask: renumbering would make every existing mask point at the wrong parts. So a
     * definition can perfectly well have 9 parts occupying indices 0..10 with a hole in
     * the middle.
     * <p>
     * Anything that builds an array keyed by {@code index} must use this, not
     * {@code partCount()}. The Warrior hit exactly this after its head-armour part was
     * removed - {@code new float[partCount()]} with a surviving part at index 9 threw
     * {@code ArrayIndexOutOfBoundsException: Index 9 out of bounds for length 9} and the
     * creature could not be summoned at all.
     */
    public int partIndexSpan() {
        int span = 0;
        for (TerminidPartDefinition part : parts) {
            span = Math.max(span, part.index() + 1);
        }
        return span;
    }

    public String source() {
        return source;
    }

    public List<String> warnings() {
        return warnings;
    }

    /** Part by stable id, or null when this species has no such part. */
    public TerminidPartDefinition part(String id) {
        return id == null ? null : byId.get(id);
    }

    /** Part by its local bit index, or null when out of range. */
    public TerminidPartDefinition partByIndex(int index) {
        return index >= 0 && index < byIndex.length ? byIndex[index] : null;
    }

    /** The part that owns a GeckoLib bone, or null. */
    public TerminidPartDefinition partByBone(String bone) {
        return bone == null ? null : byBone.get(bone);
    }

    /** The part whose destruction hides a bone, or null. */
    public TerminidPartDefinition hideOwnerOfBone(String bone) {
        return bone == null ? null : hideByBone.get(bone);
    }

    /**
     * The part that reveals a damage-variant bone when broken, or null.
     * <p>
     * Returns null for a variant bone no part asks for, and that is the safety property:
     * {@code TerminidRenderer} hides every bone in this lookup's miss case, so a variant that
     * the geo ships but the JSON never references cannot be drawn on top of the intact mesh.
     */
    public TerminidPartDefinition showOwnerOfBone(String bone) {
        return bone == null ? null : showByBone.get(bone);
    }

    public SwarmVisuals visuals() {
        return visuals;
    }

    private record LegacyBoneVis(long hideBit, long showBit, boolean defaultVisible) {}
    private final java.util.concurrent.ConcurrentHashMap<String, LegacyBoneVis> legacyVisCache =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Whether the renderer visits this bone and its children, assuming it visited the parent.
     * Flesh destruction can hide an exposed mesh even when broken armour still reveals it.
     */
    public boolean rendersBone(String bone, long brokenMask) {
        if (visuals != SwarmVisuals.LEGACY) return visuals.visible(bone, brokenMask);
        LegacyBoneVis vis = legacyVisCache.get(bone);
        if (vis == null) {
            TerminidPartDefinition hideOwner = hideOwnerOfBone(bone);
            TerminidPartDefinition showOwner = showOwnerOfBone(bone);
            vis = new LegacyBoneVis(
                    hideOwner == null ? 0L : hideOwner.bit(),
                    showOwner == null ? 0L : showOwner.bit(),
                    bone.endsWith("__intact") || !bone.contains("__"));
            legacyVisCache.put(bone, vis);
        }
        if ((brokenMask & vis.hideBit) != 0L) {
            return false;
        }
        return vis.defaultVisible || (brokenMask & vis.showBit) != 0L;
    }

    /** True when this definition declares a part with that id. */
    public boolean hasPart(String id) {
        return id != null && byId.containsKey(id);
    }
}
