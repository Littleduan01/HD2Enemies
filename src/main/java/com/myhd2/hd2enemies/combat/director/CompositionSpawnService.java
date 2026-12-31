package com.myhd2.hd2enemies.combat.director;

import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.combat.composition.CompositionPlan;
import com.myhd2.hd2enemies.combat.composition.CompositionPlanner;
import com.myhd2.hd2enemies.combat.composition.CompositionRegistry;
import com.myhd2.hd2enemies.combat.composition.CompositionSnapshot;
import com.myhd2.hd2enemies.combat.encounter.EncounterMetrics;
import com.myhd2.hd2enemies.combat.encounter.EncounterType;
import com.myhd2.hd2enemies.combat.encounter.MissionCombatContext;
import com.myhd2.hd2enemies.combat.encounter.PlacementAccounting;
import com.myhd2.hd2enemies.combat.group.TerminidGroup;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The production bridge between the combat director and the composition planner
 *.
 *
 * <p>Before  the planner was reachable only from the debug commands; the live director
 * spawned its default species and read a POC wave table. This class is the single place where
 * "the director wants an encounter" becomes "the planner bought this roster" and then "this is
 * what actually reached the world", so the two accounting layers never get mixed up:
 *
 * <ul>
 *   <li>the <b>composition budget</b> is the planner's: spawn cost, difficulty multipliers and
 *       the entity / heavy / super-heavy caps. It is read through
 *       {@link #plan(EncounterType, int, long)} and never recomputed here.</li>
 *   <li>the <b>runtime safety budget</b> stays in {@link SpawnBudget}, reached only through the
 *       director's spawn methods.</li>
 * </ul>
 *
 * <p>Owned by the director and never registered anywhere else: there is still exactly one
 * top-level director per level (section 4).
 *
 * <p><b>Not</b> part of the offline self-test subset - it touches {@code ResourceLocation} and
 * the director. Everything it <i>decides</i> with (wave partition, accounting, reservation
 * ledger, thresholds) lives in {@code combat.encounter} and is covered there.
 */
public final class CompositionSpawnService {

    private final TerminidCombatDirector director;
    private final Supplier<CompositionSnapshot> snapshots;

    public CompositionSpawnService(TerminidCombatDirector director) {
        this(director, CompositionRegistry::current);
    }

    /** Test/debug seam: the snapshot source can be replaced without touching the registry. */
    public CompositionSpawnService(TerminidCombatDirector director,
                                   Supplier<CompositionSnapshot> snapshots) {
        this.director = director;
        this.snapshots = snapshots == null ? CompositionRegistry::current : snapshots;
    }

    /** The mission-scoped context captured when this director was created. */
    public MissionCombatContext context() {
        return director.combatContext();
    }

    /**
     * True when a validated composition snapshot is published.
     *
     * <p>Until the first resource reload completes there is nothing to plan against. Callers
     * fall back to the legacy POC wave table rather than refusing to run: a mission that starts
     * before the reload would otherwise have no reinforcements at all, and a loud log line is a
     * better failure than silent inaction.
     */
    public boolean ready() {
        CompositionSnapshot snapshot = snapshots.get();
        if (snapshot == null) {
            return false;
        }
        MissionCombatContext context = context();
        return context != null
                && snapshot.difficulty(context.difficulty()) != null;
    }

    /**
     * One composition plan.
     *
     * @throws IllegalArgumentException when the snapshot is missing, the difficulty is
     *                                  unprofiled, the encounter profile is unknown, or the
     *                                  budget is out of range - the caller decides whether that
     *                                  is fatal or a fallback
     */
    public CompositionPlan plan(EncounterType type, int baseBudget, long seed) {
        CompositionSnapshot snapshot = snapshots.get();
        MissionCombatContext context = context();
        if (context == null) {
            throw new IllegalArgumentException("no mission combat context for this level");
        }
        return CompositionPlanner.plan(snapshot, context.difficulty(), type.encounterId(),
                baseBudget, seed);
    }

    /**
     * A plan at an explicit difficulty, for the debug command only
     *.
     *
     * <p>Kept separate from {@link #plan} on purpose. The mission difficulty is immutable for the
     * life of a mission (section 21) and no gameplay path may override it - an override that
     * could be reached accidentally would let a debug command silently change what the mission
     * is, which is exactly the drift the immutability rule exists to prevent.
     */
    public CompositionPlan planWithDifficulty(EncounterType type, int difficulty, int baseBudget,
                                              long seed) {
        return CompositionPlanner.plan(snapshots.get(), difficulty, type.encounterId(),
                baseBudget, seed);
    }

    // ------------------------------------------------------------------ placement

    /**
     * What one placement attempt did.
     *
     * @param group           the group that was created or joined, or null when nothing landed
     * @param plannedEntities entities the plan bought
     * @param plannedCost     their composition cost
     * @param placedEntities  entities that reached the world
     * @param placedCost      their composition cost
     * @param refusalReason   why nothing landed when {@code group} is null, or null on success
     */
    public record Placement(TerminidGroup group, int plannedEntities, int plannedCost,
                            int placedEntities, int placedCost, String refusalReason) {

        public PlacementAccounting accounting() {
            return new PlacementAccounting(plannedEntities, plannedCost, placedEntities, placedCost);
        }

        public boolean placed() {
            return group != null && placedEntities > 0;
        }

        public static Placement refused(int plannedEntities, int plannedCost, String reason) {
            return new Placement(null, plannedEntities, plannedCost, 0, 0, reason);
        }
    }

    /**
     * Creates one new group from a slice of a plan.
     *
     * <p><b>Contract on {@code budgetAlreadyReserved}.</b> When it is true, every exit from this
     * method resolves the slice's runtime reservation exactly once - the director commits what
     * it placed and releases the rest, or releases the whole slice. That includes the paths that
     * never reach the director at all (an unregistered species), which release here.
     *
     * @param budgetAlreadyReserved true when the caller reserved the runtime capacity up front
     *                              (a breach does this for its whole frozen plan)
     */
    public Placement spawnNew(List<CompositionPlan.Entry> entries, Vec3 anchor, SpawnSource source,
                              boolean reinforcement, boolean budgetAlreadyReserved) {
        int plannedEntities = countEntities(entries);
        int plannedCost = countCost(entries);
        if (plannedEntities <= 0) {
            return Placement.refused(0, 0, "the plan contains no entities");
        }
        List<TerminidCombatDirector.SpawnEntry> spawnEntries = toSpawnEntries(entries);
        if (spawnEntries.isEmpty()) {
            warnSkipped(entries, "none of the planned species is registered");
            if (budgetAlreadyReserved) {
                director.budget().release(plannedEntities, 1);
            }
            return Placement.refused(plannedEntities, plannedCost,
                    "none of the planned species is registered");
        }
        TerminidCombatDirector.SpawnOutcome outcome = director.spawnMixedGroupTracked(
                anchor, spawnEntries, source, reinforcement, budgetAlreadyReserved);
        return new Placement(outcome.group(), plannedEntities, plannedCost,
                outcome.placedEntities(), placedCostOf(entries, outcome.placedBySpecies()),
                outcome.refusalReason());
    }

    /**
     * Adds a slice of a plan to an existing group (breach waves 2+).
     *
     * <p>Same reservation contract as {@link #spawnNew}, with zero group slots: later waves join
     * the group wave 1 created rather than spending another slot from {@code maxActiveGroups}.
     */
    public Placement join(TerminidGroup group, List<CompositionPlan.Entry> entries, Vec3 anchor,
                          SpawnSource source, boolean budgetAlreadyReserved) {
        int plannedEntities = countEntities(entries);
        int plannedCost = countCost(entries);
        if (group == null || plannedEntities <= 0) {
            if (group == null && budgetAlreadyReserved && plannedEntities > 0) {
                director.budget().release(plannedEntities, 0);
            }
            return Placement.refused(plannedEntities, plannedCost,
                    group == null ? "there is no group to join" : "the wave is empty");
        }
        List<TerminidCombatDirector.SpawnEntry> spawnEntries = toSpawnEntries(entries);
        if (spawnEntries.isEmpty()) {
            warnSkipped(entries, "none of the planned species is registered");
            if (budgetAlreadyReserved) {
                director.budget().release(plannedEntities, 0);
            }
            return Placement.refused(plannedEntities, plannedCost,
                    "none of the planned species is registered");
        }
        TerminidCombatDirector.SpawnOutcome outcome = director.addMixedMembersTracked(
                group, anchor, spawnEntries, source, budgetAlreadyReserved);
        return new Placement(outcome.placed() ? group : null, plannedEntities, plannedCost,
                outcome.placedEntities(), placedCostOf(entries, outcome.placedBySpecies()),
                outcome.refusalReason());
    }

    // ------------------------------------------------------------------ helpers

    private List<TerminidCombatDirector.SpawnEntry> toSpawnEntries(
            List<CompositionPlan.Entry> entries) {
        List<TerminidCombatDirector.SpawnEntry> out = new ArrayList<>(entries.size());
        for (CompositionPlan.Entry entry : entries) {
            if (entry.count() <= 0) {
                continue;
            }
            ResourceLocation id = ResourceLocation.tryParse(entry.speciesId());
            if (id == null || !com.myhd2.hd2enemies.data.TerminidSpeciesRegistry.exists(id)) {
                // Counted as a placement failure by the caller's accounting, which is the honest
                // reading: the plan bought it and the world did not get it.
                HD2Enemies.logger().warn(
                        "[HD2Enemies] encounter plan names unregistered species '{}' - "
                                + "{} entity/entities will not be placed",
                        entry.speciesId(), entry.count());
                continue;
            }
            out.add(new TerminidCombatDirector.SpawnEntry(id, entry.count()));
        }
        return out;
    }

    private static void warnSkipped(List<CompositionPlan.Entry> entries, String reason) {
        HD2Enemies.logger().warn("[HD2Enemies] encounter plan placed nothing: {} (plan=[{}])",
                reason, describe(entries));
    }

    private static int placedCostOf(List<CompositionPlan.Entry> entries,
                                    Map<String, Integer> placedBySpecies) {
        if (placedBySpecies == null || placedBySpecies.isEmpty()) {
            return 0;
        }
        int cost = 0;
        Map<String, Integer> costs = new LinkedHashMap<>();
        for (CompositionPlan.Entry entry : entries) {
            costs.putIfAbsent(entry.speciesId(), entry.spawnCost());
        }
        for (Map.Entry<String, Integer> placed : placedBySpecies.entrySet()) {
            Integer unit = costs.get(placed.getKey());
            if (unit != null) {
                cost += unit * placed.getValue();
            }
        }
        return cost;
    }

    private static int countEntities(List<CompositionPlan.Entry> entries) {
        int total = 0;
        for (CompositionPlan.Entry entry : entries) {
            total += Math.max(0, entry.count());
        }
        return total;
    }

    private static int countCost(List<CompositionPlan.Entry> entries) {
        int total = 0;
        for (CompositionPlan.Entry entry : entries) {
            total += Math.max(0, entry.count()) * Math.max(0, entry.spawnCost());
        }
        return total;
    }

    public static String describe(List<CompositionPlan.Entry> entries) {
        if (entries == null || entries.isEmpty()) {
            return "(empty)";
        }
        StringBuilder out = new StringBuilder();
        for (CompositionPlan.Entry entry : entries) {
            if (out.length() > 0) {
                out.append(", ");
            }
            out.append(entry.speciesId()).append('=').append(entry.count());
        }
        return out.toString();
    }
}
