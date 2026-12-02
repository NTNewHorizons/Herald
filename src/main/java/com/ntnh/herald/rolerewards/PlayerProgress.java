package com.ntnh.herald.rolerewards;

/** Read-only view of one player's achievements, statistics, and recorded item matches. */
public interface PlayerProgress {

    boolean hasAchievement(String achievementId);

    /** Returns the stored value of a statistic, or 0 when the player has none or the ID is unknown. */
    long getStat(String statId);

    /**
     * Counts unlocked achievements. {@code page} is a Forge achievement page name, {@code "Minecraft"} for achievements
     * that are not on any mod page, or {@code null} for every achievement.
     */
    int countAchievements(String page);

    boolean hasObtained(String itemKey);
}
