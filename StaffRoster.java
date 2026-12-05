package com.staffmode;

import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Who is allowed to use staff commands.
 *
 * - The owner (config "owner", default Oll1eonMC) can use everything, and is the ONLY one who can /smod and /sunmod.
 * - Mods are added by the owner with /smod and saved in plugins/StaffMode/staff.yml.
 * - Console counts as owner. Names are compared case-insensitively.
 */
final class StaffRoster {

    private final StaffModePlugin plugin;
    private final File file;
    private final YamlConfiguration data;
    private final Set<String> mods = new LinkedHashSet<>(); // lower-case names

    StaffRoster(StaffModePlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "staff.yml");
        this.data = YamlConfiguration.loadConfiguration(file);
        for (String name : data.getStringList("mods")) {
            mods.add(name.toLowerCase(Locale.ROOT));
        }
    }

    String ownerName() {
        return plugin.getConfig().getString("owner", "Oll1eonMC");
    }

    boolean isOwnerName(String name) {
        return name != null && name.equalsIgnoreCase(ownerName());
    }

    boolean isOwner(CommandSender sender) {
        return !(sender instanceof org.bukkit.entity.Player) || isOwnerName(sender.getName());
    }

    boolean isMod(String name) {
        return name != null && mods.contains(name.toLowerCase(Locale.ROOT));
    }

    /** Owner, a listed mod, or (optionally) anyone with the staffmode.use permission. */
    boolean canUse(CommandSender sender) {
        if (isOwner(sender) || isMod(sender.getName())) {
            return true;
        }
        return plugin.getConfig().getBoolean("allow-permission-fallback", true) && sender.hasPermission("staffmode.use");
    }

    /** Returns false if they were already a mod. */
    boolean add(String name) {
        boolean added = mods.add(name.toLowerCase(Locale.ROOT));
        if (added) save();
        return added;
    }

    /** Returns false if they weren't a mod. */
    boolean remove(String name) {
        boolean removed = mods.remove(name.toLowerCase(Locale.ROOT));
        if (removed) save();
        return removed;
    }

    List<String> mods() {
        List<String> list = new ArrayList<>(mods);
        Collections.sort(list);
        return list;
    }

    private void save() {
        data.set("mods", new ArrayList<>(mods));
        try {
            data.save(file);
        } catch (IOException ex) {
            plugin.getLogger().warning("Could not save staff.yml: " + ex.getMessage());
        }
    }
}
