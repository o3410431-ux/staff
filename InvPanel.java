package com.staffmode;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * /sinv: a read-only chest view of an online player's inventory and armor.
 * Rows 1-3 = main inventory, row 4 = hotbar, bottom row = armor, offhand, player info and a refresh button.
 */
final class InvPanel implements Listener {

    private static final int SLOT_HELMET = 45;
    private static final int SLOT_CHEST = 46;
    private static final int SLOT_LEGS = 47;
    private static final int SLOT_BOOTS = 48;
    private static final int SLOT_OFFHAND = 50;
    private static final int SLOT_INFO = 52;
    private static final int SLOT_REFRESH = 53;

    private static final class InvHolder implements InventoryHolder {
        UUID target;
        Inventory inventory;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private final StaffModePlugin plugin;
    private final StaffManager staff;

    InvPanel(StaffModePlugin plugin, StaffManager staff) {
        this.plugin = plugin;
        this.staff = staff;
    }

    void open(Player viewer, Player target) {
        InvHolder holder = new InvHolder();
        holder.target = target.getUniqueId();
        String title = "Inventory: " + target.getName();
        holder.inventory = Bukkit.createInventory(holder, 54, title.length() > 32 ? title.substring(0, 32) : title);
        render(holder, target);
        viewer.openInventory(holder.inventory);
    }

    private void render(InvHolder holder, Player target) {
        Inventory inv = holder.inventory;
        inv.clear();
        PlayerInventory source = target.getInventory();

        ItemStack[] storage = source.getStorageContents(); // 0-8 hotbar, 9-35 main
        for (int i = 9; i < 36; i++) {
            inv.setItem(i - 9, copy(storage[i]));
        }
        for (int i = 0; i < 9; i++) {
            inv.setItem(27 + i, copy(storage[i]));
        }

        ItemStack divider = button(Material.GRAY_STAINED_GLASS_PANE, " ");
        for (int slot = 36; slot < 45; slot++) {
            inv.setItem(slot, divider);
        }
        inv.setItem(49, divider);
        inv.setItem(51, divider);

        inv.setItem(SLOT_HELMET, orEmpty(source.getHelmet(), "helmet"));
        inv.setItem(SLOT_CHEST, orEmpty(source.getChestplate(), "chestplate"));
        inv.setItem(SLOT_LEGS, orEmpty(source.getLeggings(), "leggings"));
        inv.setItem(SLOT_BOOTS, orEmpty(source.getBoots(), "boots"));
        inv.setItem(SLOT_OFFHAND, orEmpty(source.getItemInOffHand(), "offhand item"));

        ItemStack head = new ItemStack(Material.PLAYER_HEAD);
        ItemMeta meta = head.getItemMeta();
        if (meta instanceof SkullMeta skull) {
            skull.setOwningPlayer(target);
            skull.setDisplayName(ChatColor.WHITE + target.getName());
            List<String> lore = new ArrayList<>();
            lore.add(ChatColor.GRAY + "Health: " + ChatColor.WHITE + Math.round(target.getHealth()) + "/20");
            lore.add(ChatColor.GRAY + "Food: " + ChatColor.WHITE + target.getFoodLevel() + "/20");
            lore.add(ChatColor.GRAY + "Level: " + ChatColor.WHITE + target.getLevel());
            lore.add(ChatColor.GRAY + "Mode: " + ChatColor.WHITE + target.getGameMode().name().toLowerCase());
            lore.add(ChatColor.GRAY + "World: " + ChatColor.WHITE + target.getWorld().getName());
            skull.setLore(lore);
            head.setItemMeta(skull);
        }
        inv.setItem(SLOT_INFO, head);
        inv.setItem(SLOT_REFRESH, button(Material.CLOCK, "&aRefresh", "&7Click to update this view.", "&7You can look, not take."));
    }

    // ---- clicks: everything is cancelled, this view is read-only ----------

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof InvHolder holder)) {
            return;
        }
        event.setCancelled(true); // also blocks shift-click / hotkeys from the player's own inventory
        if (!(event.getWhoClicked() instanceof Player viewer)) {
            return;
        }
        if (!staff.isStaff(viewer)) {
            viewer.closeInventory();
            return;
        }
        if (event.getRawSlot() == SLOT_REFRESH) {
            Player target = Bukkit.getPlayer(holder.target);
            if (target == null) {
                viewer.closeInventory();
                viewer.sendMessage(Util.color("&cThat player went offline."));
            } else {
                render(holder, target);
            }
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof InvHolder) {
            event.setCancelled(true);
        }
    }

    // ---- helpers ----------------------------------------------------------

    private static ItemStack copy(ItemStack item) {
        return item == null || item.getType().isAir() ? null : item.clone();
    }

    private static ItemStack orEmpty(ItemStack item, String what) {
        if (item == null || item.getType().isAir()) {
            return button(Material.LIGHT_GRAY_STAINED_GLASS_PANE, "&7No " + what);
        }
        return item.clone();
    }

    private static ItemStack button(Material material, String name, String... lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(Util.color(name));
            if (lore.length > 0) {
                List<String> colored = new ArrayList<>();
                for (String line : lore) {
                    colored.add(Util.color(line));
                }
                meta.setLore(colored);
            }
            item.setItemMeta(meta);
        }
        return item;
    }
}
