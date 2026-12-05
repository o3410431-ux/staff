package com.staffmode;

import org.bukkit.BanList;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/** Handles every staff command. Everything except /smode only works while the player is in staff mode. */
final class StaffCommands implements CommandExecutor, TabCompleter {

    private static final Set<String> TAKES_PLAYER = Set.of("swarn", "skick", "sban", "sunban", "slog", "sunmod", "smod", "srevoke", "sinv", "sinredo");

    private final StaffModePlugin plugin;
    private final StaffManager staff;
    private final LogManager logs;
    private final LogPanel panel;
    private final StaffRoster roster;
    private final InvPanel invPanel;
    private final DeathStore deaths;
    private final String prefix;

    StaffCommands(StaffModePlugin plugin, StaffManager staff, LogManager logs, LogPanel panel, StaffRoster roster,
                  InvPanel invPanel, DeathStore deaths) {
        this.plugin = plugin;
        this.roster = roster;
        this.invPanel = invPanel;
        this.deaths = deaths;
        this.staff = staff;
        this.logs = logs;
        this.panel = panel;
        this.prefix = plugin.getConfig().getString("prefix", "&8[&bStaff&8] &7");
    }

    // ---- entry point ------------------------------------------------------

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String name = command.getName().toLowerCase(Locale.ROOT);

        if (!roster.canUse(sender)) {
            msg(sender, "&cYou don't have permission to use staff commands.");
            return true;
        }

        // Roster management: owner only, works without staff mode.
        if (name.equals("smod") || name.equals("sunmod") || name.equals("slist")) {
            if (!roster.isOwner(sender)) {
                msg(sender, "&cOnly the owner can manage the staff list.");
                return true;
            }
            return switch (name) {
                case "smod" -> addMod(sender, args);
                case "sunmod" -> removeMod(sender, args);
                default -> listMods(sender);
            };
        }

        if (name.equals("smode")) {
            return toggleStaffMode(sender);
        }

        // The gate: nothing else works unless you are in staff mode.
        if (sender instanceof Player player && !staff.isStaff(player)) {
            msg(sender, "&cYou must be in staff mode first. Run &f/smode&c.");
            return true;
        }

        return switch (name) {
            case "svanish" -> vanish(sender);
            case "srtp" -> randomTeleport(sender);
            case "slog" -> openLogPanel(sender, args);
            case "swarn" -> warn(sender, args);
            case "skick" -> kick(sender, args);
            case "sban" -> ban(sender, args);
            case "sunban" -> unban(sender, args);
            case "srevoke" -> revoke(sender, args);
            case "sinv" -> viewInventory(sender, args);
            case "sinredo" -> inventoryRedo(sender, args);
            default -> false;
        };
    }

    // ---- /smode, /svanish, /srtp, /slog -----------------------------------

    private boolean toggleStaffMode(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            msg(sender, "&cOnly players can use staff mode.");
            return true;
        }
        if (staff.isStaff(player)) {
            staff.exitStaffMode(player, false);
            msg(player, "&cStaff mode disabled. &7Staff commands are locked again.");
        } else {
            staff.enterStaffMode(player);
            msg(player, "&aStaff mode enabled. &7Commands: &f/sv /srtp /slog /swarn /skick /sban /sunban /srevoke /sinv /sinredo"
                    + (roster.isOwner(player) ? " /smod /sunmod /slist" : ""));
        }
        return true;
    }

    private boolean vanish(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            msg(sender, "&cOnly players can vanish.");
            return true;
        }
        boolean nowVanished = staff.toggleVanish(player);
        if (nowVanished) {
            boolean noclip = plugin.getConfig().getBoolean("vanish.noclip", true);
            msg(player, "&aVanish enabled. &7You are hidden from players" + (noclip ? " and can pass through blocks." : "."));
        } else {
            msg(player, "&cVanish disabled. &7You are visible again.");
        }
        return true;
    }

    private boolean randomTeleport(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            msg(sender, "&cOnly players can teleport.");
            return true;
        }
        if (!staff.isVanished(player)) {
            msg(player, "&cYou must be vanished to use this. Run &f/sv&c first.");
            return true;
        }
        Player target = staff.randomTeleport(player);
        if (target == null) {
            msg(player, "&cThere is nobody eligible online to teleport to.");
        } else {
            msg(player, "&aTeleported to &f" + target.getName() + "&a.");
        }
        return true;
    }

    /** /slog opens the panel; /slog <username> jumps straight to that player's logs. */
    private boolean openLogPanel(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            msg(sender, "&cThe log panel is for players. The raw logs are in plugins/StaffMode/logs/.");
            return true;
        }
        if (args.length > 0) {
            if (!validName(sender, args[0])) return true;
            panel.openPlayer(player, args[0]);
        } else {
            panel.openMenu(player);
        }
        return true;
    }

    // ---- punishments ------------------------------------------------------

    private boolean warn(CommandSender sender, String[] args) {
        if (args.length < 2) {
            msg(sender, "&cUsage: /swarn <player> <reason>");
            return true;
        }
        String target = args[0];
        if (!validName(sender, target)) return true;

        String reason = Util.join(args, 1);
        String actor = actorName(sender);
        Player online = visiblePlayer(sender, target);
        String shown = online != null ? online.getName() : target;

        if (online != null) {
            online.sendMessage(Util.color("&c&lWARNING &7from staff: &f") + reason);
        }
        logs.logPunishment("WARN", actor, shown, reason);
        notifyStaff(sender, "&f" + actor + " &7warned &f" + shown + "&7: &f" + reason);
        msg(sender, "&aWarning logged for &f" + shown + "&a." + (online == null ? " &7(They are offline and won't see it.)" : ""));
        return true;
    }

    private boolean kick(CommandSender sender, String[] args) {
        if (args.length < 1) {
            msg(sender, "&cUsage: /skick <player> [reason]");
            return true;
        }
        Player target = visiblePlayer(sender, args[0]);
        if (target == null) {
            msg(sender, "&cThat player isn't online.");
            return true;
        }
        if (sender instanceof Player self && self.equals(target)) {
            msg(sender, "&cYou can't kick yourself.");
            return true;
        }
        String reason = args.length > 1 ? Util.join(args, 1) : "Kicked by staff";
        String actor = actorName(sender);
        String targetName = target.getName();

        logs.expectKick(target.getUniqueId(), actor, reason); // the kick listener writes the log line
        target.kickPlayer(Util.color("&cYou have been kicked.\n&7Reason: &f") + reason);

        notifyStaff(sender, "&f" + actor + " &7kicked &f" + targetName + "&7: &f" + reason);
        msg(sender, "&aKicked &f" + targetName + "&a.");
        return true;
    }

    private boolean ban(CommandSender sender, String[] args) {
        if (args.length < 1) {
            msg(sender, "&cUsage: /sban <player> [reason]");
            return true;
        }
        String target = args[0];
        if (!validName(sender, target)) return true;

        String reason = args.length > 1 ? Util.join(args, 1) : "Banned by staff";
        String actor = actorName(sender);
        Player online = Bukkit.getPlayerExact(target);
        String shown = online != null ? online.getName() : target;

        if (online != null) {
            logs.suppressKick(online.getUniqueId()); // the ban's kick shouldn't also appear as a KICK entry
        }
        // Uses the normal server ban list, so it also shows up in Aternos' banned players list.
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "ban " + target + " " + reason);

        logs.logPunishment("BAN", actor, shown, reason);
        notifyStaff(sender, "&f" + actor + " &7banned &f" + shown + "&7: &f" + reason);
        msg(sender, "&aBanned &f" + shown + "&a.");
        return true;
    }

    private boolean unban(CommandSender sender, String[] args) {
        if (args.length < 1) {
            msg(sender, "&cUsage: /sunban <player>");
            return true;
        }
        String target = args[0];
        if (!validName(sender, target)) return true;

        String actor = actorName(sender);
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "pardon " + target);

        logs.logPunishment("UNBAN", actor, target, "");
        notifyStaff(sender, "&f" + actor + " &7unbanned &f" + target + "&7.");
        msg(sender, "&aUnbanned &f" + target + "&a.");
        return true;
    }

    // ---- revoke, inventory view, inventory restore ------------------------

    /** Undoes a player's latest punishment: an active ban first, otherwise their latest un-revoked warning. */
    @SuppressWarnings("deprecation")
    private boolean revoke(CommandSender sender, String[] args) {
        if (args.length != 1) {
            msg(sender, "&cUsage: /srevoke <player>");
            return true;
        }
        String target = args[0];
        if (!validName(sender, target)) return true;
        String actor = actorName(sender);

        if (Bukkit.getBanList(BanList.Type.NAME).isBanned(target)) {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "pardon " + target);
            logs.logPunishment("REVOKE", actor, target, "Ban revoked");
            notifyStaff(sender, "&f" + actor + " &7revoked the ban on &f" + target + "&7.");
            msg(sender, "&aRevoked the ban on &f" + target + "&a. &7Run &f/srevoke " + target + " &7again to revoke a warning.");
            return true;
        }

        logs.readPunishments()
                .thenAccept(entries -> Bukkit.getScheduler().runTask(plugin, () -> {
                    List<LogManager.Entry> warns = new ArrayList<>();
                    int revoked = 0;
                    for (LogManager.Entry entry : entries) {
                        if (!entry.target().equalsIgnoreCase(target)) continue;
                        if (entry.type().equals("WARN")) {
                            warns.add(entry);
                        } else if (entry.type().equals("REVOKE") && entry.detail().startsWith("Warning")) {
                            revoked++;
                        }
                    }
                    int active = warns.size() - revoked;
                    if (active <= 0) {
                        msg(sender, "&f" + target + " &chas no active warnings or bans to revoke.");
                        return;
                    }
                    LogManager.Entry latest = warns.get(active - 1);
                    logs.logPunishment("REVOKE", actor, target, "Warning revoked: " + latest.detail());
                    notifyStaff(sender, "&f" + actor + " &7revoked a warning on &f" + target + "&7: &f" + latest.detail());
                    msg(sender, "&aRevoked the warning on &f" + target + "&a: &f" + latest.detail());
                    Player online = Bukkit.getPlayerExact(target);
                    if (online != null) {
                        online.sendMessage(Util.color("&aA warning against you was revoked by staff."));
                    }
                }))
                .exceptionally(ex -> {
                    plugin.getLogger().warning("Could not read the punishment log: " + ex);
                    return null;
                });
        return true;
    }

    private boolean viewInventory(CommandSender sender, String[] args) {
        if (!(sender instanceof Player viewer)) {
            msg(sender, "&cOnly players can open the inventory viewer.");
            return true;
        }
        if (args.length != 1) {
            msg(sender, "&cUsage: /sinv <player>");
            return true;
        }
        Player target = visiblePlayer(sender, args[0]);
        if (target == null) {
            msg(sender, "&cThat player isn't online.");
            return true;
        }
        invPanel.open(viewer, target);
        return true;
    }

    /** Gives a player back the inventory they had when they last died. */
    private boolean inventoryRedo(CommandSender sender, String[] args) {
        if (args.length != 1) {
            msg(sender, "&cUsage: /sinredo <player>");
            return true;
        }
        Player target = visiblePlayer(sender, args[0]);
        if (target == null) {
            msg(sender, "&cThat player has to be online to get their items back.");
            return true;
        }
        DeathStore.Restored result = deaths.restore(target);
        if (result == null) {
            msg(sender, "&cThere is no saved death inventory for &f" + target.getName() + "&c.");
            return true;
        }
        String actor = actorName(sender);
        logs.logPunishment("INVREDO", actor, target.getName(),
                "Restored " + result.stacks() + " item stacks from the death at " + result.when() + " (" + result.where() + ")");
        notifyStaff(sender, "&f" + actor + " &7restored the last-death inventory of &f" + target.getName() + "&7.");
        msg(sender, "&aGave &f" + target.getName() + " &aback " + result.stacks() + " item stack(s) from their death on "
                + result.when() + " &7(" + result.where() + ")&a."
                + (result.dropped() > 0 ? " &e" + result.dropped() + " didn't fit and were dropped at their feet." : ""));
        target.sendMessage(Util.color("&aStaff restored your inventory from your last death."));
        return true;
    }

    // ---- roster (owner only) ----------------------------------------------

    private boolean addMod(CommandSender sender, String[] args) {
        if (args.length != 1) {
            msg(sender, "&cUsage: /smod <player>");
            return true;
        }
        String target = args[0];
        if (!validName(sender, target)) return true;
        if (roster.isOwnerName(target)) {
            msg(sender, "&cThat's the owner - they already have full access.");
            return true;
        }
        if (!roster.add(target)) {
            msg(sender, "&f" + target + " &cis already a mod.");
            return true;
        }
        msg(sender, "&aAdded &f" + target + " &aas a mod. &7They can use staff commands but can't add or remove staff.");
        Player online = Bukkit.getPlayerExact(target);
        if (online != null) {
            msg(online, "&aYou were added to the staff team. &7Run &f/smode &7to start.");
        }
        return true;
    }

    private boolean removeMod(CommandSender sender, String[] args) {
        if (args.length != 1) {
            msg(sender, "&cUsage: /sunmod <player>");
            return true;
        }
        String target = args[0];
        if (!validName(sender, target)) return true;
        if (roster.isOwnerName(target)) {
            msg(sender, "&cYou can't remove the owner.");
            return true;
        }
        if (!roster.remove(target)) {
            msg(sender, "&f" + target + " &cisn't on the mod list.");
            return true;
        }
        msg(sender, "&aRemoved &f" + target + " &afrom the mods.");
        Player online = Bukkit.getPlayerExact(target);
        if (online != null) {
            staff.exitStaffMode(online, false); // drop them out of staff mode / vanish right now
            msg(online, "&cYou were removed from the staff team.");
        }
        return true;
    }

    private boolean listMods(CommandSender sender) {
        List<String> mods = roster.mods();
        msg(sender, "&7Owner: &f" + roster.ownerName());
        msg(sender, "&7Mods (" + mods.size() + "): &f" + (mods.isEmpty() ? "none" : String.join(", ", mods)));
        return true;
    }

    // ---- tab completion ---------------------------------------------------

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        if (!roster.canUse(sender)) {
            return Collections.emptyList();
        }
        String name = command.getName().toLowerCase(Locale.ROOT);
        if ((name.equals("smod") || name.equals("sunmod")) && !roster.isOwner(sender)) {
            return Collections.emptyList();
        }
        boolean management = name.equals("smod") || name.equals("sunmod") || name.equals("slist");
        if (!name.equals("smode") && !management && sender instanceof Player player && !staff.isStaff(player)) {
            return Collections.emptyList();
        }
        if (args.length != 1 || !TAKES_PLAYER.contains(name)) {
            return Collections.emptyList();
        }
        String current = args[0].toLowerCase(Locale.ROOT);
        if (name.equals("sunmod")) {
            return roster.mods().stream().filter(n -> n.startsWith(current)).collect(Collectors.toList());
        }
        return visibleNames(sender).stream()
                .filter(option -> option.toLowerCase(Locale.ROOT).startsWith(current))
                .sorted()
                .collect(Collectors.toList());
    }

    private List<String> visibleNames(CommandSender sender) {
        List<String> names = new ArrayList<>();
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (sender instanceof Player viewer && !viewer.canSee(online)) continue; // don't leak vanished staff
            names.add(online.getName());
        }
        return names;
    }

    // ---- helpers ----------------------------------------------------------

    private void msg(CommandSender sender, String text) {
        sender.sendMessage(Util.color(prefix + text));
    }

    /** Sends a line to every staff member currently in staff mode (except the one who did it) and the console. */
    private void notifyStaff(CommandSender except, String text) {
        String line = Util.color(prefix + text);
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (staff.isStaff(online) && !online.equals(except)) {
                online.sendMessage(line);
            }
        }
        if (except instanceof Player) {
            plugin.getLogger().info(ChatColor.stripColor(line));
        }
    }

    private static String actorName(CommandSender sender) {
        return sender instanceof Player ? sender.getName() : "Console";
    }

    private boolean validName(CommandSender sender, String name) {
        if (Util.PLAYER_NAME.matcher(name).matches()) {
            return true;
        }
        msg(sender, "&cThat isn't a valid player name.");
        return false;
    }

    /** An online player, but only if the sender is allowed to see them (hides vanished staff). */
    private Player visiblePlayer(CommandSender sender, String name) {
        Player target = Bukkit.getPlayerExact(name);
        if (target == null) {
            return null;
        }
        if (sender instanceof Player viewer && !viewer.canSee(target)) {
            return null;
        }
        return target;
    }
}
