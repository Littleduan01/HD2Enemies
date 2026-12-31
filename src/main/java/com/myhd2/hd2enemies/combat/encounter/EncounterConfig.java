package com.myhd2.hd2enemies.combat.encounter;

import com.myhd2.hd2enemies.combat.composition.CompositionSnapshotValidator;

/**
 * Automatic-encounter tuning.
 *
 * <p>Kept as its own record and embedded in {@code CombatConfig} as one field rather than
 * appending sixteen more components to that record: the combat config already carries the
 * detection / leash / ricochet numbers, and mixing the encounter scheduler's geometry in with
 * them would make "which of these two budgets am I looking at" a question you have to answer
 * by counting parameters.
 *
 * <p><b>This is not the composition budget.</b> {@code patrolBaseBudget} and friends are the
 * raw <i>threat budget</i> handed to {@code CompositionPlanner.plan(...)}; the planner then
 * applies difficulty and encounter multipliers and enforces its own entity / heavy /
 * super-heavy caps. The runtime safety caps live in {@code SpawnBudget}. Three layers, three
 * jobs - see .
 *
 * <p>Every value here is <b>POC</b> unless a comment says otherwise: 0005G's difficulty data is
 * POC and so is this.
 *
 * <p>Pure JDK: part of the offline self-test subset. That matters because the density and
 * recycle decisions are the parts most likely to be wrong in a way that only shows up as "the
 * server slowly filled up with bugs", which is exactly what an offline sweep can catch.
 *
 * @param automaticPatrolEnabled     master switch for the automatic patrol scheduler
 * @param automaticAmbientEnabled    ambient encounters; OFF by default (section 19) so the two
 *                                   do not compete for the same runtime budget
 * @param patrolSpawnInterval        ticks between patrol scheduler passes. <b>Not</b> per tick:
 *                                   the scheduler takes a player snapshot every pass and would
 *                                   be a per-tick world scan otherwise (sections 8, 20). The
 *                                   scheduler is driven from the director's strategic tick, so
 *                                   the effective granularity is this value rounded up to the
 *                                   next multiple of {@code strategicTickInterval} - a value
 *                                   below it is not an error, it is simply not reachable
 * @param patrolSpawnsPerPass        hard limit on new patrols created in one pass
 * @param patrolSpawnMinDistance     closest a patrol may appear to its anchor player
 * @param patrolSpawnMaxDistance     furthest a patrol may appear from its anchor player
 * @param patrolDespawnDistance      distance beyond which an idle automatic patrol is recycled.
 *                                   Default is deliberately below the vanilla 128-block chunk
 *                                   unload radius: an entity in an unloaded chunk cannot be
 *                                   discarded, so a recycle radius past 128 would leave
 *                                   unreachable ghosts behind
 * @param patrolSpawnAttempts        bounded candidate count for one patrol placement
 * @param patrolDespawnGraceTicks    how long a patrol must stay out of range before recycling
 * @param maxPatrolGroups            hard mission-level cap on automatic patrol groups. This is
 *                                   what stops "each player maintains their own patrol"
 *                                   (section 10)
 * @param patrolExpectedSize         expected entity count of one patrol, used only for the
 *                                   runtime-headroom arithmetic in {@link PatrolDensity}. POC:
 *                                   the real size comes from the planner and is reported in the
 *                                   sweep output
 * @param patrolRespawnCooldownTicks ticks with no automatic patrol spawning after a patrol group
 *                                   is <b>destroyed</b> (not recycled). POC. Added 2026-10-03
 *                                   from live feedback: without it a wiped group was replaced
 *                                   within three seconds, forever - "the patrols spawn too many".
 *                                   {@code <= 0} disables the gate
 * @param patrolBaseBudget           planner threat budget for one patrol. POC
 * @param breachBaseBudget           planner threat budget for one breach. POC
 * @param objectiveGuardBaseBudget   planner threat budget for an objective guard (section 18). POC
 * @param ambientBaseBudget          planner threat budget for an ambient encounter. POC
 * @param breachEntitiesPerWave      target size of one breach wave when partitioning a plan
 * @param maxBreachWaves             hard cap on waves per breach (section 14)
 * @param debugMaxEncounterEntities  hard cap for the debug command's explicit-entity mode
 * @param missionDifficultyFallback  difficulty used when the mission layer supplies none. POC
 * @param patrolViewConeDegrees      half-angle of the player's view cone a patrol avoids
 *                                   spawning inside (section 9). 0 disables the check
 */
public record EncounterConfig(
        boolean automaticPatrolEnabled,
        boolean automaticAmbientEnabled,
        int patrolSpawnInterval,
        int patrolSpawnsPerPass,
        double patrolSpawnMinDistance,
        double patrolSpawnMaxDistance,
        double patrolDespawnDistance,
        int patrolSpawnAttempts,
        int patrolDespawnGraceTicks,
        int maxPatrolGroups,
        int patrolExpectedSize,
        int patrolRespawnCooldownTicks,
        int patrolBaseBudget,
        int breachBaseBudget,
        int objectiveGuardBaseBudget,
        int ambientBaseBudget,
        int breachEntitiesPerWave,
        int maxBreachWaves,
        int debugMaxEncounterEntities,
        int missionDifficultyFallback,
        double patrolViewConeDegrees) {

    /** Hard ceiling on waves per encounter, independent of what the JSON says. */
    public static final int HARD_MAX_WAVES = 8;

    /**
     * All values POC.
     *
     * <p>{@code automaticPatrolEnabled} defaults to <b>true</b> because delivering automatic
     * patrols is the point of the task; {@code automaticAmbientEnabled} defaults to false as
     * the work order asks, so ambient cannot quietly share the budget with patrols.
     */
    public static final EncounterConfig DEFAULT = new EncounterConfig(
            true,     // automaticPatrolEnabled
            false,    // automaticAmbientEnabled (section 19)
            60,       // patrolSpawnInterval (3s)
            1,        // patrolSpawnsPerPass
            24.0D,    // patrolSpawnMinDistance
            56.0D,    // patrolSpawnMaxDistance
            112.0D,   // patrolDespawnDistance (below the 128-block chunk unload radius)
            12,       // patrolSpawnAttempts
            1200,     // patrolDespawnGraceTicks (60s out of range before recycling)
            2,        // maxPatrolGroups
            6,        // patrolExpectedSize (POC - the sweep measures the real average)
            900,      // patrolRespawnCooldownTicks (45s of quiet after a patrol is wiped) POC
            32,       // patrolBaseBudget (POC)
            52,       // breachBaseBudget (POC)
            28,       // objectiveGuardBaseBudget (POC)
            12,       // ambientBaseBudget (POC)
            3,        // breachEntitiesPerWave
            8,        // maxBreachWaves
            32,       // debugMaxEncounterEntities
            MissionCombatContext.POC_FALLBACK_DIFFICULTY,   // missionDifficultyFallback
            25.0D);   // patrolViewConeDegrees

    /**
     * Validates rather than clamps.
     *
     * <p>A clamp would make a typo in the JSON silently mean something else - "spawn distance
     * 240..80" would become a valid-looking annulus nobody intended. Throwing makes
     * {@code CombatConfigLoader} reject the whole document and keep the previous snapshot,
     * which is the reload semantics asks for.
     */
    public EncounterConfig {
        if (patrolSpawnInterval < 1) {
            throw new IllegalArgumentException("patrolSpawnInterval must be >= 1");
        }
        if (patrolSpawnsPerPass < 0) {
            throw new IllegalArgumentException("patrolSpawnsPerPass must be >= 0");
        }
        if (!(patrolSpawnMinDistance > 0.0D) || !Double.isFinite(patrolSpawnMinDistance)) {
            throw new IllegalArgumentException("patrolSpawnMinDistance must be finite and > 0");
        }
        if (!(patrolSpawnMaxDistance > patrolSpawnMinDistance)
                || !Double.isFinite(patrolSpawnMaxDistance)) {
            throw new IllegalArgumentException(
                    "patrolSpawnMaxDistance must be finite and > patrolSpawnMinDistance");
        }
        // The 128 is the vanilla chunk unload radius: past it the entities are saved into the
        // chunk and are no longer reachable by discard(), so "recycle" would become a lie.
        if (!(patrolDespawnDistance > patrolSpawnMaxDistance)
                || patrolDespawnDistance > 128.0D) {
            throw new IllegalArgumentException(
                    "patrolDespawnDistance must be > patrolSpawnMaxDistance and <= 128");
        }
        if (patrolSpawnAttempts < 1) {
            throw new IllegalArgumentException("patrolSpawnAttempts must be >= 1");
        }
        if (patrolDespawnGraceTicks < 0) {
            throw new IllegalArgumentException("patrolDespawnGraceTicks must be >= 0");
        }
        if (maxPatrolGroups < 0) {
            throw new IllegalArgumentException("maxPatrolGroups must be >= 0");
        }
        if (patrolExpectedSize < 1) {
            throw new IllegalArgumentException("patrolExpectedSize must be >= 1");
        }
        if (patrolRespawnCooldownTicks < 0) {
            throw new IllegalArgumentException("patrolRespawnCooldownTicks must be >= 0 "
                    + "(0 disables the respawn gate)");
        }
        checkBudget(patrolBaseBudget, "patrolBaseBudget");
        checkBudget(breachBaseBudget, "breachBaseBudget");
        checkBudget(objectiveGuardBaseBudget, "objectiveGuardBaseBudget");
        checkBudget(ambientBaseBudget, "ambientBaseBudget");
        if (breachEntitiesPerWave < 1) {
            throw new IllegalArgumentException("breachEntitiesPerWave must be >= 1");
        }
        if (maxBreachWaves < 1 || maxBreachWaves > HARD_MAX_WAVES) {
            throw new IllegalArgumentException("maxBreachWaves must be in 1.." + HARD_MAX_WAVES);
        }
        if (debugMaxEncounterEntities < 1
                || debugMaxEncounterEntities > CompositionSnapshotValidator.MAX_ENTITIES_PER_GROUP) {
            throw new IllegalArgumentException("debugMaxEncounterEntities must be in 1.."
                    + CompositionSnapshotValidator.MAX_ENTITIES_PER_GROUP);
        }
        if (missionDifficultyFallback < MissionCombatContext.MIN_DIFFICULTY
                || missionDifficultyFallback > MissionCombatContext.MAX_DIFFICULTY) {
            throw new IllegalArgumentException("missionDifficultyFallback must be in "
                    + MissionCombatContext.MIN_DIFFICULTY + ".." + MissionCombatContext.MAX_DIFFICULTY);
        }
        if (!Double.isFinite(patrolViewConeDegrees)
                || patrolViewConeDegrees < 0.0D || patrolViewConeDegrees > 180.0D) {
            throw new IllegalArgumentException("patrolViewConeDegrees must be in 0..180");
        }
    }

    private static void checkBudget(int value, String name) {
        if (value < 0 || value > CompositionSnapshotValidator.MAX_BUDGET) {
            throw new IllegalArgumentException(name + " must be in 0.."
                    + CompositionSnapshotValidator.MAX_BUDGET);
        }
    }

    /** Planner threat budget for one encounter of this type. */
    public int baseBudgetFor(EncounterType type) {
        return switch (type) {
            case PATROL -> patrolBaseBudget;
            case BREACH -> breachBaseBudget;
            case OBJECTIVE_GUARD -> objectiveGuardBaseBudget;
            case AMBIENT -> ambientBaseBudget;
            case DEBUG -> patrolBaseBudget;
        };
    }

    /** True when this encounter type is allowed to run without a command asking for it. */
    public boolean automaticFor(EncounterType type) {
        return switch (type) {
            case PATROL -> automaticPatrolEnabled;
            case AMBIENT -> automaticAmbientEnabled;
            default -> false;
        };
    }

    public boolean viewConeEnabled() {
        return patrolViewConeDegrees > 0.0D;
    }
}
