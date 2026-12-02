package com.ntnh.herald.rolerewards;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Works out which Discord roles to add and remove, given which rules a player meets. */
public final class RoleRewardPlanner {

    private RoleRewardPlanner() {}

    /** A rule whose Discord role has been resolved to an ID, and whether the player meets it. */
    public static final class PlannedRule {

        final String roleId;
        final String tier;
        final boolean removeWhenUnmet;
        final boolean met;

        public PlannedRule(String roleId, String tier, boolean removeWhenUnmet, boolean met) {
            this.roleId = roleId;
            this.tier = tier;
            this.removeWhenUnmet = removeWhenUnmet;
            this.met = met;
        }
    }

    public static final class Plan {

        private final Set<String> add;
        private final Set<String> remove;

        Plan(Set<String> add, Set<String> remove) {
            this.add = Collections.unmodifiableSet(add);
            this.remove = Collections.unmodifiableSet(remove);
        }

        public Set<String> getAdd() {
            return add;
        }

        public Set<String> getRemove() {
            return remove;
        }

        public boolean isEmpty() {
            return add.isEmpty() && remove.isEmpty();
        }
    }

    /**
     * Rules without a tier: a met rule adds its role; an unmet rule removes it only with RemoveWhenUnmet.
     * <p>
     * Rules in a tier are a ladder in config order, and the member keeps exactly one role from it: the last rule
     * met. Without RemoveWhenUnmet, a higher tier role the member already holds is kept rather than downgraded.
     * <p>
     * When several rules share a role, adding wins over removing.
     */
    public static Plan plan(List<PlannedRule> rules, Set<String> currentRoleIds) {
        Set<String> add = new LinkedHashSet<>();
        Set<String> remove = new LinkedHashSet<>();
        Map<String, List<PlannedRule>> tiers = new LinkedHashMap<>();

        for (PlannedRule rule : rules) {
            if (rule.roleId == null) continue;
            if (rule.tier != null) {
                tiers.computeIfAbsent(rule.tier, ignored -> new ArrayList<>())
                    .add(rule);
            } else if (rule.met) {
                add.add(rule.roleId);
            } else if (rule.removeWhenUnmet) {
                remove.add(rule.roleId);
            }
        }

        for (List<PlannedRule> ladder : tiers.values()) {
            int metIndex = -1;
            int heldIndex = -1;
            for (int i = 0; i < ladder.size(); i++) {
                if (ladder.get(i).met) metIndex = i;
                if (currentRoleIds.contains(ladder.get(i).roleId)) heldIndex = i;
            }
            int target = ladder.get(0).removeWhenUnmet ? metIndex : Math.max(metIndex, heldIndex);
            for (int i = 0; i < ladder.size(); i++) {
                (i == target ? add : remove).add(ladder.get(i).roleId);
            }
        }

        remove.removeAll(add);
        add.removeAll(currentRoleIds);
        remove.retainAll(currentRoleIds);
        return new Plan(add, remove);
    }

    /** Roles to strip from a member whose account was unlinked. */
    public static Set<String> rolesToRemoveOnUnlink(List<String> roleIds, List<Boolean> removeOnUnlink,
        Set<String> currentRoleIds) {
        Set<String> keep = new LinkedHashSet<>();
        Set<String> remove = new LinkedHashSet<>();
        for (int i = 0; i < roleIds.size(); i++) {
            String roleId = roleIds.get(i);
            if (roleId == null) continue;
            (removeOnUnlink.get(i) ? remove : keep).add(roleId);
        }
        remove.removeAll(keep);
        remove.retainAll(currentRoleIds);
        return remove;
    }
}
