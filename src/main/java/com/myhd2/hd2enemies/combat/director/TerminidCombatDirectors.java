package com.myhd2.hd2enemies.combat.director;

import com.myhd2.hd2enemies.HD2Enemies;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Per-level director registry (task sections 62, 78-79).
 * <p>
 * There is deliberately no static global director. Each {@link ServerLevel} gets its
 * own, so a mission's combat state cannot leak into another world - and when a mission
 * world unloads, its director and everything it owns goes with it.
 * <p>
 * Mission identity is derived from the world name by default (mission worlds are named
 * {@code mission_<id>}). {@link #setContextProvider} exists so the mission layer can
 * supply a richer context later without HD2Enemies ever talking to the database
 * (task section 79).
 */
public final class TerminidCombatDirectors {

    /** Bridge for mission metadata; the default implementation only reads the world name. */
    public interface ContextProvider {
        /** @return the mission id for this level, or null if it is not a mission world */
        UUID missionIdFor(ServerLevel level);

        /** @return true if this level should run combat AI at all */
        default boolean isMissionWorld(ServerLevel level) {
            return missionIdFor(level) != null;
        }

        /**
         * The minimum combat context for this level.
         *
         * <p>Default implementation: the mission id from the world name, the configured POC
         * fallback difficulty, and a seed derived from the mission id. A mission layer that has
         * real difficulty and seed data overrides this and clears the POC mark - HD2Enemies
         * still never talks to HD2Game or the database.
         *
         * @return null when this level is not a mission world
         */
        default com.myhd2.hd2enemies.combat.encounter.MissionCombatContext combatContextFor(
                ServerLevel level) {
            UUID missionId = missionIdFor(level);
            if (missionId == null) {
                return null;
            }
            int fallback = CombatConfigLoader.current().encounters().missionDifficultyFallback();
            return com.myhd2.hd2enemies.combat.encounter.MissionCombatContext
                    .poc(missionId, fallback);
        }
    }

    /** Prefix used by the mission world manager. */
    private static final String MISSION_WORLD_PREFIX = "mission_";

    private static final Map<ResourceKey<Level>, TerminidCombatDirector> DIRECTORS =
            new HashMap<>();

    private static volatile ContextProvider contextProvider = TerminidCombatDirectors::defaultMissionId;

    private TerminidCombatDirectors() {
    }

    public static void setContextProvider(ContextProvider provider) {
        contextProvider = provider == null
                ? TerminidCombatDirectors::defaultMissionId : provider;
    }

    /**
     * Derives the mission id from the world name - no cross-module dependency needed.
     * <p>
     * Mission worlds are named {@code mission_<short id>}, where the suffix is NOT
     * necessarily a full UUID. Rather than trying to reconstruct one (an earlier
     * attempt padded the short form and produced a malformed string that
     * {@code UUID.fromString} rejected, silently leaving missionId null forever),
     * a name-based UUID is derived - stable for a given world name, and never fails.
     */
    private static UUID defaultMissionId(ServerLevel level) {
        String path = level.dimension().location().getPath();
        if (!path.startsWith(MISSION_WORLD_PREFIX)) {
            return null;
        }
        String raw = path.substring(MISSION_WORLD_PREFIX.length());
        if (raw.isEmpty()) {
            return null;
        }
        // Deterministic: same world name -> same id, across restarts and reloads.
        return UUID.nameUUIDFromBytes(
                ("hd2enemies:" + raw).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /**
     * Gets (creating if needed) the director for a level.
     * <p>
     * Created lazily so a world with no Terminids costs nothing.
     */
    public static TerminidCombatDirector of(ServerLevel level) {
        return DIRECTORS.computeIfAbsent(level.dimension(), key -> {
            com.myhd2.hd2enemies.combat.encounter.MissionCombatContext context =
                    contextProvider.combatContextFor(level);
            HD2Enemies.logger().info(
                    "[HD2Enemies] combat director created for {} ({})",
                    level.dimension().location(),
                    context == null ? "mission=-" : context.describe());
            return new TerminidCombatDirector(level,
                    context == null ? null : context.missionId(), context);
        });
    }

    /**
     * The mission combat context for a level, or null when it is not a mission world
     *.
     */
    public static com.myhd2.hd2enemies.combat.encounter.MissionCombatContext contextFor(
            ServerLevel level) {
        return contextProvider.combatContextFor(level);
    }

    /**
     * A Terminid left the world by any route (death, discard, chunk unload, dimension change).
     *
     * <p>Called from {@code TerminidEntity.remove()}, i.e. from the one funnel every removal goes
     * through, because the runtime budget must come back even when no {@code LivingDeathEvent}
     * fires. See that override for the leak this closes.
     *
     * <p>Cheap and null-safe by construction: a hash lookup when a director exists, and nothing
     * at all when the level has none (the lobby, the Destroyer, a level already torn down).
     */
    public static void notifyMemberGone(ServerLevel level, UUID memberUuid) {
        if (level == null || memberUuid == null) {
            return;
        }
        TerminidCombatDirector director = DIRECTORS.get(level.dimension());
        if (director != null) {
            director.onMemberRemoved(memberUuid);
        }
    }

    /** Existing director without creating one. */
    public static TerminidCombatDirector peek(ServerLevel level) {
        return DIRECTORS.get(level.dimension());
    }

    /**
     * Called every server tick for every level.
     *
     * <p>Cheap when there is nothing to do - but since  it also <b>creates</b> a
     * director for a mission world that does not have one yet. Without that, automatic patrols
     * would only ever start in a world where somebody had already typed a debug command or taken
     * a shot at a Terminid, which is precisely the "players still depend on debug commands"
     * situation the task exists to remove (section 0).
     *
     * <p>Creation is still gated: only mission worlds, and only when automatic encounters are
     * enabled at all. A world with combat automation switched off costs nothing, exactly as
     * before.
     */
    public static void tick(ServerLevel level) {
        TerminidCombatDirector director = DIRECTORS.get(level.dimension());
        if (director == null) {
            com.myhd2.hd2enemies.combat.encounter.EncounterConfig encounters =
                    CombatConfigLoader.current().encounters();
            if (!encounters.automaticFor(
                    com.myhd2.hd2enemies.combat.encounter.EncounterType.PATROL)
                    && !encounters.automaticFor(
                    com.myhd2.hd2enemies.combat.encounter.EncounterType.AMBIENT)) {
                return;
            }
            if (!contextProvider.isMissionWorld(level)) {
                return;
            }
            director = of(level);
        }
        director.tick();
    }

    /**
     * Closes and forgets a level's director (task sections 61-62, 104).
     * Called on world unload, which is also when a mission's world is deleted.
     */
    public static void closeFor(ServerLevel level) {
        TerminidCombatDirector director = DIRECTORS.remove(level.dimension());
        if (director != null) {
            director.close();
        }
    }

    public static void closeAll() {
        List<TerminidCombatDirector> all = new ArrayList<>(DIRECTORS.values());
        DIRECTORS.clear();
        for (TerminidCombatDirector director : all) {
            director.close();
        }
    }

    /**
     * Backstop for levels that disappeared without firing {@code LevelEvent.Unload}.
     * <p>
     * Mission worlds are torn down through Bukkit's {@code unloadWorld}, which is a
     * CraftBukkit path - whether the NeoForge unload event fires for it is not something
     * we control. If it does not, the director would keep its groups, breaches and
     * budget reserved for the lifetime of the server, which is exactly what task
     * section 104 forbids. This compares the registry against the server's live levels
     * and releases anything orphaned.
     * <p>
     * Cheap: the registry and the level list are both tiny.
     *
     * @return how many directors were released
     */
    public static int reapUnloaded(Iterable<ServerLevel> liveLevels) {
        if (DIRECTORS.isEmpty()) {
            return 0;
        }
        Set<ResourceKey<Level>> alive = new java.util.HashSet<>();
        for (ServerLevel level : liveLevels) {
            alive.add(level.dimension());
        }
        List<ResourceKey<Level>> orphaned = null;
        for (ResourceKey<Level> key : DIRECTORS.keySet()) {
            if (!alive.contains(key)) {
                if (orphaned == null) {
                    orphaned = new ArrayList<>();
                }
                orphaned.add(key);
            }
        }
        if (orphaned == null) {
            return 0;
        }
        for (ResourceKey<Level> key : orphaned) {
            TerminidCombatDirector director = DIRECTORS.remove(key);
            if (director != null) {
                HD2Enemies.logger().info(
                        "[HD2Enemies] releasing orphaned combat director for {}",
                        key.location());
                director.close();
            }
        }
        return orphaned.size();
    }

    /** True when no director is registered - the post-cleanup acceptance check. */
    public static boolean isEmpty() {
        return DIRECTORS.isEmpty();
    }

    public static Collection<TerminidCombatDirector> all() {
        return new ArrayList<>(DIRECTORS.values());
    }
}
