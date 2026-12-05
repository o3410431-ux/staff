package com.staffmode;

import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;

public final class StaffModePlugin extends JavaPlugin {

    private static final List<String> COMMANDS = List.of(
            "smode", "svanish", "srtp", "slog", "swarn", "skick", "sban", "sunban", "smod", "sunmod", "slist", "srevoke", "sinv", "sinredo");

    private StaffManager staff;
    private LogManager logs;

    @Override
    public void onEnable() {
        saveDefaultConfig();

        logs = new LogManager(this);
        StaffRoster roster = new StaffRoster(this);
        staff = new StaffManager(this, roster);
        LogPanel panel = new LogPanel(this, staff, logs);

        DeathStore deaths = new DeathStore(this);
        InvPanel invPanel = new InvPanel(this, staff);

        StaffCommands commands = new StaffCommands(this, staff, logs, panel, roster, invPanel, deaths);
        for (String name : COMMANDS) {
            PluginCommand command = getCommand(name);
            if (command == null) {
                getLogger().severe("Command '" + name + "' is missing from plugin.yml");
                continue;
            }
            command.setExecutor(commands);
            command.setTabCompleter(commands);
        }

        getServer().getPluginManager().registerEvents(new StaffListener(this, staff, logs), this);
        getServer().getPluginManager().registerEvents(panel, this);
        getServer().getPluginManager().registerEvents(deaths, this);
        getServer().getPluginManager().registerEvents(invPanel, this);

        if (getConfig().getBoolean("staff-mode.actionbar", true)) {
            getServer().getScheduler().runTaskTimer(this, staff::tickActionBars, 40L, 40L);
        }
    }

    @Override
    public void onDisable() {
        if (staff != null) {
            staff.exitAll();
        }
        if (logs != null) {
            logs.shutdown();
        }
    }
}
