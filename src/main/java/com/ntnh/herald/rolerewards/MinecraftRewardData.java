package com.ntnh.herald.rolerewards;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.stats.Achievement;
import net.minecraft.stats.AchievementList;
import net.minecraft.stats.StatBase;
import net.minecraft.stats.StatFileWriter;
import net.minecraft.stats.StatList;
import net.minecraft.stats.StatisticsFile;
import net.minecraftforge.common.AchievementPage;
import net.minecraftforge.oredict.OreDictionary;

import cpw.mods.fml.common.registry.GameData;

/** Bridges role-reward rules to 1.7.10 statistics, achievements, items and the ore dictionary. */
final class MinecraftRewardData {

    static final String VANILLA_PAGE = "Minecraft";

    private MinecraftRewardData() {}

    static final ReferenceValidator VALIDATOR = new ReferenceValidator() {

        @Override
        public boolean isKnownAchievement(String achievementId) {
            return StatList.func_151177_a(achievementId) instanceof Achievement;
        }

        @Override
        public boolean isKnownStat(String statId) {
            return StatList.func_151177_a(statId) != null;
        }

        @Override
        public boolean isKnownAchievementPage(String page) {
            return VANILLA_PAGE.equalsIgnoreCase(page) || findPage(page) != null;
        }

        @Override
        public boolean isKnownItem(String registryName) {
            return GameData.getItemRegistry()
                .containsKey(registryName);
        }

        @Override
        public boolean isKnownOre(String oreName) {
            return OreDictionary.doesOreNameExist(oreName);
        }
    };

    static AchievementPage findPage(String name) {
        for (AchievementPage page : AchievementPage.getAchievementPages()) {
            if (page.getName()
                .equalsIgnoreCase(name)) return page;
        }
        return null;
    }

    /** Reads a player's statistics without saving them. Online players use the live in-memory copy. */
    static StatFileWriter loadStats(MinecraftServer server, UUID uuid) {
        EntityPlayerMP online = findOnlinePlayer(server, uuid);
        if (online != null) return online.func_147099_x();
        if (server == null || server.worldServerForDimension(0) == null) return null;
        File statsDirectory = new File(
            server.worldServerForDimension(0)
                .getSaveHandler()
                .getWorldDirectory(),
            "stats");
        File file = new File(statsDirectory, uuid + ".json");
        if (!file.isFile()) return null;
        StatisticsFile stats = new StatisticsFile(server, file);
        stats.func_150882_a();
        return stats;
    }

    static EntityPlayerMP findOnlinePlayer(MinecraftServer server, UUID uuid) {
        if (server == null || server.getConfigurationManager() == null) return null;
        for (Object entry : server.getConfigurationManager().playerEntityList) {
            if (entry instanceof EntityPlayerMP && uuid.equals(((EntityPlayerMP) entry).getUniqueID())) {
                return (EntityPlayerMP) entry;
            }
        }
        return null;
    }

    static List<EntityPlayerMP> onlinePlayers(MinecraftServer server) {
        if (server == null || server.getConfigurationManager() == null) return Collections.emptyList();
        List<EntityPlayerMP> players = new ArrayList<>();
        for (Object entry : server.getConfigurationManager().playerEntityList) {
            if (entry instanceof EntityPlayerMP) players.add((EntityPlayerMP) entry);
        }
        return players;
    }

    static final class Progress implements PlayerProgress {

        private final StatFileWriter stats;
        private final Set<String> obtained;
        private final Map<String, Integer> achievementCounts = new HashMap<>();

        Progress(StatFileWriter stats, Set<String> obtained) {
            this.stats = stats;
            this.obtained = obtained;
        }

        @Override
        public boolean hasAchievement(String achievementId) {
            StatBase stat = StatList.func_151177_a(achievementId);
            return stat instanceof Achievement && stats.hasAchievementUnlocked((Achievement) stat);
        }

        @Override
        public long getStat(String statId) {
            StatBase stat = StatList.func_151177_a(statId);
            return stat == null ? 0 : stats.writeStat(stat);
        }

        @Override
        public int countAchievements(String page) {
            String cacheKey = page == null ? "" : page.toLowerCase(java.util.Locale.ROOT);
            Integer cached = achievementCounts.get(cacheKey);
            if (cached != null) return cached;

            Collection<Achievement> candidates;
            if (page == null) {
                candidates = AchievementList.achievementList;
            } else if (VANILLA_PAGE.equalsIgnoreCase(page)) {
                candidates = new ArrayList<>();
                for (Achievement achievement : AchievementList.achievementList) {
                    if (!AchievementPage.isAchievementInPages(achievement)) candidates.add(achievement);
                }
            } else {
                AchievementPage found = findPage(page);
                candidates = found != null ? found.getAchievements() : Collections.emptyList();
            }

            int count = 0;
            for (Achievement achievement : candidates) if (stats.hasAchievementUnlocked(achievement)) count++;
            achievementCounts.put(cacheKey, count);
            return count;
        }

        @Override
        public boolean hasObtained(String itemKey) {
            return obtained.contains(itemKey);
        }
    }

    /** Maps items to the obtained-item keys they satisfy; one hash lookup per inventory slot. */
    static final class ItemIndex {

        private static final int ANY_META = -1;

        private final Map<Item, List<Entry>> entries = new HashMap<>();

        private static final class Entry {

            final int meta;
            final String key;

            Entry(int meta, String key) {
                this.meta = meta;
                this.key = key;
            }
        }

        static ItemIndex build(List<RewardCondition.ItemObtained> conditions) {
            ItemIndex index = new ItemIndex();
            for (RewardCondition.ItemObtained condition : conditions) {
                if (condition.getOre() != null) {
                    for (ItemStack ore : OreDictionary.getOres(condition.getOre())) {
                        if (ore == null || ore.getItem() == null) continue;
                        int meta = ore.getItemDamage() == OreDictionary.WILDCARD_VALUE ? ANY_META : ore.getItemDamage();
                        index.add(ore.getItem(), meta, condition.getItemKey());
                    }
                } else if (GameData.getItemRegistry()
                    .containsKey(condition.getItem())) {
                        Item item = GameData.getItemRegistry()
                            .getObject(condition.getItem());
                        Integer meta = condition.getMeta();
                        if (item != null) index.add(item, meta == null ? ANY_META : meta, condition.getItemKey());
                    }
            }
            return index;
        }

        private void add(Item item, int meta, String key) {
            entries.computeIfAbsent(item, ignored -> new ArrayList<>())
                .add(new Entry(meta, key));
        }

        boolean isEmpty() {
            return entries.isEmpty();
        }

        void collect(ItemStack stack, Set<String> out) {
            if (stack == null || stack.getItem() == null) return;
            List<Entry> candidates = entries.get(stack.getItem());
            if (candidates == null) return;
            int damage = stack.getItemDamage();
            for (Entry entry : candidates) if (entry.meta == ANY_META || entry.meta == damage) out.add(entry.key);
        }

        void collectInventory(InventoryPlayer inventory, Set<String> out) {
            for (ItemStack stack : inventory.mainInventory) collect(stack, out);
            for (ItemStack stack : inventory.armorInventory) collect(stack, out);
            collect(inventory.getItemStack(), out);
        }
    }
}
