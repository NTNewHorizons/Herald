package com.ntnh.herald.rolerewards;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.representer.Representer;

/** Parsed contents of {@code role-rewards.yml}. Problems are collected as warnings instead of thrown. */
public final class RoleRewardConfig {

    public static final int DEFAULT_CHECK_INTERVAL_SECONDS = 60;
    /** Keeps the interval in ticks (seconds * 20) within an int. */
    static final int MAX_CHECK_INTERVAL_SECONDS = Integer.MAX_VALUE / 20;

    private final boolean enabled;
    private final int checkIntervalSeconds;
    private final List<RoleRewardRule> rules;
    private final List<String> warnings;

    private RoleRewardConfig(boolean enabled, int checkIntervalSeconds, List<RoleRewardRule> rules,
        List<String> warnings) {
        this.enabled = enabled;
        this.checkIntervalSeconds = checkIntervalSeconds;
        this.rules = Collections.unmodifiableList(new ArrayList<>(rules));
        this.warnings = Collections.unmodifiableList(new ArrayList<>(warnings));
    }

    public static RoleRewardConfig disabled() {
        return new RoleRewardConfig(
            false,
            DEFAULT_CHECK_INTERVAL_SECONDS,
            Collections.emptyList(),
            Collections.emptyList());
    }

    public boolean isEnabled() {
        return enabled;
    }

    public int getCheckIntervalSeconds() {
        return checkIntervalSeconds;
    }

    public List<RoleRewardRule> getRules() {
        return rules;
    }

    public List<String> getWarnings() {
        return warnings;
    }

    /** Every obtained-item key referenced by a rule. */
    public Set<String> getItemKeys() {
        Set<String> keys = new LinkedHashSet<>();
        for (RoleRewardRule rule : rules) {
            for (RewardCondition condition : rule.getConditions()) {
                if (condition.getItemKey() != null) keys.add(condition.getItemKey());
            }
        }
        return keys;
    }

    public List<RewardCondition.ItemObtained> getItemConditions() {
        List<RewardCondition.ItemObtained> result = new ArrayList<>();
        for (RoleRewardRule rule : rules) {
            for (RewardCondition condition : rule.getConditions()) {
                if (condition instanceof RewardCondition.ItemObtained) {
                    result.add((RewardCondition.ItemObtained) condition);
                }
            }
        }
        return result;
    }

    /** Drops rules that reference unknown achievements, statistics, pages, items or ore names. */
    public RoleRewardConfig validate(ReferenceValidator validator) {
        List<String> newWarnings = new ArrayList<>(warnings);
        List<RoleRewardRule> valid = new ArrayList<>();
        for (RoleRewardRule rule : rules) {
            String problem = null;
            for (RewardCondition condition : rule.getConditions()) {
                problem = condition.validate(validator);
                if (problem != null) break;
            }
            if (problem == null) valid.add(rule);
            else newWarnings.add("Skipping " + rule.describe() + ": " + problem);
        }
        // Harmonize after dropping rules so a skipped rule cannot decide its tier's RemoveWhenUnmet.
        return new RoleRewardConfig(enabled, checkIntervalSeconds, harmonizeTiers(valid, newWarnings), newWarnings);
    }

    public static RoleRewardConfig parse(String yaml) {
        List<String> warnings = new ArrayList<>();
        Object root;
        try {
            // A repeated key would otherwise silently replace the earlier value. SnakeYAML 1.25 only honors this
            // through LoaderOptions; setting it on the constructor is overwritten by Yaml.
            LoaderOptions options = new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            root = new Yaml(new SafeConstructor(), new Representer(), new DumperOptions(), options).load(yaml);
        } catch (RuntimeException e) {
            warnings.add("Could not parse role-rewards.yml; role rewards are disabled: " + e.getMessage());
            return new RoleRewardConfig(false, DEFAULT_CHECK_INTERVAL_SECONDS, Collections.emptyList(), warnings);
        }
        if (root == null) return disabled();
        if (!(root instanceof Map)) {
            warnings.add("role-rewards.yml must be a mapping at the top level; role rewards are disabled");
            return new RoleRewardConfig(false, DEFAULT_CHECK_INTERVAL_SECONDS, Collections.emptyList(), warnings);
        }

        Section top = new Section("role-rewards.yml", (Map<?, ?>) root, warnings);
        boolean enabled = top.getBoolean("Enabled", false);
        int interval = top.getInt("CheckIntervalSeconds", DEFAULT_CHECK_INTERVAL_SECONDS);
        if (interval < 1 || interval > MAX_CHECK_INTERVAL_SECONDS) {
            warnings.add(
                "CheckIntervalSeconds must be between 1 and " + MAX_CHECK_INTERVAL_SECONDS
                    + "; using "
                    + DEFAULT_CHECK_INTERVAL_SECONDS);
            interval = DEFAULT_CHECK_INTERVAL_SECONDS;
        }
        boolean removeWhenUnmet = top.getBoolean("RemoveWhenUnmet", false);
        boolean removeOnUnlink = top.getBoolean("RemoveOnUnlink", true);

        List<RoleRewardRule> rules = new ArrayList<>();
        List<?> rawRules = top.getList("Rules");
        if (rawRules != null) {
            for (int i = 0; i < rawRules.size(); i++) {
                int number = i + 1;
                Object rawRule = rawRules.get(i);
                if (!(rawRule instanceof Map)) {
                    warnings.add("Skipping rule #" + number + ": it must be a mapping");
                    continue;
                }
                RoleRewardRule rule = parseRule(
                    number,
                    new Section("rule #" + number, (Map<?, ?>) rawRule, warnings),
                    removeWhenUnmet,
                    removeOnUnlink,
                    warnings);
                if (rule != null) rules.add(rule);
            }
        }
        top.warnUnknownKeys("Enabled", "CheckIntervalSeconds", "RemoveWhenUnmet", "RemoveOnUnlink", "Rules");

        return new RoleRewardConfig(enabled, interval, rules, warnings);
    }

    private static RoleRewardRule parseRule(int number, Section section, boolean defaultRemoveWhenUnmet,
        boolean defaultRemoveOnUnlink, List<String> warnings) {
        String role = section.getString("Role");
        if (role == null || role.trim()
            .isEmpty()) {
            warnings.add("Skipping rule #" + number + ": Role is missing");
            return null;
        }
        role = role.trim();

        RoleRewardRule.Match match = RoleRewardRule.Match.ALL;
        String rawMatch = section.getString("Match");
        if (rawMatch != null) {
            try {
                match = RoleRewardRule.Match.valueOf(
                    rawMatch.trim()
                        .toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                warnings.add("Rule #" + number + ": Match must be 'all' or 'any'; using 'all'");
            }
        }

        String tier = section.getString("Tier");
        if (tier != null && tier.trim()
            .isEmpty()) tier = null;

        boolean removeWhenUnmet = section.getBoolean("RemoveWhenUnmet", defaultRemoveWhenUnmet);
        boolean removeOnUnlink = section.getBoolean("RemoveOnUnlink", defaultRemoveOnUnlink);

        List<RewardCondition> conditions = new ArrayList<>();
        List<?> rawConditions = section.getList("Conditions");
        if (rawConditions != null) {
            for (int i = 0; i < rawConditions.size(); i++) {
                String label = "rule #" + number + " condition #" + (i + 1);
                Object rawCondition = rawConditions.get(i);
                if (!(rawCondition instanceof Map)) {
                    warnings.add("Skipping rule #" + number + ": " + label + " must be a mapping");
                    return null;
                }
                RewardCondition condition = parseCondition(
                    new Section(label, (Map<?, ?>) rawCondition, warnings),
                    label,
                    warnings);
                if (condition == null) {
                    warnings.add("Skipping rule #" + number + " because " + label + " is invalid");
                    return null;
                }
                conditions.add(condition);
            }
        }
        if (conditions.isEmpty()) {
            warnings.add("Skipping rule #" + number + ": it has no Conditions");
            return null;
        }
        section.warnUnknownKeys("Role", "Match", "Tier", "RemoveWhenUnmet", "RemoveOnUnlink", "Conditions");
        return new RoleRewardRule(number, role, match, tier, removeWhenUnmet, removeOnUnlink, conditions);
    }

    private static RewardCondition parseCondition(Section section, String label, List<String> warnings) {
        List<String> kinds = new ArrayList<>();
        for (String kind : new String[] { "Achievement", "Stat", "PlaytimeHours", "AchievementCount", "Item", "Ore" }) {
            if (section.has(kind)) kinds.add(kind);
        }
        if (kinds.size() != 1) {
            warnings.add(
                label + " must contain exactly one of Achievement, Stat, PlaytimeHours, AchievementCount, Item, Ore"
                    + (kinds.isEmpty() ? "" : " (found " + String.join(", ", kinds) + ")"));
            return null;
        }

        switch (kinds.get(0)) {
            case "Achievement": {
                String id = section.getString("Achievement");
                if (isBlank(id)) return invalid(warnings, label, "Achievement is empty");
                section.warnUnknownKeys("Achievement");
                return new RewardCondition.Achievement(id.trim());
            }
            case "Stat": {
                String id = section.getString("Stat");
                if (isBlank(id)) return invalid(warnings, label, "Stat is empty");
                Long atLeast = section.getLong("AtLeast");
                if (atLeast == null) return invalid(warnings, label, "Stat needs a numeric AtLeast");
                section.warnUnknownKeys("Stat", "AtLeast");
                return new RewardCondition.Stat(id.trim(), atLeast);
            }
            case "PlaytimeHours": {
                Double hours = section.getDouble("PlaytimeHours");
                if (hours == null || hours < 0 || hours.isNaN() || hours.isInfinite()) {
                    return invalid(warnings, label, "PlaytimeHours must be a non-negative number");
                }
                section.warnUnknownKeys("PlaytimeHours");
                return new RewardCondition.Playtime(hours);
            }
            case "AchievementCount": {
                Long count = section.getLong("AchievementCount");
                if (count == null || count < 0 || count > Integer.MAX_VALUE) {
                    return invalid(warnings, label, "AchievementCount must be a non-negative whole number");
                }
                String page = section.getString("Page");
                section.warnUnknownKeys("AchievementCount", "Page");
                return new RewardCondition.AchievementCount(count.intValue(), isBlank(page) ? null : page.trim());
            }
            case "Item": {
                String item = section.getString("Item");
                if (isBlank(item) || hasWhitespace(item.trim())) {
                    return invalid(warnings, label, "Item must be a registry name such as modid:name");
                }
                Integer meta = null;
                if (section.has("Meta")) {
                    Long rawMeta = section.getLong("Meta");
                    if (rawMeta == null || rawMeta < 0 || rawMeta > Short.MAX_VALUE) {
                        return invalid(warnings, label, "Meta must be a whole number between 0 and 32767");
                    }
                    meta = rawMeta.intValue();
                }
                section.warnUnknownKeys("Item", "Meta");
                return RewardCondition.ItemObtained.item(item.trim(), meta);
            }
            default: {
                String ore = section.getString("Ore");
                if (isBlank(ore) || hasWhitespace(ore.trim())) {
                    return invalid(warnings, label, "Ore must be an ore dictionary name without spaces");
                }
                section.warnUnknownKeys("Ore");
                return RewardCondition.ItemObtained.ore(ore.trim());
            }
        }
    }

    /** Every rule in a tier must agree on RemoveWhenUnmet; the first rule in the tier wins. */
    private static List<RoleRewardRule> harmonizeTiers(List<RoleRewardRule> rules, List<String> warnings) {
        Map<String, RoleRewardRule> firstByTier = new HashMap<>();
        List<RoleRewardRule> result = new ArrayList<>();
        for (RoleRewardRule rule : rules) {
            if (rule.getTier() == null) {
                result.add(rule);
                continue;
            }
            RoleRewardRule first = firstByTier.putIfAbsent(rule.getTier(), rule);
            if (first != null && first.isRemoveWhenUnmet() != rule.isRemoveWhenUnmet()) {
                warnings.add(
                    "Rule #" + rule.getNumber()
                        + " in tier '"
                        + rule.getTier()
                        + "' has a different RemoveWhenUnmet than rule #"
                        + first.getNumber()
                        + "; using "
                        + first.isRemoveWhenUnmet()
                        + " for the whole tier");
                rule = rule.withRemoveWhenUnmet(first.isRemoveWhenUnmet());
            }
            result.add(rule);
        }
        return result;
    }

    private static RewardCondition invalid(List<String> warnings, String label, String problem) {
        warnings.add(label + ": " + problem);
        return null;
    }

    private static boolean hasWhitespace(String value) {
        for (int i = 0; i < value.length(); i++) if (Character.isWhitespace(value.charAt(i))) return true;
        return false;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim()
            .isEmpty();
    }

    /** Case-insensitive view of one YAML mapping. */
    private static final class Section {

        private final String label;
        private final Map<String, Object> values = new HashMap<>();
        private final Map<String, String> originalKeys = new HashMap<>();
        private final List<String> warnings;

        Section(String label, Map<?, ?> raw, List<String> warnings) {
            this.label = label;
            this.warnings = warnings;
            for (Map.Entry<?, ?> entry : raw.entrySet()) {
                String key = String.valueOf(entry.getKey());
                String normalized = key.toLowerCase(Locale.ROOT);
                String previous = originalKeys.get(normalized);
                if (previous != null) {
                    warnings
                        .add(label + ": '" + key + "' and '" + previous + "' are the same key; using the later one");
                }
                values.put(normalized, entry.getValue());
                originalKeys.put(normalized, key);
            }
        }

        boolean has(String key) {
            return values.containsKey(key.toLowerCase(Locale.ROOT));
        }

        Object get(String key) {
            return values.get(key.toLowerCase(Locale.ROOT));
        }

        String getString(String key) {
            Object value = get(key);
            if (value == null) return null;
            if (value instanceof Map || value instanceof List) {
                warnings.add(label + ": " + key + " must be a single value");
                return null;
            }
            if (value instanceof Double || value instanceof Float) return String.valueOf(value);
            return value.toString();
        }

        boolean getBoolean(String key, boolean fallback) {
            Object value = get(key);
            if (value == null) return fallback;
            if (value instanceof Boolean) return (Boolean) value;
            String text = value.toString()
                .trim();
            if ("true".equalsIgnoreCase(text)) return true;
            if ("false".equalsIgnoreCase(text)) return false;
            warnings.add(label + ": " + key + " must be true or false; using " + fallback);
            return fallback;
        }

        int getInt(String key, int fallback) {
            Long value = getLong(key);
            if (has(key) && (value == null || value > Integer.MAX_VALUE || value < Integer.MIN_VALUE)) {
                warnings.add(label + ": " + key + " must be a whole number; using " + fallback);
                return fallback;
            }
            return value == null ? fallback : value.intValue();
        }

        Long getLong(String key) {
            Object value = get(key);
            if (value == null) return null;
            if (value instanceof Integer || value instanceof Long || value instanceof Short || value instanceof Byte) {
                return ((Number) value).longValue();
            }
            if (value instanceof BigInteger) return null;
            try {
                return Long.parseLong(
                    value.toString()
                        .trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }

        Double getDouble(String key) {
            Object value = get(key);
            if (value == null) return null;
            if (value instanceof Number) return ((Number) value).doubleValue();
            try {
                return Double.parseDouble(
                    value.toString()
                        .trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }

        List<?> getList(String key) {
            Object value = get(key);
            if (value == null) return null;
            if (value instanceof List) return (List<?>) value;
            warnings.add(label + ": " + key + " must be a list");
            return null;
        }

        void warnUnknownKeys(String... known) {
            Set<String> allowed = new LinkedHashSet<>();
            for (String key : known) allowed.add(key.toLowerCase(Locale.ROOT));
            for (Map.Entry<String, String> entry : originalKeys.entrySet()) {
                if (!allowed.contains(entry.getKey())) {
                    warnings.add(label + ": ignoring unknown key '" + entry.getValue() + "'");
                }
            }
        }
    }
}
