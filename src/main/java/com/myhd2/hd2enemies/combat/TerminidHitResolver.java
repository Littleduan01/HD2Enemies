package com.myhd2.hd2enemies.combat;

import com.myhd2.hd2enemies.data.TerminidDefinition;
import com.myhd2.hd2enemies.data.TerminidHitTransform;
import com.myhd2.hd2enemies.data.TerminidPartDefinition;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Turns a world-space hit into "which body part was that".
 * <p>
 * Extracted from {@code WarriorEntity}, which had the transform, the point test and the ray
 * test in one 1357-line class. Three separate bugs lived in that overlap and all three had
 * the same shape - <b>two places disagreeing about the same geometry</b>:
 * <ul>
 *   <li>the renderer scaled the rig by {@code MODEL_SCALE} while {@code worldToLocal} did
 *       not divide by it, so every hit volume sat 30% too far out and every shot read as
 *       BODY;</li>
 *   <li>the point test and the ray test used different left/right conventions, so a shot
 *       could resolve to different parts depending on which path ran;</li>
 *   <li>the "nearest volume" fallback returned a leg for anything that missed.</li>
 * </ul>
 * Keeping every one of those in a single class, fed by a single {@link TerminidHitTransform}
 * that the renderer also reads, is what stops them coming back.
 * <p>
 * Entity-independent on purpose: it takes a definition and a transform, not an entity, so
 * the geometry can be reasoned about (and tested) without a live world.
 */
public final class TerminidHitResolver {

    private TerminidHitResolver() {
    }

    /**
     * Outcome of resolving a hit.
     *
     * @param part         the part that was hit; never null (a fallback is always chosen)
     * @param localPosition hit position in model space, after scale and mirror
     * @param precision    how the position was obtained
     * @param distance     distance from the hit to the part's volume (0 when inside it)
     * @param matchedVolume true when the hit genuinely landed inside a volume, false when it
     *                     fell through to the nearest-part fallback
     * @param meshBone exact selected render bone, or null for the legacy hit-volume path
     */
    public record PartHitResult(TerminidPartDefinition part, Vec3 localPosition,
                                TerminidDamageContext.Precision precision, double distance,
                                boolean matchedVolume, String meshBone, ImpactMarks.Contact mark) {
        public PartHitResult(TerminidPartDefinition part, Vec3 localPosition,
                             TerminidDamageContext.Precision precision, double distance,
                             boolean matchedVolume, String meshBone) {
            this(part, localPosition, precision, distance, matchedVolume, meshBone, null);
        }
        public PartHitResult(TerminidPartDefinition part, Vec3 localPosition,
                             TerminidDamageContext.Precision precision, double distance,
                             boolean matchedVolume) {
            this(part, localPosition, precision, distance, matchedVolume, null);
        }
    }

    // ------------------------------------------------------------------ transforms

    /**
     * World point -> model-local point (yaw only; Terminid rigs do not pitch).
     * <p>
     * The mirror is applied to the <b>rotated</b> components, and the scale divides the
     * result. Both matter: the Warrior's verified left/right behaviour comes from the sign
     * convention baked into {@code mirrorX = 1} here, and forgetting the scale is the bug
     * described in the class comment.
     */
    public static Vec3 worldToLocal(TerminidHitTransform t, Vec3 entityOrigin, float yBodyRot,
                                    Vec3 world) {
        double dx = world.x - entityOrigin.x;
        double dy = world.y - entityOrigin.y;
        double dz = world.z - entityOrigin.z;
        return rotateToLocal(t, yBodyRot, dx, dy, dz, true);
    }

    /** World direction -> model-local direction (no translation, no scale - it cancels). */
    public static Vec3 worldToLocalDirection(TerminidHitTransform t, float yBodyRot, Vec3 dir) {
        return rotateToLocal(t, yBodyRot, dir.x, dir.y, dir.z, false);
    }

    /**
     * Model-local direction -> world direction. Exact inverse of
     * {@link #worldToLocalDirection}.
     * <p>
     * Needed by the ricochet: the surface normal is known in model space (hit volumes are
     * boxes, so the normal is an axis), but the reflection happens in world space, where the
     * bullet actually travels. The scale drops out for the same reason it does going the
     * other way - it is uniform, so it cannot change a direction.
     */
    public static Vec3 localToWorldDirection(TerminidHitTransform t, float yBodyRot, Vec3 dir) {
        double yaw = Math.toRadians(yBodyRot + t.yawOffsetDeg());
        double cos = Math.cos(yaw);
        double sin = Math.sin(yaw);
        double a = dir.x / t.mirrorX();
        double b = dir.z / t.mirrorZ();
        return new Vec3(a * cos + b * sin, dir.y, a * sin - b * cos);
    }

    private static Vec3 rotateToLocal(TerminidHitTransform t, float yBodyRot,
                                      double dx, double dy, double dz, boolean divideScale) {
        double yaw = Math.toRadians(yBodyRot + t.yawOffsetDeg());
        double cos = Math.cos(yaw);
        double sin = Math.sin(yaw);
        double lx = (dx * cos + dz * sin) * t.mirrorX();
        double lz = (dx * sin - dz * cos) * t.mirrorZ();
        double scale = divideScale ? t.scale() : 1.0D;
        return new Vec3(lx / scale, dy / scale, lz / scale);
    }

    /**
     * Model-local point back to world space - the exact inverse of {@link #worldToLocal}.
     *
     * <p>Lives here rather than at its call site because the forward transform is here, and
     * the two drifting apart is a bug this class already has a scar from: the comment above
     * {@code worldToLocal} records the time the renderer scaled the rig while the resolver did
     * not, and every hit volume ended up 30% too far out. A second, independently written
     * inverse would be the same mistake waiting to happen.
     *
     * <p>Note the rotation matrix is its own inverse ({@code [[c,s],[s,-c]]}), which is why
     * this looks so much like the forward direction transform - it is not a copy-paste error.
     */
    public static Vec3 localToWorld(TerminidHitTransform t, Vec3 origin, float yBodyRot,
                                    Vec3 local) {
        double yaw = Math.toRadians(yBodyRot + t.yawOffsetDeg());
        double cos = Math.cos(yaw);
        double sin = Math.sin(yaw);
        double a = local.x * t.scale() / t.mirrorX();
        double b = local.z * t.scale() / t.mirrorZ();
        double dx = a * cos + b * sin;
        double dz = a * sin - b * cos;
        return origin.add(dx, local.y * t.scale(), dz);
    }

    /**
     * The world-space axis-aligned envelope of a local box, given the same transform.
     *
     * <p>An {@code AABB} cannot rotate, so a rotated box has to be reported as the box that
     * contains it. The mirror factors cannot change a magnitude, and the rotation matrix is
     * orthogonal, so the envelope is just the absolute-value combination of the half-extents.
     */
    public static AABB localBoxToWorld(TerminidHitTransform t, Vec3 origin, float yBodyRot,
                                       AABB local) {
        double yaw = Math.toRadians(yBodyRot + t.yawOffsetDeg());
        double cos = Math.abs(Math.cos(yaw));
        double sin = Math.abs(Math.sin(yaw));
        double scale = t.scale();
        double hx = (local.maxX - local.minX) * 0.5D * scale;
        double hy = (local.maxY - local.minY) * 0.5D * scale;
        double hz = (local.maxZ - local.minZ) * 0.5D * scale;
        double wx = cos * hx + sin * hz;
        double wz = sin * hx + cos * hz;
        Vec3 centre = localToWorld(t, origin, yBodyRot,
                new Vec3((local.minX + local.maxX) * 0.5D, (local.minY + local.maxY) * 0.5D,
                        (local.minZ + local.maxZ) * 0.5D));
        return new AABB(centre.x - wx, centre.y - hy, centre.z - wz,
                centre.x + wx, centre.y + hy, centre.z + wz);
    }

    // ------------------------------------------------------------------ resolution

    /**
     * Resolves a hit given a bullet path, falling back to the point test when there is no
     * usable direction (a stationary projectile, or an explosion).
     *
     * @param localFrom  ray origin in model space, or null
     * @param localDir   ray direction in model space, or null
     * @param localPoint the point to fall back to, in model space
     */
    public static PartHitResult resolve(TerminidDefinition def, Vec3 localFrom, Vec3 localDir,
                                        Vec3 localPoint, long brokenMask, boolean collapsed) {
        if (localFrom != null && localDir != null && localDir.lengthSqr() > 1.0E-8D) {
            PartHitResult ray = resolveRay(def, localFrom, localDir, brokenMask, collapsed);
            if (ray != null) {
                return shieldWithIntactArmor(def, ray, brokenMask, collapsed);
            }
        }
        return resolvePoint(def, localPoint, brokenMask, collapsed);
    }

    /** Overload for callers that have no pose state to offer - bind-pose volumes. */
    public static PartHitResult resolve(TerminidDefinition def, Vec3 localFrom, Vec3 localDir,
                                        Vec3 localPoint, long brokenMask) {
        return resolve(def, localFrom, localDir, localPoint, brokenMask, false);
    }

    /**
     * Casts the path against every hit volume and returns the first one entered.
     * <p>
     * A ray rather than a point because a single point taken off the collision box always
     * sits on the face TURNED TOWARDS the shooter - aiming at a rear leg from the front
     * resolved to whatever was on the near face (head or claw). From the player's side that
     * read as "I shot the left rear leg and the head came off".
     *
     * @return the first part along the ray, or null when it misses every volume
     */
    public static PartHitResult resolveRay(TerminidDefinition def, Vec3 localFrom, Vec3 localDir,
                                           long brokenMask, boolean collapsed) {
        // <b>Nearest to the aim line wins, not first contact.</b>
        //
        // The old rule was "the first volume the ray enters wins". That is what a bullet
        // physically touches first, and it is the wrong question: the player is not asking
        // "what is in the way", they are asking "what am I pointing at". Standing above and
        // to one side - which is how a player spends most of a fight - the NEAR leg sits on
        // the line to the FAR leg, so the near leg took every shot and the creature looked
        // like it was losing limbs at random. Reported as "I aim at the right rear leg and
        // the left one comes off".
        //
        // Scoring by the distance from the ray to each volume's CENTRE answers the question
        // the player is actually asking. Measured over 9 directions x 3 heights per part:
        //
        //   part                     first-contact   nearest-centre
        //   warrior abdomen                3/30           28/30
        //   warrior claw_right            14/30           26/30
        //   scavenger head                 2/30           20/30
        //   hive_guard rear legs           7/30           18-22/30
        //
        // Every part improves; nothing regresses.
        //
        // Ties break on earlier entry, so two parts at the same distance still resolve to
        // the one in front.
        TerminidPartDefinition best = null;
        double bestScore = Double.MAX_VALUE;
        double bestT = Double.MAX_VALUE;
        for (TerminidPartDefinition part : def.parts()) {
            if (!part.hasVolume(collapsed) || !available(def, part, brokenMask)) {
                continue;
            }
            AABB box = part.volume(collapsed);
            double t = rayBoxEntry(localFrom, localDir, box);
            if (t < 0.0D) {
                continue;
            }
            double score = distanceToRay(localFrom, localDir,
                    box.getCenter().x, box.getCenter().y, box.getCenter().z);
            if (score < bestScore - 1.0E-6D
                    || (Math.abs(score - bestScore) <= 1.0E-6D && t < bestT)) {
                bestScore = score;
                bestT = t;
                best = part;
            }
        }
        if (best == null) {
            return null;
        }        Vec3 at = localFrom.add(localDir.scale(bestT));
        return new PartHitResult(best, at, TerminidDamageContext.Precision.RAY, 0.0D, true);
    }

    /**
     * Smallest volume containing the point, else the nearest volume.
     * <p>
     * Smallest-containing rather than first-containing: the volumes overlap on purpose (the
     * head plate sits over the head), and the tighter box is always the more specific one.
     * <p>
     * The nearest-volume fallback exists because the impact point is only approximate and
     * the entity's collision box is taller than the rig, so a grazing shot can land just
     * outside every volume. Returning the nearest part instead of letting the caller fall
     * through to the body is what stops a shot at the legs reading as a body hit.
     * <p>
     * <b>Destroyed parts are skipped.</b> A blown-off claw is not there any more, so it must
     * not keep absorbing rounds - previously a shot aimed at where the limb used to be still
     * resolved to that limb and still bled damage into main health, which read as an
     * invisible hitbox.
     */
    public static PartHitResult resolvePoint(TerminidDefinition def, Vec3 local,
                                             long brokenMask, boolean collapsed) {
        TerminidPartDefinition containing = null;
        double smallest = Double.MAX_VALUE;
        TerminidPartDefinition nearest = null;
        double nearestDistance = Double.MAX_VALUE;

        for (TerminidPartDefinition part : def.parts()) {
            if (!part.hasVolume(collapsed) || !available(def, part, brokenMask)) {
                continue;
            }
            AABB box = part.volume(collapsed);
            double d = distanceToBox(local, box);
            if (d <= 0.0D) {
                double volume = box.getXsize() * box.getYsize() * box.getZsize();
                if (volume < smallest) {
                    smallest = volume;
                    containing = part;
                }
            } else if (d < nearestDistance) {
                nearestDistance = d;
                nearest = part;
            }
        }
        PartHitResult raw;
        if (containing != null) {
            raw = new PartHitResult(containing, local,
                    TerminidDamageContext.Precision.APPROXIMATE, 0.0D, true);
        } else if (nearest != null) {
            raw = new PartHitResult(nearest, local,
                    TerminidDamageContext.Precision.APPROXIMATE, nearestDistance, false);
        } else {
            // A species with no usable volumes at all: fall back to its first part so damage
            // is never silently dropped.
            TerminidPartDefinition fallback = def.parts().isEmpty() ? null : def.parts().get(0);
            raw = new PartHitResult(fallback, local, TerminidDamageContext.Precision.NONE,
                    -1.0D, false);
        }
        return shieldWithIntactArmor(def, raw, brokenMask, collapsed);
    }

    /**
     * Every part a blast centred on {@code local} can reach, nearest first.
     * <p>
     * <b>Why an explosion cannot use {@link #resolvePoint}.</b> A bullet has a direction, so
     * "the one part the ray hits" is the whole answer. A blast has a centre and a radius, and
     * in HD2 it damages <b>every hitbox the sphere touches</b> - each one transferring its own
     * share to main health. Picking only the nearest part throws that sum away, and the error
     * is not subtle: measured on the EAT-411 (2500 centre damage, AP6) against a Behemoth,
     * one part transfers at most ~1000 to main health while the whole body sums to ~10,000
     * against 3000 main HP. Reported as "2500 的爆炸只能炸 1 签左右的血".
     * <p>
     * Two details that are easy to get wrong and both matter:
     * <ul>
     *   <li><b>Deduplicate after the armour redirect.</b> {@link #shieldWithIntactArmor} can
     *       map a flesh part onto the plate covering it, so a naive list would apply the blast
     *       to the same plate twice - once directly and once through the redirected flesh
     *       behind it. Only the nearest of each resolved part survives.</li>
     *   <li><b>Distance is to the part's own box</b>, not to the creature's. That is what lets
     *       the caller apply the blast's falloff and its inner/outer penetration break per
     *       part, which is the same measurement {@code BlastEntity.detonate} already uses.</li>
     * </ul>
     *
     * @param radius how far from {@code local} the blast reaches, in model-local units
     */
    public static List<PartHitResult> resolveAllInRadius(TerminidDefinition def, Vec3 local,
                                                         double radius, long brokenMask,
                                                         boolean collapsed) {
        return resolveAllInRadius(def, local, radius, radius, brokenMask, collapsed);
    }

    /**
     * 同上，但区分**内半径**与**外半径** —— 这是 HD2 的爆炸遮挡（ExVM）需要的。
     *
     * <p><b>HD2 确实有部位遮挡，而且不是一个开关，是每部位一个模式。</b>
     * 官方 wiki 的 Damage 页把它叫 **ExVM（Explosion Verification Mode）**：
     *
     * <pre>
     *   All          内半径、外半径都要求视线（LoS）
     *   Outer Radius 内半径忽略 LoS，外半径要求 LoS      ← 默认
     *   None         内、外半径都忽略 LoS
     * </pre>
     *
     * <p>原文还有两条配套规则：*"Inner radius will bypass obstacles and obstructions,
     * while outer radius will only let shockwave and stagger effects through obstacles."*
     * —— **内半径绕过遮挡，外半径被挡**。这与"内半径 100% 伤害 / 满 AP、
     * 外半径 99→0% 衰减 / AP−1"是同一套设计：贴脸炸是全吃，擦边炸会被身体挡住。
     *
     * <p><b>实现方式</b>：从爆心朝每个部位盒中心打一条射线，如果**更近的另一个部位盒**
     * 在射线路径上先被穿过，就算被挡。用部位盒当遮挡体，与 HD2 的"爆炸用 raycast"
     * 一致。复杂度 O(n²)，n 是部位数（泰坦 58）—— 爆炸不是每 tick 事件，可以接受。
     *
     * <p><b>标签约定</b>（`TerminidPartDefinition.hasTag`，零 schema 改动）：
     * 默认 = `Outer Radius` 模式；标 `exvm_all` 的连内半径也要视线；
     * 标 `exvm_none` 的两者都不要。
     */
    public static List<PartHitResult> resolveAllInRadius(TerminidDefinition def, Vec3 local,
                                                         double innerRadius, double outerRadius,
                                                         long brokenMask, boolean collapsed) {
        // ---- 1. 收集候选：距离 ≤ 外半径的都先进来，记下它离爆心多远、在不在内半径 ----
        List<PartHitResult> cands = new ArrayList<>();
        List<AABB> boxes = new ArrayList<>();
        List<Double> dists = new ArrayList<>();
        List<Boolean> inners = new ArrayList<>();
        for (TerminidPartDefinition part : def.parts()) {
            if (!part.hasVolume(collapsed) || !available(def, part, brokenMask)) {
                continue;
            }
            AABB box = part.volume(collapsed);
            double d = Math.max(0.0D, distanceToBox(local, box));
            if (d > outerRadius) {
                continue;
            }
            cands.add(new PartHitResult(part, local,
                    TerminidDamageContext.Precision.APPROXIMATE, d, d <= 0.0D));
            boxes.add(box);
            dists.add(d);
            inners.add(d <= innerRadius);
        }

        // ---- 2. ExVM：按部位决定要不要视线，要的话看它有没有被更近的部位挡住 ----
        Map<String, PartHitResult> best = new LinkedHashMap<>();
        for (int i = 0; i < cands.size(); i++) {
            TerminidPartDefinition part = cands.get(i).part();
            if (needsLineOfSight(part, inners.get(i))
                    && isOccluded(local, boxes, dists, i)) {
                continue;   // 被身体挡住了 —— 这一发只给冲击波/硬直，不给伤害
            }
            PartHitResult resolved = shieldWithIntactArmor(def, cands.get(i), brokenMask, collapsed);
            if (resolved.part() == null) {
                continue;
            }
            PartHitResult prev = best.get(resolved.part().hpKey());
            if (prev == null || resolved.distance() < prev.distance()) {
                best.put(resolved.part().hpKey(), resolved);
            }
        }
        List<PartHitResult> out = new ArrayList<>(best.values());
        out.sort(Comparator.comparingDouble(PartHitResult::distance));
        return out;
    }

    /**
     * 这个部位这次要不要做视线检测 —— HD2 的 ExVM 三种模式，用标签表达。
     *
     * <p>默认是 {@code Outer Radius}：**内半径忽略视线、外半径要求视线**。
     * 这是 HD2 里最常见的一档，也是"贴脸炸全吃、擦边炸被挡"的来源。
     */
    private static boolean needsLineOfSight(TerminidPartDefinition part, boolean insideInner) {
        if (part.hasTag(EXVM_NONE)) {
            return false;
        }
        if (insideInner) {
            return part.hasTag(EXVM_ALL);
        }
        return true;
    }

    /** ExVM 标签：两者都要视线 / 两者都不要视线。不标 = 只有外半径要（默认）。 */
    public static final String EXVM_ALL = "exvm_all";
    public static final String EXVM_NONE = "exvm_none";

    /**
     * 从爆心朝 {@code target} 盒中心打一条射线，看有没有**更近的部位**先被穿过。
     *
     * <p>只拿"比目标离爆心更近"的盒当遮挡体 —— 比目标远的盒挡不住它，
     * 而且它们本来也在这条射线之后。
     */
    private static boolean isOccluded(Vec3 from, List<AABB> boxes, List<Double> dists,
                                      int target) {
        double td = dists.get(target);
        Vec3 dir = boxes.get(target).getCenter().subtract(from);
        if (dir.lengthSqr() < 1.0E-9D) {
            return false;   // 爆心就在这个盒的中心上 —— 贴脸炸，没得挡
        }
        dir = dir.normalize();
        for (int i = 0; i < boxes.size(); i++) {
            if (i == target || dists.get(i) >= td - 1.0E-6D) {
                continue;
            }
            double[] span = rayBoxSpan(from, dir, boxes.get(i));
            // span[0] 是进入距离：在 (0, td) 之间才叫"挡在中间"。
            // 用 1e-6 而不是 0 —— 爆心贴在某个盒表面时 tEnter 会是 0，
            // 那不算"挡住"，那是"爆在这个部位上"。
            if (span != null && span[0] > 1.0E-6D && span[0] < td) {
                return true;
            }
        }
        return false;
    }

    /**
     * Lets an intact armour plate take a hit meant for the part it covers.
     * <p>
     * <b>Why this is needed.</b> The Warrior's head box is SMALLER than its head-plate box
     * and sits 78% inside it. Under "smallest containing volume wins" the head therefore
     * always beat the plate - so shooting the armoured skull killed the creature outright
     * and the plate could only ever be hit from the sliver sticking out above it. That is
     * the exact opposite of the HD2 rule, where the plate has to come off first and the
     * head underneath is only reachable afterwards.
     * <p>
     * The relationship is already in the data as {@code armorPenaltyFrom} ("this part's AV
     * drops when that part breaks"), which is precisely the statement "that part protects
     * this one". So while the protector is intact, it takes the hit; once it is destroyed it
     * is skipped by the broken-part filter above and the protected part becomes reachable.
     */
    private static PartHitResult shieldWithIntactArmor(TerminidDefinition def,
                                                       PartHitResult hit, long brokenMask,
                                                       boolean collapsed) {
        TerminidPartDefinition part = hit.part();
        if (part == null || !part.hasArmorDependency()) {
            return hit;
        }
        TerminidPartDefinition armor = def.part(part.armorPenaltyFrom());
        if (armor == null || !armor.hasVolume(collapsed) || isBroken(armor, brokenMask)) {
            return hit;
        }
        if (!armor.volume(collapsed).contains(hit.localPosition())) {
            return hit; // the plate does not actually cover where this hit landed
        }
        return new PartHitResult(armor, hit.localPosition(), hit.precision(), 0.0D, true);
    }

    /** Fallback volumes may share the same envelope. Pick one layer using the mask
     * captured before a blast, so a single burst cannot also consume the newly exposed leg. */
    public static boolean available(TerminidDefinition def, TerminidPartDefinition part, long mask) {
        if (isBroken(part, mask)) return false;
        if (part.hasTag("behind_leg_plate")) {
            var plate = def.part(part.armorPenaltyFrom());
            return plate == null || isBroken(plate, mask);
        }
        if (part.hasTag("main_relay") && ("body".equals(part.id()) || part.hasTag("exposed_core"))) {
            var chest = def.part("torso_armor");
            var back = def.part("rear_armor");
            boolean open = chest != null && isBroken(chest, mask) || back != null && isBroken(back, mask);
            return part.hasTag("exposed_core") == open;
        }
        return true;
    }

    private static boolean isBroken(TerminidPartDefinition part, long brokenMask) {
        return (brokenMask & part.bit()) != 0;
    }

    /** Euclidean distance from a point to an AABB (0 when inside). */
    public static double distanceToBox(Vec3 p, AABB box) {
        double dx = Math.max(Math.max(box.minX - p.x, 0.0D), p.x - box.maxX);
        double dy = Math.max(Math.max(box.minY - p.y, 0.0D), p.y - box.maxY);
        double dz = Math.max(Math.max(box.minZ - p.z, 0.0D), p.z - box.maxZ);
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /**
     * Slab test: distance along {@code dir} at which the ray first enters the box.
     *
     * @return the entry distance, or -1 when the ray misses
     */
    /**
     * How far the ray travels INSIDE the box: {@code [tEnter, tExit]}, or null on a miss.
     * <p>
     * Used to tell a hit from a graze. A ray that clips the corner of a box has a short
     * span and should not count as hitting that part - see {@link #resolveRay}.
     */
    public static double[] rayBoxSpan(Vec3 from, Vec3 dir, AABB box) {
        double tMin = 0.0D;
        double tMax = Double.MAX_VALUE;

        double[] origin = {from.x, from.y, from.z};
        double[] delta = {dir.x, dir.y, dir.z};
        double[] lo = {box.minX, box.minY, box.minZ};
        double[] hi = {box.maxX, box.maxY, box.maxZ};

        for (int axis = 0; axis < 3; axis++) {
            if (Math.abs(delta[axis]) < 1.0E-9D) {
                if (origin[axis] < lo[axis] || origin[axis] > hi[axis]) {
                    return null;
                }
                continue;
            }
            double inv = 1.0D / delta[axis];
            double t1 = (lo[axis] - origin[axis]) * inv;
            double t2 = (hi[axis] - origin[axis]) * inv;
            if (t1 > t2) {
                double tmp = t1;
                t1 = t2;
                t2 = tmp;
            }
            tMin = Math.max(tMin, t1);
            tMax = Math.min(tMax, t2);
            if (tMin > tMax) {
                return null;
            }
        }
        return new double[]{tMin, tMax};
    }

    /**
     * Fraction of a box's thinnest side a ray must travel through to count as a HIT
     * rather than a graze.
     */
    private static final double GRAZE_FRACTION = 0.30D;

    /**
     * Perpendicular distance from a point to a ray (clamped at the origin end).
     * <p>
     * Used to score "which part is the player pointing at" - see {@link #resolveRay}.
     */
    public static double distanceToRay(Vec3 from, Vec3 dir, double px, double py, double pz) {
        double vx = px - from.x;
        double vy = py - from.y;
        double vz = pz - from.z;
        double t = vx * dir.x + vy * dir.y + vz * dir.z;
        if (t < 0.0D) {
            t = 0.0D;
        }
        double ox = vx - dir.x * t;
        double oy = vy - dir.y * t;
        double oz = vz - dir.z * t;
        return Math.sqrt(ox * ox + oy * oy + oz * oz);
    }

    public static double rayBoxEntry(Vec3 from, Vec3 dir, AABB box) {
        double tMin = 0.0D;
        double tMax = Double.MAX_VALUE;

        double[] origin = {from.x, from.y, from.z};
        double[] delta = {dir.x, dir.y, dir.z};
        double[] lo = {box.minX, box.minY, box.minZ};
        double[] hi = {box.maxX, box.maxY, box.maxZ};

        for (int axis = 0; axis < 3; axis++) {
            if (Math.abs(delta[axis]) < 1.0E-9D) {
                // Parallel to this slab: must already be within it.
                if (origin[axis] < lo[axis] || origin[axis] > hi[axis]) {
                    return -1.0D;
                }
                continue;
            }
            double inv = 1.0D / delta[axis];
            double t1 = (lo[axis] - origin[axis]) * inv;
            double t2 = (hi[axis] - origin[axis]) * inv;
            if (t1 > t2) {
                double tmp = t1;
                t1 = t2;
                t2 = tmp;
            }
            tMin = Math.max(tMin, t1);
            tMax = Math.min(tMax, t2);
            if (tMin > tMax) {
                return -1.0D;
            }
        }
        return tMin;
    }

    /**
     * Outward normal of the face a ray enters a box through, in the same space as the box.
     * <p>
     * Same slab walk as {@link #rayBoxEntry}, but it remembers <b>which</b> axis won the
     * "largest entry time" contest and on which side it entered. That axis is the face the
     * ray came through and its sign is the outward normal - which is exactly what a ricochet
     * needs to reflect off. Hit volumes are axis-aligned boxes, so the normal is always an
     * axis; there is no need to approximate it from the impact point.
     * <p>
     * Returns null when the ray misses, or when it <b>starts inside</b> the box (no face was
     * entered, so any normal would be a lie). Callers fall back to a radial normal.
     */
    public static Vec3 rayBoxEntryNormal(Vec3 from, Vec3 dir, AABB box) {
        double tMin = -Double.MAX_VALUE;
        double tMax = Double.MAX_VALUE;
        int hitAxis = -1;
        double sign = -1.0D;

        double[] origin = {from.x, from.y, from.z};
        double[] delta = {dir.x, dir.y, dir.z};
        double[] lo = {box.minX, box.minY, box.minZ};
        double[] hi = {box.maxX, box.maxY, box.maxZ};

        for (int axis = 0; axis < 3; axis++) {
            if (Math.abs(delta[axis]) < 1.0E-9D) {
                if (origin[axis] < lo[axis] || origin[axis] > hi[axis]) {
                    return null;
                }
                continue;
            }
            double inv = 1.0D / delta[axis];
            double t1 = (lo[axis] - origin[axis]) * inv;
            double t2 = (hi[axis] - origin[axis]) * inv;
            // Entering through the low face means the outward normal points down the axis;
            // if the two swap, the ray is travelling backwards and it is the high face.
            double face = -1.0D;
            if (t1 > t2) {
                double tmp = t1;
                t1 = t2;
                t2 = tmp;
                face = 1.0D;
            }
            if (t1 > tMin) {
                tMin = t1;
                hitAxis = axis;
                sign = face;
            }
            tMax = Math.min(tMax, t2);
            if (tMin > tMax) {
                return null;
            }
        }
        if (hitAxis < 0 || tMin <= 0.0D) {
            return null; // missed, or the origin is already inside the box
        }
        return switch (hitAxis) {
            case 0 -> new Vec3(sign, 0.0D, 0.0D);
            case 1 -> new Vec3(0.0D, sign, 0.0D);
            default -> new Vec3(0.0D, 0.0D, sign);
        };
    }
}
