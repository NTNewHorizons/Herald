package com.ntnh.herald.rolerewards;

/** Checks that IDs used by the config exist in the running game. */
public interface ReferenceValidator {

    boolean isKnownAchievement(String achievementId);

    boolean isKnownStat(String statId);

    boolean isKnownAchievementPage(String page);

    boolean isKnownItem(String registryName);

    boolean isKnownOre(String oreName);
}
