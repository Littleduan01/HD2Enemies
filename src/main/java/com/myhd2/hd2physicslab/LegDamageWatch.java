package com.myhd2.hd2physicslab;

import com.myhd2.hd2enemies.data.TerminidPartDefinition;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import net.minecraft.server.MinecraftServer;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Event-driven articulated leg damage tracker.
 *
 * <p>Replaces the 5-tick global polling loop with direct {@link #onPartBroken} callbacks from
 * {@link TerminidEntity#onPartBroken(TerminidPartDefinition)}, preserving the exact
 * {@code LEG_INVALID_AT = 3}, stagger, {@link CombatGait#firstLoss}, and corpse exclusion rules
 * with zero per-tick scanning or per-entity strong references.
 */
public final class LegDamageWatch {
    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    private static final int LEG_INVALID_AT = 3;
    private static final String[] LEGS = {"leg_fl", "leg_fr", "leg_bl", "leg_br"};

    /** Bitmask of already-invalidated legs (bits 0..3 -> fl, fr, bl, br) per entity UUID. */
    private static final Map<UUID, Integer> INVALID_LEGS = new HashMap<>();

    private LegDamageWatch() {}

    public static void onJoin(EntityJoinLevelEvent event) {
        if (event.getEntity() instanceof TerminidEntity terminid
                && !event.getLevel().isClientSide() && NetworkPhysics.permits(terminid)) {
            int mask = 0;
            for (int i = 0; i < LEGS.length; i++) {
                if (countBrokenSlices(terminid, LEGS[i]) >= LEG_INVALID_AT) {
                    mask |= (1 << i);
                }
            }
            if (mask != 0) {
                INVALID_LEGS.put(terminid.getUUID(), mask);
            }
        }
    }

    public static void onLeave(EntityLeaveLevelEvent event) {
        if (event.getLevel().isClientSide()) return;
        UUID id = event.getEntity().getUUID();
        INVALID_LEGS.remove(id);
        Collapse.forget(id);
        Impulse.forget(id);
    }

    /** Retained as a no-op hook for API compatibility; leg breaks are now purely event-driven. */
    public static void tick(MinecraftServer server) {
    }

    /** Invoked directly from {@link TerminidEntity#onPartBroken(TerminidPartDefinition)}. */
    public static void onPartBroken(TerminidEntity terminid, TerminidPartDefinition brokenPart) {
        if (terminid == null || brokenPart == null || terminid.level().isClientSide()
                || terminid.isDying() || !terminid.isAlive() || !NetworkPhysics.permits(terminid)) {
            return;
        }
        int legIdx = legIndexOf(brokenPart.id());
        if (legIdx < 0) {
            return;
        }
        String leg = LEGS[legIdx];
        int now = countBrokenSlices(terminid, leg);
        terminid.tryStagger();
        if (LOGGER.isDebugEnabled()) {
            LOGGER.debug("[articulated] {} now has {}/6 broken slices (broken={})",
                    leg, now, brokenPart.id());
        }
        UUID uuid = terminid.getUUID();
        int mask = INVALID_LEGS.getOrDefault(uuid, 0);
        int bit = 1 << legIdx;
        if (CollapsePolicy.ENABLED && now >= LEG_INVALID_AT && (mask & bit) == 0
                && !(CombatGait.firstLoss(terminid) && terminid.isPartBroken(leg + "_3_flesh"))) {
            INVALID_LEGS.put(uuid, mask | bit);
            terminid.tryStagger();
            boolean falling = Collapse.begin(terminid, "leg " + leg + " structurally gone ("
                    + now + "/6 slices)");
            LOGGER.info("[articulated] {} leg {} structurally gone ({} slices) - {}",
                    uuid.toString().substring(0, 8), leg, now,
                    falling ? "the body is going down" : "the body was already down");
        }
    }

    static void clear() {
        INVALID_LEGS.clear();
    }

    private static int countBrokenSlices(TerminidEntity terminid, String legPrefix) {
        var definition = terminid.definition();
        if (definition == null) return 0;
        int count = 0;
        for (var part : definition.parts()) {
            if (part.id().startsWith(legPrefix) && terminid.partState().isBroken(part)) {
                count++;
            }
        }
        return count;
    }

    private static int legIndexOf(String partId) {
        for (int i = 0; i < LEGS.length; i++) {
            if (partId.startsWith(LEGS[i])) {
                return i;
            }
        }
        return -1;
    }
}
