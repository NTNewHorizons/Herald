package com.ntnh.herald.rolerewards;

/** One requirement of a role reward rule. */
public abstract class RewardCondition {

    public abstract boolean isMet(PlayerProgress progress);

    /** Human-readable requirement and current value, for {@code /herald rolerewards check}. */
    public abstract String describe(PlayerProgress progress);

    /** Returns a warning when the condition references something the game does not know, otherwise null. */
    public abstract String validate(ReferenceValidator validator);

    /** The obtained-item key this condition tracks, or null for non-item conditions. */
    public String getItemKey() {
        return null;
    }

    public static final class Achievement extends RewardCondition {

        private final String achievementId;

        public Achievement(String achievementId) {
            this.achievementId = achievementId;
        }

        @Override
        public boolean isMet(PlayerProgress progress) {
            return progress.hasAchievement(achievementId);
        }

        @Override
        public String describe(PlayerProgress progress) {
            return "achievement " + achievementId + (isMet(progress) ? " (unlocked)" : " (locked)");
        }

        @Override
        public String validate(ReferenceValidator validator) {
            return validator.isKnownAchievement(achievementId) ? null : "unknown achievement '" + achievementId + "'";
        }
    }

    public static final class Stat extends RewardCondition {

        private final String statId;
        private final long atLeast;

        public Stat(String statId, long atLeast) {
            this.statId = statId;
            this.atLeast = atLeast;
        }

        @Override
        public boolean isMet(PlayerProgress progress) {
            return progress.getStat(statId) >= atLeast;
        }

        @Override
        public String describe(PlayerProgress progress) {
            return statId + " " + progress.getStat(statId) + "/" + atLeast;
        }

        @Override
        public String validate(ReferenceValidator validator) {
            return validator.isKnownStat(statId) ? null : "unknown statistic '" + statId + "'";
        }
    }

    public static final class Playtime extends RewardCondition {

        public static final String STAT_ID = "stat.playOneMinute";
        /** Despite its name, {@code stat.playOneMinute} counts ticks. */
        private static final long TICKS_PER_HOUR = 20L * 60L * 60L;

        private final double hours;

        public Playtime(double hours) {
            this.hours = hours;
        }

        @Override
        public boolean isMet(PlayerProgress progress) {
            return progress.getStat(STAT_ID) >= Math.ceil(hours * TICKS_PER_HOUR);
        }

        @Override
        public String describe(PlayerProgress progress) {
            double played = progress.getStat(STAT_ID) / (double) TICKS_PER_HOUR;
            return String.format(java.util.Locale.ROOT, "playtime %.1fh/%sh", played, formatHours(hours));
        }

        private static String formatHours(double value) {
            return value == Math.rint(value) ? Long.toString((long) value) : Double.toString(value);
        }

        @Override
        public String validate(ReferenceValidator validator) {
            return null;
        }
    }

    public static final class AchievementCount extends RewardCondition {

        private final int count;
        private final String page;

        public AchievementCount(int count, String page) {
            this.count = count;
            this.page = page;
        }

        @Override
        public boolean isMet(PlayerProgress progress) {
            return progress.countAchievements(page) >= count;
        }

        @Override
        public String describe(PlayerProgress progress) {
            return "achievements" + (page != null ? " on page " + page : "")
                + " "
                + progress.countAchievements(page)
                + "/"
                + count;
        }

        @Override
        public String validate(ReferenceValidator validator) {
            return page == null || validator.isKnownAchievementPage(page) ? null
                : "unknown achievement page '" + page + "'";
        }
    }

    /** The player has had a matching item in their inventory at least once. */
    public static final class ItemObtained extends RewardCondition {

        private final String item;
        private final Integer meta;
        private final String ore;

        private ItemObtained(String item, Integer meta, String ore) {
            this.item = item;
            this.meta = meta;
            this.ore = ore;
        }

        public static ItemObtained item(String registryName, Integer meta) {
            return new ItemObtained(normalizeItemName(registryName), meta, null);
        }

        public static ItemObtained ore(String oreName) {
            return new ItemObtained(null, null, oreName);
        }

        static String normalizeItemName(String name) {
            return name.indexOf(':') < 0 ? "minecraft:" + name : name;
        }

        public String getItem() {
            return item;
        }

        /** Required metadata, or null for any. */
        public Integer getMeta() {
            return meta;
        }

        public String getOre() {
            return ore;
        }

        @Override
        public String getItemKey() {
            if (ore != null) return "ore:" + ore;
            return "item:" + item + (meta != null ? "@" + meta : "");
        }

        @Override
        public boolean isMet(PlayerProgress progress) {
            return progress.hasObtained(getItemKey());
        }

        @Override
        public String describe(PlayerProgress progress) {
            String target = ore != null ? "ore " + ore : item + (meta != null ? "@" + meta : "");
            return "obtained " + target + (isMet(progress) ? " (yes)" : " (no)");
        }

        @Override
        public String validate(ReferenceValidator validator) {
            if (ore != null) return validator.isKnownOre(ore) ? null : "unknown ore dictionary name '" + ore + "'";
            return validator.isKnownItem(item) ? null : "unknown item '" + item + "'";
        }
    }
}
