package com.staffmode;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerKickEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.ServerCommandEvent;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Join/quit handling and the command + kick logging. */
final class StaffListener implements Listener {

    private final StaffManager staff;
    private final LogManager logs;

    private final Set<String> ignoredKickReasons;
    private final Set<String> hiddenCommands;
    private final boolean logConsole;

    StaffListener(StaffModePlugin plugin, StaffManager staff, LogManager logs) {
        this.staff = staff;
        this.logs = logs;
        this.ignoredKickReasons = lower(plugin.getConfig().getStringList("logs.ignored-kick-reasons"));
        this.hiddenCommands = lower(plugin.getConfig().getStringList("logs.hidden-commands"));
        this.logConsole = plugin.getConfig().getBoolean("logs.log-console-commands", true);
    }

    // ---- join / quit ------------------------------------------------------

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        staff.restoreAfterCrash(player);
        staff.applyHidingTo(player);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        if (staff.isVanished(player)) {
            event.setQuitMessage(null); // vanished staff leave silently
        }
        staff.exitStaffMode(player, true);
    }

    // ---- command log ------------------------------------------------------

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerCommand(PlayerCommandPreprocessEvent event) {
        Player player = event.getPlayer();
        String line = event.getMessage();
        if (isPanelClick(line)) {
            return; // buttons in the /slog panel run "/slog @..." - that's not worth logging
        }
        logCommand(player.getName(), line);
        trackVanillaPunishment(player, player.getName(), line);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onConsoleCommand(ServerCommandEvent event) {
        CommandSender sender = event.getSender();
        String actor = sender instanceof ConsoleCommandSender ? "Console" : sender.getName();
        if (logConsole) {
            logCommand(actor, event.getCommand());
        }
        trackVanillaPunishment(sender, actor, event.getCommand());
    }

    private void logCommand(String actor, String commandLine) {
        String text = commandLine.startsWith("/") ? commandLine : "/" + commandLine;
        String root = rootOf(commandLine);
        if (hiddenCommands.contains(root)) {
            text = "/" + root + " [hidden]";
        }
        logs.logCommand(actor, text);
    }

    // ---- kicks and vanilla bans -------------------------------------------

    /**
     * Staff who use the normal /kick, /ban, /pardon commands (or the console does) are logged too.
     * Other plugins' ban commands are only visible in the command log.
     */
    private void trackVanillaPunishment(CommandSender sender, String actor, String commandLine) {
        String line = commandLine.startsWith("/") ? commandLine.substring(1) : commandLine;
        String[] tokens = line.trim().split("\\s+");
        if (tokens.length < 2) {
            return;
        }
        String root = rootOf(line);
        if (sender instanceof Player && !sender.hasPermission("minecraft.command." + root)) {
            return; // they weren't allowed to run it, so nothing will happen
        }

        String target = tokens[1];
        String reason = tokens.length > 2 ? String.join(" ", List.of(tokens).subList(2, tokens.length)) : "";

        switch (root) {
            case "kick" -> {
                Player victim = Bukkit.getPlayerExact(target);
                if (victim != null) {
                    logs.expectKick(victim.getUniqueId(), actor, reason.isEmpty() ? "Kicked by an operator" : reason);
                }
            }
            case "ban" -> {
                Player victim = Bukkit.getPlayerExact(target);
                if (victim != null) {
                    logs.suppressKick(victim.getUniqueId());
                }
                logs.logPunishment("BAN", actor, target, reason.isEmpty() ? "Banned by an operator" : reason);
            }
            case "ban-ip" -> logs.logPunishment("BANIP", actor, target, reason);
            case "pardon" -> logs.logPunishment("UNBAN", actor, target, "");
            case "pardon-ip" -> logs.logPunishment("UNBANIP", actor, target, "");
            default -> {
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onKick(PlayerKickEvent event) {
        Player player = event.getPlayer();
        if (logs.isKickSuppressed(player.getUniqueId())) {
            return;
        }
        LogManager.PendingKick pending = logs.takeKick(player.getUniqueId());
        if (pending != null) {
            logs.logPunishment("KICK", pending.actor(), player.getName(), pending.reason());
            return;
        }

        String reason = ChatColor.stripColor(String.valueOf(event.getReason()));
        String lowered = reason.toLowerCase(Locale.ROOT);
        for (String ignored : ignoredKickReasons) {
            if (lowered.contains(ignored)) {
                return;
            }
        }
        logs.logPunishment("KICK", "System", player.getName(), reason);
    }

    // ---- helpers ----------------------------------------------------------

    private static boolean isPanelClick(String commandLine) {
        String[] tokens = commandLine.trim().split("\\s+");
        return tokens.length >= 2 && rootOf(commandLine).equals("slog") && tokens[1].startsWith("@");
    }

    private static String rootOf(String commandLine) {
        String line = commandLine.startsWith("/") ? commandLine.substring(1) : commandLine;
        String root = line.trim().split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        int colon = root.indexOf(':'); // minecraft:kick -> kick
        return colon >= 0 ? root.substring(colon + 1) : root;
    }

    private static Set<String> lower(List<String> values) {
        Set<String> result = new HashSet<>();
        for (String value : values) {
            result.add(value.toLowerCase(Locale.ROOT));
        }
        return result;
    }
}
