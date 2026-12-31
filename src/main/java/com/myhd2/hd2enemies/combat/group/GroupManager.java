package com.myhd2.hd2enemies.combat.group;

import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Owns every live group for one combat director (task section 11).
 * <p>
 * Membership is maintained on spawn / death / despawn / cleanup - <b>not</b> by
 * periodically asking "which Warriors are near me", which would be both O(n^2) and
 * ambiguous once two groups overlap.
 * <p>
 * A member may only belong to one group; {@link #memberToGroup} is the reverse index
 * that makes the per-tick "is this Warrior grouped" question a hash lookup.
 */
public final class GroupManager {

    private final Map<UUID, TerminidGroup> groups = new LinkedHashMap<>();
    private final Map<UUID, UUID> memberToGroup = new HashMap<>();

    /** Creates and registers a new group. */
    public TerminidGroup create(UUID missionId, String worldName, Vec3 center,
                                boolean reinforcementGroup, long now) {
        TerminidGroup group = new TerminidGroup(missionId, worldName, center,
                reinforcementGroup, now);
        groups.put(group.groupId(), group);
        return group;
    }

    public TerminidGroup byId(UUID groupId) {
        return groupId == null ? null : groups.get(groupId);
    }

    public TerminidGroup byMember(UUID memberUuid) {
        UUID groupId = memberToGroup.get(memberUuid);
        return groupId == null ? null : groups.get(groupId);
    }

    public void addMember(TerminidGroup group, UUID memberUuid) {
        group.addMember(memberUuid);
        memberToGroup.put(memberUuid, group.groupId());
    }

    /**
     * Removes a member because it died or was removed from the world.
     *
     * @return the group that lost the member, or null if it was not grouped
     */
    public TerminidGroup removeMember(UUID memberUuid) {
        UUID groupId = memberToGroup.remove(memberUuid);
        if (groupId == null) {
            return null;
        }
        TerminidGroup group = groups.get(groupId);
        if (group != null) {
            group.removeMember(memberUuid);
        }
        return group;
    }

    /** Unregisters a group and forgets every member index pointing at it. */
    public void remove(TerminidGroup group) {
        if (group == null) {
            return;
        }
        for (UUID member : group.memberIds()) {
            memberToGroup.remove(member);
        }
        groups.remove(group.groupId());
    }

    public Collection<TerminidGroup> all() {
        return Collections.unmodifiableCollection(groups.values());
    }

    /** Stable snapshot so callers can iterate while mutating membership. */
    public List<TerminidGroup> snapshot() {
        return new ArrayList<>(groups.values());
    }

    public int size() {
        return groups.size();
    }

    public boolean isEmpty() {
        return groups.isEmpty();
    }

    public int memberCount() {
        return memberToGroup.size();
    }

    /** Groups currently in the given state. */
    public int countInState(GroupState state) {
        int n = 0;
        for (TerminidGroup group : groups.values()) {
            if (group.state() == state) {
                n++;
            }
        }
        return n;
    }

    /**
     * Drops every group and index.
     *
     * @return the groups that were removed, so the caller can release their budget
     */
    public List<TerminidGroup> clear() {
        List<TerminidGroup> removed = new ArrayList<>(groups.values());
        for (TerminidGroup group : removed) {
            group.clearAll();
        }
        groups.clear();
        memberToGroup.clear();
        return removed;
    }
}
