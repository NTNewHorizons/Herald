package com.ntnh.herald;

import java.io.IOException;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ChatComponentText;

import com.mojang.authlib.GameProfile;
import com.ntnh.herald.rolerewards.RoleRewardManager;
import com.ntnh.herald.security.IpAuthManager;
import com.ntnh.herald.security.TrustedIp;

public final class CommandHerald extends CommandBase {

    private static final String IPAUTH_USAGE = "/herald ipauth <status|reset> <player|uuid>";
    private static final String ROLE_REWARDS_USAGE = "/herald rolerewards <reload|check <player|uuid>|resync <player|uuid|all>>";

    private final IpAuthManager ipAuthManager;
    private final RoleRewardManager roleRewardManager;

    public CommandHerald(IpAuthManager ipAuthManager, RoleRewardManager roleRewardManager) {
        this.ipAuthManager = ipAuthManager;
        this.roleRewardManager = roleRewardManager;
    }

    @Override
    public String getCommandName() {
        return "herald";
    }

    @Override
    public String getCommandUsage(ICommandSender sender) {
        List<String> usages = new ArrayList<>();
        if (ipAuthManager != null) usages.add(IPAUTH_USAGE);
        if (roleRewardManager != null) usages.add(ROLE_REWARDS_USAGE);
        return String.join(" | ", usages);
    }

    @Override
    public int getRequiredPermissionLevel() {
        return 4;
    }

    @Override
    public void processCommand(ICommandSender sender, String[] args) {
        if (args.length >= 1 && "rolerewards".equalsIgnoreCase(args[0]) && roleRewardManager != null) {
            processRoleRewards(sender, args);
            return;
        }
        if (ipAuthManager == null || args.length != 3 || !"ipauth".equalsIgnoreCase(args[0])) {
            reply(sender, "\u00a7cUsage: " + getCommandUsage(sender));
            return;
        }

        GameProfile profile = resolveProfile(args[2]);
        if (profile == null || profile.getId() == null) {
            reply(sender, "\u00a7cUnknown player or UUID: " + args[2]);
            return;
        }

        if ("status".equalsIgnoreCase(args[1])) {
            showStatus(sender, profile);
        } else if ("reset".equalsIgnoreCase(args[1])) {
            reset(sender, profile);
        } else {
            reply(sender, "\u00a7cUsage: " + getCommandUsage(sender));
        }
    }

    private void processRoleRewards(ICommandSender sender, String[] args) {
        String action = args.length >= 2 ? args[1].toLowerCase(Locale.ROOT) : "";
        if ("reload".equals(action) && args.length == 2) {
            List<String> warnings = roleRewardManager.load();
            reply(
                sender,
                roleRewardManager.isEnabled() ? "§aRole rewards reloaded." : "§eRole rewards reloaded (disabled).");
            for (String warning : warnings) reply(sender, "§e- " + warning);
            return;
        }
        if ("resync".equals(action) && args.length == 3 && "all".equalsIgnoreCase(args[2])) {
            roleRewardManager.resyncAll();
            reply(sender, "§aQueued a role reward check for every linked account.");
            return;
        }
        if (("check".equals(action) || "resync".equals(action)) && args.length == 3) {
            GameProfile profile = resolveProfile(args[2]);
            if (profile == null || profile.getId() == null) {
                reply(sender, "§cUnknown player or UUID: " + args[2]);
                return;
            }
            if ("check".equals(action)) {
                reply(sender, "§bRole rewards for " + profile.getName() + ":");
                for (String line : roleRewardManager.describe(profile.getId())) reply(sender, line);
            } else {
                roleRewardManager.resync(profile.getId());
                reply(sender, "§aQueued a role reward check for " + profile.getName() + ".");
            }
            return;
        }
        reply(sender, "§cUsage: " + ROLE_REWARDS_USAGE);
    }

    private void showStatus(ICommandSender sender, GameProfile profile) {
        IpAuthManager.Status status = ipAuthManager.getStatus(profile.getId());
        List<TrustedIp> trustedIps = status.getTrustedIps();
        reply(
            sender,
            "\u00a7bHerald IP auth for " + profile.getName()
                + " ("
                + profile.getId()
                + "): "
                + trustedIps.size()
                + " trusted IP(s), "
                + status.getPendingChallenges()
                + " pending challenge(s).");
        DateFormat format = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM);
        for (TrustedIp trustedIp : trustedIps) {
            reply(
                sender,
                "\u00a77- " + trustedIp.getAddress()
                    .getText()
                    + " | first verified "
                    + format.format(new Date(trustedIp.getFirstVerifiedAt()))
                    + " | last seen "
                    + format.format(new Date(trustedIp.getLastSeenAt())));
        }
    }

    private void reset(ICommandSender sender, GameProfile profile) {
        try {
            ipAuthManager.reset(profile.getId());
            reply(sender, "\u00a7aReset trusted IPs and pending challenges for " + profile.getName() + ".");
        } catch (IOException e) {
            Herald.LOG.error("Could not reset IP authentication for " + profile.getId(), e);
            reply(sender, "\u00a7cCould not persist the IP-auth reset; nothing was changed.");
        }
    }

    private static GameProfile resolveProfile(String target) {
        MinecraftServer server = MinecraftServer.getServer();
        if (server == null) return null;
        try {
            UUID uuid = UUID.fromString(target);
            GameProfile profile = server.func_152358_ax()
                .func_152652_a(uuid);
            return profile != null ? profile : new GameProfile(uuid, target);
        } catch (IllegalArgumentException ignored) {
            return server.func_152358_ax()
                .func_152655_a(target);
        }
    }

    @Override
    public List<String> addTabCompletionOptions(ICommandSender sender, String[] args) {
        if (args.length == 1) {
            List<String> roots = new ArrayList<>();
            if (ipAuthManager != null) roots.add("ipauth");
            if (roleRewardManager != null) roots.add("rolerewards");
            return getListOfStringsMatchingLastWord(args, roots.toArray(new String[0]));
        }
        if (args.length == 2 && "ipauth".equalsIgnoreCase(args[0]) && ipAuthManager != null) {
            return getListOfStringsMatchingLastWord(args, "status", "reset");
        }
        if (args.length == 2 && "rolerewards".equalsIgnoreCase(args[0]) && roleRewardManager != null) {
            return getListOfStringsMatchingLastWord(args, "reload", "check", "resync");
        }
        if (args.length == 3 && "rolerewards".equalsIgnoreCase(args[0])) {
            if ("check".equalsIgnoreCase(args[1])) {
                return getListOfStringsMatchingLastWord(
                    args,
                    MinecraftServer.getServer()
                        .getAllUsernames());
            }
            if ("resync".equalsIgnoreCase(args[1])) {
                List<String> options = new ArrayList<>();
                options.add("all");
                Collections.addAll(
                    options,
                    MinecraftServer.getServer()
                        .getAllUsernames());
                return getListOfStringsMatchingLastWord(args, options.toArray(new String[0]));
            }
            return Collections.emptyList();
        }
        return Collections.emptyList();
    }

    @Override
    public boolean isUsernameIndex(String[] args, int index) {
        return index == 2;
    }

    private static void reply(ICommandSender sender, String message) {
        sender.addChatMessage(new ChatComponentText(message));
    }
}
