package com.myhd2.hd2enemies.entity;

import java.util.UUID;

/** A single queued attack. Times are server game ticks from the action trigger, including
 * the two-tick blend. Contact traces were validated in pre-release combat tests. */
public record MeleeWindup(UUID target, int targetId, Strike strike, long started) {
    public enum Strike {
        SCAVENGER("attack",10, 1),
        GUARD("attack",15, 1),
        CHARGER("attack",18, 1),
        LEFT("attack_left",9, 1),
        RIGHT("attack_right",9, 2),
        BOTH("attack_3",11, 3),
        LEFT_ALT("attack_left",10, 1),
        RIGHT_ALT("attack_right",10, 2);

        public final String trigger;
        public final int contact;
        private final int claws;

        Strike(String trigger, int contact, int claws) {
            this.trigger = trigger;
            this.contact = contact;
            this.claws = claws;
        }

        public boolean intact(boolean leftGone, boolean rightGone) {
            return !(leftGone && (claws & 1) != 0 || rightGone && (claws & 2) != 0);
        }
    }

    public static Strike warrior(boolean imported, int cycle, boolean alternateLeft,
                                 boolean leftGone, boolean rightGone) {
        if (leftGone && rightGone) return null;
        if (leftGone) return imported ? Strike.RIGHT : Strike.RIGHT_ALT;
        if (rightGone) return imported ? Strike.LEFT : Strike.LEFT_ALT;
        if (!imported) return alternateLeft ? Strike.LEFT_ALT : Strike.RIGHT_ALT;
        return switch (Math.floorMod(cycle, 3)) {
            case 0 -> Strike.LEFT;
            case 1 -> Strike.RIGHT;
            default -> Strike.BOTH;
        };
    }

    public long due() { return started + strike.contact; }

    public boolean matches(int id, UUID uuid) { return targetId == id && target.equals(uuid); }
}
