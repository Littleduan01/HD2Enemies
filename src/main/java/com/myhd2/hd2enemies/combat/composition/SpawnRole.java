package com.myhd2.hd2enemies.combat.composition;

/** Coarse encounter role used by composition profiles, not an HD2 internal enum. */
public enum SpawnRole {
    LIGHT,
    MEDIUM,
    ARMORED_MEDIUM,
    HEAVY,
    SUPER_HEAVY,
    SPECIAL;

    public boolean countsAsHeavy() {
        return this == HEAVY || this == SUPER_HEAVY;
    }

    public static SpawnRole parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("role is required");
        }
        try {
            return valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("unknown spawn role '" + raw + "'", e);
        }
    }
}
