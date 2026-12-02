package com.ntnh.herald.rolerewards;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** A Discord role granted when a set of conditions is met. */
public final class RoleRewardRule {

    public enum Match {
        ALL,
        ANY
    }

    private final int number;
    private final String role;
    private final Match match;
    private final String tier;
    private final boolean removeWhenUnmet;
    private final boolean removeOnUnlink;
    private final List<RewardCondition> conditions;

    public RoleRewardRule(int number, String role, Match match, String tier, boolean removeWhenUnmet,
        boolean removeOnUnlink, List<RewardCondition> conditions) {
        this.number = number;
        this.role = role;
        this.match = match;
        this.tier = tier;
        this.removeWhenUnmet = removeWhenUnmet;
        this.removeOnUnlink = removeOnUnlink;
        this.conditions = Collections.unmodifiableList(new ArrayList<>(conditions));
    }

    RoleRewardRule withRemoveWhenUnmet(boolean value) {
        return new RoleRewardRule(number, role, match, tier, value, removeOnUnlink, conditions);
    }

    /** 1-based position in the config, used in messages. */
    public int getNumber() {
        return number;
    }

    /** Role ID or name as written in the config. */
    public String getRole() {
        return role;
    }

    public Match getMatch() {
        return match;
    }

    /** Tier name, or null when the rule is not part of a tier. */
    public String getTier() {
        return tier;
    }

    public boolean isRemoveWhenUnmet() {
        return removeWhenUnmet;
    }

    public boolean isRemoveOnUnlink() {
        return removeOnUnlink;
    }

    public List<RewardCondition> getConditions() {
        return conditions;
    }

    public boolean isMet(PlayerProgress progress) {
        if (match == Match.ANY) {
            for (RewardCondition condition : conditions) if (condition.isMet(progress)) return true;
            return false;
        }
        for (RewardCondition condition : conditions) if (!condition.isMet(progress)) return false;
        return true;
    }

    public String describe() {
        return "rule #" + number + " (role " + role + ")";
    }
}
