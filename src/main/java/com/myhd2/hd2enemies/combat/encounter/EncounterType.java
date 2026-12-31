package com.myhd2.hd2enemies.combat.encounter;

/**
 * The composition encounter profile a director-driven encounter asks for
 *.
 *
 * <p>The {@code encounterId} is the exact key used by {@code CompositionPlanner} and by
 * {@code data/hd2enemies/composition/profiles.json}. It is spelled out literally here rather
 * than derived from the enum name so that renaming a Java constant can never silently change
 * which profile a mission uses - the validator would reject an unknown profile and the whole
 * snapshot would fail to load, which is a loud failure but an avoidable one.
 *
 * <p>{@code seedSalt} exists because {@code Enum.ordinal()} is not a stable input to a seed:
 * inserting one constant would renumber everything after it and every recorded encounter seed
 * would decode to a different encounter. These constants are fixed forever.
 *
 * <p>Pure JDK on purpose: this class is part of the offline self-test subset
 * ({@code tools/sim_encounter.py}), so the mapping between "what the director asks for" and
 * "which profile the planner reads" is covered without starting a game.
 */
public enum EncounterType {

    /** Ambient patrols maintained by the automatic scheduler. */
    PATROL("hd2enemies:patrol", 0x504154524F4C0001L),

    /** A reinforcement call that survived its window (section 13). */
    BREACH("hd2enemies:breach", 0x4252454143480002L),

    /** Reserved for 's objective guard (section 18). */
    OBJECTIVE_GUARD("hd2enemies:objective_guard", 0x4F424A4755415244L),

    /** Bottom API only; not enabled automatically by default (section 19). */
    AMBIENT("hd2enemies:ambient", 0x414D4249454E5404L),

    /** Explicit debug spawns. */
    DEBUG("hd2enemies:debug", 0x4445425547000005L);

    private final String encounterId;
    private final long seedSalt;

    EncounterType(String encounterId, long seedSalt) {
        this.encounterId = encounterId;
        this.seedSalt = seedSalt;
    }

    /** The profile key handed to {@code CompositionPlanner.plan(...)}. */
    public String encounterId() {
        return encounterId;
    }

    /** Stable, ordinal-independent seed contribution. */
    public long seedSalt() {
        return seedSalt;
    }

    /** Local name without the namespace, as typed on the command line: {@code patrol}. */
    public String shortName() {
        int colon = encounterId.indexOf(':');
        return colon < 0 ? encounterId : encounterId.substring(colon + 1);
    }

    /**
     * Resolves a short name ({@code patrol}) or a full id ({@code hd2enemies:patrol}).
     *
     * @throws IllegalArgumentException when nothing matches
     */
    public static EncounterType byId(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("encounter type is required");
        }
        String trimmed = raw.trim();
        for (EncounterType type : values()) {
            if (type.encounterId.equalsIgnoreCase(trimmed)
                    || type.shortName().equalsIgnoreCase(trimmed)
                    || type.name().equalsIgnoreCase(trimmed)) {
                return type;
            }
        }
        throw new IllegalArgumentException("unknown encounter type '" + raw + "'");
    }
}
