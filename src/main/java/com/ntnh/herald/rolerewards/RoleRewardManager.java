package com.ntnh.herald.rolerewards;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.exceptions.ErrorResponseException;
import net.dv8tion.jda.api.requests.ErrorResponse;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.stats.StatFileWriter;
import net.minecraft.stats.StatisticsFile;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.player.AchievementEvent;

import org.apache.commons.io.IOUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.PlayerEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import github.scarsz.discordsrv.DiscordSRV;
import github.scarsz.discordsrv.api.Subscribe;
import github.scarsz.discordsrv.api.events.AccountLinkedEvent;
import github.scarsz.discordsrv.api.events.AccountUnlinkedEvent;
import github.scarsz.discordsrv.api.events.DiscordReadyEvent;
import github.scarsz.discordsrv.objects.managers.AccountLinkManager;
import github.scarsz.discordsrv.util.DiscordUtil;

/**
 * Grants Discord roles to linked players based on achievements, statistics and obtained items.
 * <p>
 * Game state is read on the server thread; Discord lookups and role changes run on a dedicated worker thread.
 */
public final class RoleRewardManager {

    public static final String CONFIG_FILE_NAME = "role-rewards.yml";
    private static final String STORE_FILE_NAME = "role-rewards-obtained.tsv";
    private static final String DEFAULT_CONFIG_RESOURCE = "/herald/role-rewards.yml";
    /** Offline players read their stats file from disk, so bulk resyncs are spread across ticks. */
    private static final int OFFLINE_EVALUATIONS_PER_TICK = 5;

    private static final Logger log = LogManager.getLogger("HeraldRoleRewards");

    private final File configFile;
    private final File storeFile;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "Herald-RoleRewards");
        thread.setDaemon(true);
        return thread;
    });

    private final ConcurrentLinkedQueue<Request> pending = new ConcurrentLinkedQueue<>();
    private final Map<UUID, Boolean> offlineBacklog = new LinkedHashMap<>();
    /** Per player: the rule results last sent to Discord. Unchanged results skip Discord entirely. */
    private final Map<UUID, String> lastApplied = new ConcurrentHashMap<>();
    private final Set<String> warnedOnce = ConcurrentHashMap.newKeySet();

    private volatile State state = State.inactive();
    private volatile boolean resyncOnlineRequested;
    private ObtainedItemStore store;
    private int ticksUntilCheck;
    private boolean registered;

    public RoleRewardManager(File dataFolder) {
        this.configFile = new File(dataFolder, CONFIG_FILE_NAME);
        this.storeFile = new File(dataFolder, STORE_FILE_NAME);
    }

    /** Registers event listeners. Rules are loaded later by {@link #load()}, once all mods registered content. */
    public void register() {
        if (registered) return;
        registered = true;
        MinecraftForge.EVENT_BUS.register(this);
        FMLCommonHandler.instance()
            .bus()
            .register(this);
        DiscordSRV.api.subscribe(new ApiListener());
    }

    /** Loads or reloads the config. Returns the warnings it produced. */
    public List<String> load() {
        List<String> warnings = new ArrayList<>();
        RoleRewardConfig config;
        try {
            writeDefaultConfigIfMissing();
            config = RoleRewardConfig.parse(new String(Files.readAllBytes(configFile.toPath()), StandardCharsets.UTF_8))
                .validate(MinecraftRewardData.VALIDATOR);
        } catch (IOException e) {
            warnings.add("Could not read " + configFile + "; role rewards are disabled: " + e.getMessage());
            config = RoleRewardConfig.disabled();
        }
        warnings.addAll(config.getWarnings());

        if (config.isEnabled() && !config.getItemKeys()
            .isEmpty() && store == null) {
            try {
                store = new ObtainedItemStore(storeFile.toPath());
            } catch (IOException e) {
                warnings.add(
                    "Could not read " + storeFile
                        + "; role rewards are disabled so roles are not removed by mistake: "
                        + e.getMessage());
                config = RoleRewardConfig.disabled();
            }
        }

        MinecraftRewardData.ItemIndex itemIndex = config.isEnabled()
            ? MinecraftRewardData.ItemIndex.build(config.getItemConditions())
            : MinecraftRewardData.ItemIndex.build(Collections.emptyList());
        state = new State(config, itemIndex);
        lastApplied.clear();
        warnedOnce.clear();
        ticksUntilCheck = config.getCheckIntervalSeconds() * 20;

        for (String warning : warnings) log.warn(warning);
        if (config.isEnabled()) {
            log.info(
                "Herald role rewards enabled with " + config.getRules()
                    .size() + " rule(s)");
            for (EntityPlayerMP player : MinecraftRewardData.onlinePlayers(MinecraftServer.getServer())) {
                enqueue(player.getUniqueID(), true);
            }
        }
        return warnings;
    }

    private void writeDefaultConfigIfMissing() throws IOException {
        if (configFile.exists()) return;
        try (InputStream in = RoleRewardManager.class.getResourceAsStream(DEFAULT_CONFIG_RESOURCE)) {
            if (in == null) throw new IOException("Missing bundled resource " + DEFAULT_CONFIG_RESOURCE);
            File parent = configFile.getParentFile();
            if (parent != null) parent.mkdirs();
            Files.write(configFile.toPath(), IOUtils.toByteArray(in));
        }
    }

    public boolean isEnabled() {
        return state.config.isEnabled();
    }

    public void shutdown() {
        state = State.inactive();
        worker.shutdown();
        try {
            worker.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread()
                .interrupt();
        }
    }

    /** Re-checks a player, bypassing the unchanged-results shortcut. Works for offline players too. */
    public void resync(UUID uuid) {
        enqueue(uuid, true);
    }

    /** Re-checks every linked account, including offline players. */
    public void resyncAll() {
        submit(() -> {
            AccountLinkManager links = accountLinks();
            if (links == null) return;
            for (UUID uuid : links.getLinkedAccounts()
                .values()) enqueue(uuid, true);
        });
    }

    /** Describes every rule for one player; for {@code /herald rolerewards check}. Server thread only. */
    public List<String> describe(UUID uuid) {
        List<String> lines = new ArrayList<>();
        State current = state;
        if (!current.config.isEnabled()) {
            lines.add("Role rewards are disabled.");
            return lines;
        }
        StatFileWriter stats = MinecraftRewardData.loadStats(MinecraftServer.getServer(), uuid);
        if (stats == null) {
            lines.add("No statistics found for that player.");
            return lines;
        }
        PlayerProgress progress = progressFor(uuid, stats);
        for (RoleRewardRule rule : current.config.getRules()) {
            boolean met = rule.isMet(progress);
            StringBuilder line = new StringBuilder();
            line.append(met ? "§a[met] " : "§c[not met] ")
                .append("§f#")
                .append(rule.getNumber())
                .append(' ')
                .append(rule.getRole());
            if (rule.getTier() != null) line.append(" §7(tier ")
                .append(rule.getTier())
                .append(')');
            line.append("§7: ");
            List<String> parts = new ArrayList<>();
            for (RewardCondition condition : rule.getConditions()) parts.add(condition.describe(progress));
            line.append(String.join(rule.getMatch() == RoleRewardRule.Match.ANY ? " OR " : ", ", parts));
            lines.add(line.toString());
        }
        return lines;
    }

    private void enqueue(UUID uuid, boolean force) {
        if (uuid != null) pending.add(new Request(uuid, force));
    }

    // ---------------------------------------------------------------- game events (server thread)

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        State current = state;
        if (!current.config.isEnabled()) {
            pending.clear();
            offlineBacklog.clear();
            return;
        }
        MinecraftServer server = MinecraftServer.getServer();

        if (resyncOnlineRequested) {
            resyncOnlineRequested = false;
            for (EntityPlayerMP player : MinecraftRewardData.onlinePlayers(server)) {
                enqueue(player.getUniqueID(), true);
            }
        }

        if (--ticksUntilCheck <= 0) {
            ticksUntilCheck = current.config.getCheckIntervalSeconds() * 20;
            for (EntityPlayerMP player : MinecraftRewardData.onlinePlayers(server)) {
                scanInventory(current, player);
                enqueue(player.getUniqueID(), false);
            }
        }

        Map<UUID, Boolean> requests = new LinkedHashMap<>();
        for (Request request; (request = pending.poll()) != null;) {
            requests.merge(request.uuid, request.force, Boolean::logicalOr);
        }
        for (Map.Entry<UUID, Boolean> request : requests.entrySet()) {
            EntityPlayerMP player = MinecraftRewardData.findOnlinePlayer(server, request.getKey());
            if (player != null) evaluate(current, request.getKey(), player.func_147099_x(), request.getValue());
            else offlineBacklog.merge(request.getKey(), request.getValue(), Boolean::logicalOr);
        }

        int budget = OFFLINE_EVALUATIONS_PER_TICK;
        java.util.Iterator<Map.Entry<UUID, Boolean>> backlog = offlineBacklog.entrySet()
            .iterator();
        while (budget-- > 0 && backlog.hasNext()) {
            Map.Entry<UUID, Boolean> request = backlog.next();
            backlog.remove();
            StatFileWriter stats = MinecraftRewardData.loadStats(server, request.getKey());
            if (stats != null) evaluate(current, request.getKey(), stats, request.getValue());
        }
    }

    @SubscribeEvent
    public void onAchievement(AchievementEvent event) {
        if (!state.config.isEnabled() || event.achievement == null) return;
        if (!(event.entityPlayer instanceof EntityPlayerMP)) return;
        EntityPlayerMP player = (EntityPlayerMP) event.entityPlayer;
        // Posted before the award is stored; skip repeats and awards Minecraft will refuse. Evaluation runs at the
        // end of the tick, after the award is stored.
        StatisticsFile stats = player.func_147099_x();
        if (stats == null || stats.hasAchievementUnlocked(event.achievement)
            || !stats.canUnlockAchievement(event.achievement)) return;
        enqueue(player.getUniqueID(), false);
    }

    @SubscribeEvent
    public void onPlayerLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (!state.config.isEnabled() || !(event.player instanceof EntityPlayerMP)) return;
        scanInventory(state, (EntityPlayerMP) event.player);
        enqueue(event.player.getUniqueID(), true);
    }

    @SubscribeEvent
    public void onItemPickup(PlayerEvent.ItemPickupEvent event) {
        if (event.pickedUp != null) onItemSeen(event.player, event.pickedUp.getEntityItem());
    }

    @SubscribeEvent
    public void onItemCrafted(PlayerEvent.ItemCraftedEvent event) {
        onItemSeen(event.player, event.crafting);
    }

    @SubscribeEvent
    public void onItemSmelted(PlayerEvent.ItemSmeltedEvent event) {
        onItemSeen(event.player, event.smelting);
    }

    private void onItemSeen(net.minecraft.entity.player.EntityPlayer player, ItemStack stack) {
        State current = state;
        if (!current.config.isEnabled() || current.itemIndex.isEmpty() || !(player instanceof EntityPlayerMP)) return;
        Set<String> matches = new HashSet<>();
        current.itemIndex.collect(stack, matches);
        if (!matches.isEmpty() && record(player.getUniqueID(), matches)) enqueue(player.getUniqueID(), false);
    }

    private void scanInventory(State current, EntityPlayerMP player) {
        if (current.itemIndex.isEmpty() || store == null || player.inventory == null) return;
        UUID uuid = player.getUniqueID();
        if (store.hasAll(uuid, current.itemKeys)) return;
        Set<String> matches = new HashSet<>();
        current.itemIndex.collectInventory(player.inventory, matches);
        if (!matches.isEmpty()) record(uuid, matches);
    }

    private boolean record(UUID uuid, Set<String> keys) {
        if (store == null) return false;
        try {
            return store.record(uuid, keys);
        } catch (IOException e) {
            warnOnce("store-write", "Could not save " + storeFile + ": " + e.getMessage());
            return false;
        }
    }

    private PlayerProgress progressFor(UUID uuid, StatFileWriter stats) {
        Set<String> obtained = store != null ? store.get(uuid) : Collections.emptySet();
        return new MinecraftRewardData.Progress(stats, obtained);
    }

    private void evaluate(State current, UUID uuid, StatFileWriter stats, boolean force) {
        List<RoleRewardRule> rules = current.config.getRules();
        if (rules.isEmpty()) return;
        PlayerProgress progress = progressFor(uuid, stats);
        boolean[] met = new boolean[rules.size()];
        StringBuilder signature = new StringBuilder(rules.size());
        for (int i = 0; i < rules.size(); i++) {
            met[i] = rules.get(i)
                .isMet(progress);
            signature.append(met[i] ? '1' : '0');
        }
        String results = signature.toString();
        if (!force && results.equals(lastApplied.get(uuid))) return;
        submit(() -> apply(current, uuid, met, results));
    }

    // ---------------------------------------------------------------- Discord side (worker thread)

    private void apply(State current, UUID uuid, boolean[] met, String results) {
        if (state != current || !DiscordSRV.isReady) return;
        AccountLinkManager links = accountLinks();
        if (links == null) return;
        String discordId = links.getDiscordId(uuid);
        // Unlinked players are remembered too; linking later forces a fresh check.
        lastApplied.put(uuid, results);
        if (discordId == null) return;

        List<RoleRewardRule> rules = current.config.getRules();
        Set<String> groupSyncRoles = groupSynchronizedRoleIds();
        Map<Guild, List<RoleRewardPlanner.PlannedRule>> byGuild = new HashMap<>();
        for (int i = 0; i < rules.size(); i++) {
            RoleRewardRule rule = rules.get(i);
            Role role = resolveRole(rule, groupSyncRoles);
            if (role == null) continue;
            byGuild.computeIfAbsent(role.getGuild(), ignored -> new ArrayList<>())
                .add(new RoleRewardPlanner.PlannedRule(role.getId(), rule.getTier(), rule.isRemoveWhenUnmet(), met[i]));
        }

        for (Map.Entry<Guild, List<RoleRewardPlanner.PlannedRule>> entry : byGuild.entrySet()) {
            Guild guild = entry.getKey();
            List<RoleRewardPlanner.PlannedRule> planned = entry.getValue();
            guild.retrieveMemberById(discordId)
                .queue(member -> {
                    RoleRewardPlanner.Plan plan = RoleRewardPlanner.plan(planned, roleIds(member));
                    if (plan.isEmpty()) return;
                    Set<Role> add = toRoles(guild, plan.getAdd());
                    Set<Role> remove = toRoles(guild, plan.getRemove());
                    log.info(
                        "Updating role rewards for " + member.getUser()
                            .getAsTag() + " (" + uuid + "): add " + names(add) + ", remove " + names(remove));
                    modifyRoles(member, add, remove, () -> lastApplied.remove(uuid, results));
                }, error -> {
                    // Not a member of this guild: wait for the next forced check (login, link, resync).
                    // Any other failure may be transient, so let the next periodic check retry.
                    if (!(error instanceof ErrorResponseException)
                        || ((ErrorResponseException) error).getErrorResponse() != ErrorResponse.UNKNOWN_MEMBER) {
                        lastApplied.remove(uuid, results);
                    }
                });
        }
    }

    private void removeOnUnlink(String discordId) {
        State current = state;
        if (!current.config.isEnabled() || !DiscordSRV.isReady || discordId == null) return;
        Set<String> groupSyncRoles = groupSynchronizedRoleIds();
        Map<Guild, List<String>> roleIdsByGuild = new HashMap<>();
        Map<Guild, List<Boolean>> flagsByGuild = new HashMap<>();
        for (RoleRewardRule rule : current.config.getRules()) {
            Role role = resolveRole(rule, groupSyncRoles);
            if (role == null) continue;
            roleIdsByGuild.computeIfAbsent(role.getGuild(), ignored -> new ArrayList<>())
                .add(role.getId());
            flagsByGuild.computeIfAbsent(role.getGuild(), ignored -> new ArrayList<>())
                .add(rule.isRemoveOnUnlink());
        }
        for (Map.Entry<Guild, List<String>> entry : roleIdsByGuild.entrySet()) {
            Guild guild = entry.getKey();
            List<Boolean> flags = flagsByGuild.get(guild);
            guild.retrieveMemberById(discordId)
                .queue(member -> {
                    Set<String> remove = RoleRewardPlanner
                        .rolesToRemoveOnUnlink(entry.getValue(), flags, roleIds(member));
                    if (remove.isEmpty()) return;
                    Set<Role> roles = toRoles(guild, remove);
                    log.info(
                        "Removing role rewards from unlinked " + member.getUser()
                            .getAsTag() + ": " + names(roles));
                    modifyRoles(member, Collections.emptySet(), roles, () -> {});
                }, error -> {});
        }
    }

    private Role resolveRole(RoleRewardRule rule, Set<String> groupSyncRoles) {
        JDA jda = DiscordUtil.getJda();
        if (jda == null) return null;
        String reference = rule.getRole();
        Role role = reference.matches("\\d+") ? jda.getRoleById(reference) : null;
        if (role == null) role = DiscordUtil.resolveRole(reference);
        if (role == null) {
            warnOnce(
                "role:" + reference,
                "Skipping role reward " + rule.describe() + ": no Discord role with that ID or name");
            return null;
        }
        if (groupSyncRoles.contains(role.getId())) {
            warnOnce(
                "groupsync:" + role.getId(),
                "Skipping role reward " + rule.describe()
                    + ": that role is also in GroupRoleSynchronizationGroupsAndRolesToSync, which would undo it");
            return null;
        }
        return role;
    }

    private static Set<String> groupSynchronizedRoleIds() {
        Set<String> ids = new HashSet<>();
        try {
            for (String reference : DiscordSRV.getPlugin()
                .getGroupSynchronizables()
                .values()) {
                Role role = reference.matches("\\d+") ? DiscordUtil.getRole(reference) : null;
                if (role == null) role = DiscordUtil.resolveRole(reference);
                if (role != null) ids.add(role.getId());
                else ids.add(reference);
            }
        } catch (RuntimeException ignored) {
            // Group sync is not configured.
        }
        return ids;
    }

    /**
     * Configuration problems (missing Manage Roles, role above the bot) are reported once and not retried; a failed
     * request runs {@code onRequestFailure} so the next periodic check can retry.
     */
    private void modifyRoles(Member member, Set<Role> add, Set<Role> remove, Runnable onRequestFailure) {
        Guild guild = member.getGuild();
        Set<Role> addable = interactable(guild, add);
        Set<Role> removable = interactable(guild, remove);
        if (addable.isEmpty() && removable.isEmpty()) return;
        try {
            guild.modifyMemberRoles(member, addable, removable)
                .queue(null, error -> {
                    onRequestFailure.run();
                    warnOnce(
                        "modify-request:" + guild.getId(),
                        "Could not change role rewards in " + guild.getName() + ": " + error.getMessage());
                });
        } catch (RuntimeException e) {
            warnOnce(
                "modify:" + guild.getId(),
                "Could not change role rewards in " + guild.getName()
                    + " (does the bot have Manage Roles?): "
                    + e.getMessage());
        }
    }

    private Set<Role> interactable(Guild guild, Set<Role> roles) {
        Set<Role> result = new LinkedHashSet<>();
        for (Role role : roles) {
            if (role.isManaged() || role.isPublicRole()) continue;
            if (guild.getSelfMember()
                .canInteract(role)) {
                result.add(role);
            } else {
                warnOnce(
                    "hierarchy:" + role.getId(),
                    "Cannot give or take role reward " + role.getName() + ": the bot's highest role is not above it");
            }
        }
        return result;
    }

    private static Set<String> roleIds(Member member) {
        Set<String> ids = new HashSet<>();
        for (Role role : member.getRoles()) ids.add(role.getId());
        return ids;
    }

    private static Set<Role> toRoles(Guild guild, Set<String> ids) {
        Set<Role> roles = new LinkedHashSet<>();
        for (String id : ids) {
            Role role = guild.getRoleById(id);
            if (role != null) roles.add(role);
        }
        return roles;
    }

    private static String names(Set<Role> roles) {
        if (roles.isEmpty()) return "nothing";
        List<String> names = new ArrayList<>();
        for (Role role : roles) names.add(role.getName());
        return String.join(", ", names);
    }

    private static AccountLinkManager accountLinks() {
        DiscordSRV plugin = DiscordSRV.getPlugin();
        return plugin != null ? plugin.getAccountLinkManager() : null;
    }

    private void submit(Runnable task) {
        try {
            worker.execute(() -> {
                try {
                    task.run();
                } catch (RuntimeException e) {
                    log.warn("Role reward update failed", e);
                }
            });
        } catch (RejectedExecutionException ignored) {
            // Shutting down.
        }
    }

    private void warnOnce(String key, String message) {
        if (warnedOnce.add(key)) log.warn(message);
    }

    /** DiscordSRV API listener; must be a public class with public methods. */
    public final class ApiListener {

        @Subscribe
        public void onAccountLinked(AccountLinkedEvent event) {
            if (event.getPlayer() != null) enqueue(
                event.getPlayer()
                    .getUniqueId(),
                true);
        }

        @Subscribe
        public void onAccountUnlinked(AccountUnlinkedEvent event) {
            if (event.getPlayer() != null) lastApplied.remove(
                event.getPlayer()
                    .getUniqueId());
            String discordId = event.getDiscordId();
            submit(() -> removeOnUnlink(discordId));
        }

        @Subscribe
        public void onDiscordReady(DiscordReadyEvent event) {
            lastApplied.clear();
            warnedOnce.clear();
            // Called on a JDA thread; the player list is read on the next server tick.
            resyncOnlineRequested = true;
        }
    }

    private static final class Request {

        final UUID uuid;
        final boolean force;

        Request(UUID uuid, boolean force) {
            this.uuid = uuid;
            this.force = force;
        }
    }

    private static final class State {

        final RoleRewardConfig config;
        final MinecraftRewardData.ItemIndex itemIndex;
        final Set<String> itemKeys;

        State(RoleRewardConfig config, MinecraftRewardData.ItemIndex itemIndex) {
            this.config = config;
            this.itemIndex = itemIndex;
            this.itemKeys = config.getItemKeys();
        }

        static State inactive() {
            return new State(RoleRewardConfig.disabled(), MinecraftRewardData.ItemIndex.build(Collections.emptyList()));
        }
    }
}
