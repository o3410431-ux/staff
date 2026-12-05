package com.staffmode;

import org.bukkit.Location;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.io.File;
import java.io.IOException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Remembers each player's inventory (items, armor, offhand) from their LAST death so /sinredo can give it back.
 * One file per player in plugins/StaffMode/deaths/. A death with an empty inventory never overwrites it.
 */
final class DeathStore implements Listener {

    record Restored(int stacks, int dropped, String when, String where) {
    }

    private final StaffModePlugin plugin;
    private final File dir;
    private final DateTimeFormatter timeFormat;

    DeathStore(StaffModePlugin plugin) {
        this.plugin = plugin;
        this.dir = new File(plugin.getDataFolder(), "deaths");
        if (!dir.exists() && !dir.mkdirs()) {
            plugin.getLogger().warning("Could not create the deaths folder.");
        }
        ZoneId zone;
        try {
            zone = ZoneId.of(plugin.getConfig().getString("log-timezone", "UTC"));
        } catch (DateTimeException ex) {
            zone = ZoneId.of("UTC");
        }
        this.timeFormat = DateTimeFormatter.ofPattern("dd MMM HH:mm", Locale.ENGLISH).withZone(zone);
    }

    private File fileFor(UUID id) {
        return new File(dir, id + ".yml");
    }

    // ---- saving -----------------------------------------------------------

    /** MONITOR: the inventory is still intact here, and other plugins have had their say about keepInventory. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        if (event.getKeepInventory()) {
            return; // they keep their items, nothing was lost
        }
        Player player = event.getEntity();
        PlayerInventory inv = player.getInventory();
        List<ItemStack> storage = copy(inv.getStorageContents());
        List<ItemStack> armor = copy(inv.getArmorContents());
        List<ItemStack> extra = copy(inv.getExtraContents());
        if (allEmpty(storage) && allEmpty(armor) && allEmpty(extra)) {
            return; // don't overwrite a good snapshot with an empty one (e.g. dying twice in a row)
        }

        Location loc = player.getLocation();
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("name", player.getName());
        yaml.set("time", System.currentTimeMillis());
        yaml.set("world", loc.getWorld() == null ? "?" : loc.getWorld().getName());
        yaml.set("x", loc.getBlockX());
        yaml.set("y", loc.getBlockY());
        yaml.set("z", loc.getBlockZ());
        yaml.set("storage", storage);
        yaml.set("armor", armor);
        yaml.set("extra", extra);
        try {
            yaml.save(fileFor(player.getUniqueId()));
        } catch (IOException ex) {
            plugin.getLogger().warning("Could not save the death inventory of " + player.getName() + ": " + ex.getMessage());
        }
    }

    // ---- restoring --------------------------------------------------------

    /**
     * Gives the saved items back. Nothing the player holds now is replaced: an item goes back to its old slot if
     * that slot is free, otherwise into any free slot, otherwise it drops at their feet.
     * Returns null if there is no saved death. The snapshot is deleted afterwards so it can't be used twice.
     */
    Restored restore(Player target) {
        File file = fileFor(target.getUniqueId());
        if (!file.exists()) {
            return null;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        List<ItemStack> storage = items(yaml.getList("storage"));
        List<ItemStack> armor = items(yaml.getList("armor"));
        List<ItemStack> extra = items(yaml.getList("extra"));

        PlayerInventory inv = target.getInventory();
        List<ItemStack> leftovers = new ArrayList<>();
        int stacks = 0;

        for (int i = 0; i < storage.size() && i < 36; i++) {
            ItemStack item = storage.get(i);
            if (item == null) continue;
            stacks++;
            if (isEmpty(inv.getItem(i))) {
                inv.setItem(i, item);
            } else {
                leftovers.add(item);
            }
        }

        ItemStack[] worn = inv.getArmorContents(); // 0 boots, 1 leggings, 2 chestplate, 3 helmet
        for (int i = 0; i < armor.size() && i < worn.length; i++) {
            ItemStack item = armor.get(i);
            if (item == null) continue;
            stacks++;
            if (isEmpty(worn[i])) {
                worn[i] = item;
            } else {
                leftovers.add(item);
            }
        }
        inv.setArmorContents(worn);

        if (!extra.isEmpty() && extra.get(0) != null) {
            stacks++;
            if (isEmpty(inv.getItemInOffHand())) {
                inv.setItemInOffHand(extra.get(0));
            } else {
                leftovers.add(extra.get(0));
            }
        }

        int dropped = 0;
        Map<Integer, ItemStack> overflow = inv.addItem(leftovers.toArray(new ItemStack[0]));
        for (ItemStack item : overflow.values()) {
            target.getWorld().dropItemNaturally(target.getLocation(), item);
            dropped++;
        }
        target.updateInventory();

        String when = timeFormat.format(Instant.ofEpochMilli(yaml.getLong("time")));
        String where = yaml.getString("world", "?") + " " + yaml.getInt("x") + ", " + yaml.getInt("y") + ", " + yaml.getInt("z");
        if (!file.delete()) {
            plugin.getLogger().warning("Could not delete " + file.getName() + " after restoring it.");
        }
        return new Restored(stacks, dropped, when, where);
    }

    // ---- helpers ----------------------------------------------------------

    private static boolean isEmpty(ItemStack item) {
        return item == null || item.getType().isAir();
    }

    private static List<ItemStack> copy(ItemStack[] source) {
        List<ItemStack> list = new ArrayList<>();
        if (source == null) return list;
        for (ItemStack item : Arrays.asList(source)) {
            list.add(isEmpty(item) ? null : item.clone());
        }
        return list;
    }

    private static boolean allEmpty(List<ItemStack> list) {
        for (ItemStack item : list) {
            if (item != null) return false;
        }
        return true;
    }

    private static List<ItemStack> items(List<?> raw) {
        List<ItemStack> list = new ArrayList<>();
        if (raw == null) return list;
        for (Object o : raw) {
            list.add(o instanceof ItemStack stack ? stack : null);
        }
        return list;
    }
}
