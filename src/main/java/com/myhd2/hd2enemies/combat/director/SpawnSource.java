package com.myhd2.hd2enemies.combat.director;

/**
 * Where a spawn came from (task section 42).
 * <p>
 * Recorded on every spawn so later profiling can tell a patrol apart from a breach
 * without guessing from the entity's position.
 */
public enum SpawnSource {

    /** Manual spawn via /hd2enemy group spawn or /hd2enemy breach. */
    DEBUG,

    /** Initial patrol group. */
    PATROL,

    /** Breach-spawned reinforcement. */
    REINFORCEMENT,

    /** Spawned by mission logic rather than by the combat director. */
    MISSION
}
