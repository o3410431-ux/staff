package com.staffmode;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The /slog chest GUI: a main menu (search a player, all punishments, command log, online players),
 * and paged log views.
 */
final class LogPanel implements Listener {

    private static final int PER_PAGE = 45;
    private static final int MAX_LORE_LINE = 38;
    private static final int MAX_LORE_LINES = 6;

    // menu slots
    private static final int SLOT_SEARCH = 11;
    private static final int SLOT_PUNISHMENTS = 13;
    private static final int SLOT_COMMANDS = 15;
    private static final int SLOT_ONLINE_LABEL = 22;
    private static final int FIRST_HEAD_SLOT = 27;

    // log view control slots (bottom row)
    private static final int SLOT_PREV = 45;
    private static final int SLOT_MENU = 47;
    private static final int SLOT_INFO = 49;
    private static final int SLOT_FILTER = 51;
    private static final int SLOT_NEXT = 53;

    private enum Kind { MENU, PLAYER, PUNISHMENTS, COMMANDS }

    private enum Filter {
        ALL("Everything"), PUNISHMENTS("Punishments only"), COMMANDS("Commands only");

        final String label;

        Filter(String label) {
            this.label = label;
        }

        Filter next() {
            return values()[(ordinal() + 1) % values().length];
        }
    }

    private static final class PanelHolder implements InventoryHolder {
        UUID viewerId;
        Kind kind = Kind.MENU;
        String player;
        Filter filter = Filter.ALL;
        int page = 0;
        List<LogManager.Entry> all = new ArrayList<>();   // newest first
        List<LogManager.Entry> shown = new ArrayList<>(); // after the filter
        final Map<Integer, String> headSlots = new HashMap<>();
        Inventory inventory;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private final StaffModePlugin plugin;
    private final StaffManager staff;
    private final LogManager logs;
    private final DateTimeFormatter timeFormat;
    private final Set<UUID> searching = ConcurrentHashMap.newKeySet();

    LogPanel(StaffModePlugin plugin, StaffManager staff, LogManager logs) {
        this.plugin = plugin;
        this.staff = staff;
        this.logs = logs;

        ZoneId zone;
        try {
            zone = ZoneId.of(plugin.getConfig().getString("log-timezone", "UTC"));
        } catch (DateTimeException ex) {
            plugin.getLogger().warning("Invalid log-timezone in config.yml, using UTC.");
            zone = ZoneId.of("UTC");
        }
        this.timeFormat = DateTimeFormatter.ofPattern("dd MMM HH:mm", Locale.ENGLISH).withZone(zone);
    }

    // ---- opening views ----------------------------------------------------

    void openMenu(Player viewer) {
        PanelHolder holder = new PanelHolder();
        holder.viewerId = viewer.getUniqueId();
        holder.kind = Kind.MENU;
        show(viewer, holder);
    }

    /** All punishments involving the player plus every command they ran. */
    void openPlayer(Player viewer, String name) {
        logs.readPunishments()
                .thenCombine(logs.readCommands(), (punishments, commands) -> {
                    List<LogManager.Entry> merged = new ArrayList<>();
                    for (LogManager.Entry entry : punishments) {
                        if (entry.target().equalsIgnoreCase(name) || entry.actor().equalsIgnoreCase(name)) {
                            merged.add(entry);
                        }
                    }
                    for (LogManager.Entry entry : commands) {
                        if (entry.actor().equalsIgnoreCase(name)) {
                            merged.add(entry);
                        }
                    }
                    merged.sort((a, b) -> Long.compare(b.time(), a.time()));
                    return merged;
                })
                .thenAccept(merged -> sync(viewer, () -> {
                    PanelHolder holder = new PanelHolder();
                    holder.viewerId = viewer.getUniqueId();
                    holder.kind = Kind.PLAYER;
                    holder.player = name;
                    holder.all = merged;
                    show(viewer, holder);
                }))
                .exceptionally(ex -> {
                    plugin.getLogger().warning("Could not read the logs: " + ex);
                    return null;
                });
    }

    private void openPunishments(Player viewer) {
        logs.readPunishments()
                .thenAccept(list -> sync(viewer, () -> {
                    PanelHolder holder = new PanelHolder();
                    holder.viewerId = viewer.getUniqueId();
                    holder.kind = Kind.PUNISHMENTS;
                    holder.all = newestFirst(list);
                    show(viewer, holder);
                }))
                .exceptionally(ex -> {
                    plugin.getLogger().warning("Could not read the punishment log: " + ex);
                    return null;
                });
    }

    private void openCommands(Player viewer) {
        logs.readCommands()
                .thenAccept(list -> sync(viewer, () -> {
                    PanelHolder holder = new PanelHolder();
                    holder.viewerId = viewer.getUniqueId();
                    holder.kind = Kind.COMMANDS;
                    holder.all = newestFirst(list);
                    show(viewer, holder);
                }))
                .exceptionally(ex -> {
                    plugin.getLogger().warning("Could not read the command log: " + ex);
                    return null;
                });
    }

    private static List<LogManager.Entry> newestFirst(List<LogManager.Entry> list) {
        List<LogManager.Entry> copy = new ArrayList<>(list);
        Collections.reverse(copy);
        return copy;
    }

    private void show(Player viewer, PanelHolder holder) {
        applyFilter(holder);
        String title = switch (holder.kind) {
            case MENU -> "Staff Logs";
            case PLAYER -> "Logs: " + holder.player;
            case PUNISHMENTS -> "Punishment Log";
            case COMMANDS -> "Command Log";
        };
        if (title.length() > 32) {
            title = title.substring(0, 32);
        }
        holder.inventory = Bukkit.createInventory(holder, 54, title);
        render(holder);
        viewer.openInventory(holder.inventory);
    }

    /** Runs on the main thread, and only if the player is still online and still in staff mode. */
    private void sync(Player viewer, Runnable task) {
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (viewer.isOnline() && staff.isStaff(viewer)) {
                task.run();
            }
        });
    }

    // ---- rendering --------------------------------------------------------

    private void applyFilter(PanelHolder holder) {
        List<LogManager.Entry> out = new ArrayList<>();
        for (LogManager.Entry entry : holder.all) {
            boolean command = entry.type().equals("CMD");
            if (holder.filter == Filter.PUNISHMENTS && command) continue;
            if (holder.filter == Filter.COMMANDS && !command) continue;
            out.add(entry);
        }
        holder.shown = out;
        holder.page = Math.min(holder.page, pages(holder) - 1);
    }

    private int pages(PanelHolder holder) {
        return Math.max(1, (holder.shown.size() + PER_PAGE - 1) / PER_PAGE);
    }

    private void render(PanelHolder holder) {
        holder.inventory.clear();
        if (holder.kind == Kind.MENU) {
            renderMenu(holder);
            return;
        }
        int from = holder.page * PER_PAGE;
        int to = Math.min(holder.shown.size(), from + PER_PAGE);
        for (int i = from; i < to; i++) {
            holder.inventory.setItem(i - from, entryItem(holder.shown.get(i)));
        }
        if (holder.shown.isEmpty()) {
            holder.inventory.setItem(22, button(Material.PAPER, "&7Nothing logged here yet"));
        }
        renderControls(holder);
    }

    private void renderMenu(PanelHolder holder) {
        Inventory inv = holder.inventory;
        inv.setItem(SLOT_SEARCH, button(Material.NAME_TAG, "&bSearch a player",
                "&7Click, then type a username in chat", "&7to see their full logs."));
        inv.setItem(SLOT_PUNISHMENTS, button(Material.WRITABLE_BOOK, "&eAll punishments",
                "&7Warnings, kicks and bans", "&7from every player."));
        inv.setItem(SLOT_COMMANDS, button(Material.COMMAND_BLOCK, "&dCommand log",
                "&7Every command that was run."));
        inv.setItem(SLOT_ONLINE_LABEL, button(Material.OAK_SIGN, "&7Online players - click a head"));

        Player viewer = Bukkit.getPlayer(holder.viewerId);
        if (viewer == null) {
            return;
        }
        int slot = FIRST_HEAD_SLOT;
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (slot >= 54) break;
            if (!viewer.canSee(online)) continue; // don't show vanished staff
            ItemStack head = new ItemStack(Material.PLAYER_HEAD);
            ItemMeta meta = head.getItemMeta();
            if (meta instanceof SkullMeta skull) {
                skull.setOwningPlayer(online);
                skull.setDisplayName(ChatColor.WHITE + online.getName());
                skull.setLore(List.of(ChatColor.GRAY + "Click to view their logs"));
                head.setItemMeta(skull);
            }
            inv.setItem(slot, head);
            holder.headSlots.put(slot, online.getName());
            slot++;
        }
    }

    private void renderControls(PanelHolder holder) {
        Inventory inv = holder.inventory;
        ItemStack filler = button(Material.GRAY_STAINED_GLASS_PANE, " ");
        for (int slot = 45; slot < 54; slot++) {
            inv.setItem(slot, filler);
        }
        int pages = pages(holder);
        if (holder.page > 0) {
            inv.setItem(SLOT_PREV, button(Material.ARROW, "&ePrevious page"));
        }
        if (holder.page < pages - 1) {
            inv.setItem(SLOT_NEXT, button(Material.ARROW, "&eNext page"));
        }
        inv.setItem(SLOT_MENU, button(Material.OAK_DOOR, "&bBack to menu"));

        List<String> info = new ArrayList<>();
        info.add("&7" + holder.shown.size() + " entries shown");
        if (holder.kind == Kind.PLAYER) {
            int warns = 0;
            int kicks = 0;
            int bans = 0;
            int commands = 0;
            int revoked = 0;
            for (LogManager.Entry entry : holder.all) {
                if (entry.type().equals("CMD")) {
                    commands++;
                } else if (entry.target().equalsIgnoreCase(holder.player)) {
                    switch (entry.type()) {
                        case "WARN" -> warns++;
                        case "KICK" -> kicks++;
                        case "BAN", "BANIP" -> bans++;
                        case "REVOKE" -> {
                            revoked++;
                            if (entry.detail().startsWith("Warning")) warns--;
                        }
                        default -> {
                        }
                    }
                }
            }
            info.add("&eWarnings: &f" + Math.max(0, warns));
            info.add("&6Kicks: &f" + kicks);
            info.add("&cBans: &f" + bans);
            info.add("&aRevoked: &f" + revoked);
            info.add("&dCommands run: &f" + commands);
        }
        inv.setItem(SLOT_INFO, button(Material.BOOK, "&fPage " + (holder.page + 1) + "/" + pages,
                info.toArray(new String[0])));

        if (holder.kind == Kind.PLAYER) {
            inv.setItem(SLOT_FILTER, button(Material.HOPPER, "&aShowing: &f" + holder.filter.label,
                    "&7Click to switch filter"));
        }
    }

    private ItemStack entryItem(LogManager.Entry entry) {
        boolean command = entry.type().equals("CMD");
        ItemStack item = new ItemStack(command ? Material.PAPER : iconFor(entry.type()));
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return item;
        }
        List<String> lore = new ArrayList<>();
        if (command) {
            meta.setDisplayName(ChatColor.GRAY + "[" + time(entry.time()) + "] " + ChatColor.WHITE + entry.actor());
            lore.add(ChatColor.DARK_GRAY + "Ran command:");
            wrap(lore, entry.detail(), ChatColor.GRAY);
        } else {
            meta.setDisplayName(colorFor(entry.type()) + entry.type()
                    + ChatColor.GRAY + "  [" + time(entry.time()) + "]");
            lore.add(ChatColor.GRAY + "Player: " + ChatColor.WHITE + entry.target());
            lore.add(ChatColor.GRAY + "By: " + ChatColor.WHITE + entry.actor());
            if (!entry.detail().isEmpty()) {
                lore.add(ChatColor.GRAY + "Reason:");
                wrap(lore, entry.detail(), ChatColor.WHITE);
            }
        }
        meta.setLore(lore);
        item.setItemMeta(meta);
        return item;
    }

    private static Material iconFor(String type) {
        return switch (type) {
            case "WARN" -> Material.OAK_SIGN;
            case "KICK" -> Material.LEATHER_BOOTS;
            case "BAN", "BANIP" -> Material.BARRIER;
            case "UNBAN", "UNBANIP" -> Material.EMERALD;
            case "REVOKE" -> Material.MILK_BUCKET;
            case "INVREDO" -> Material.CHEST;
            default -> Material.BOOK;
        };
    }

    private static ChatColor colorFor(String type) {
        return switch (type) {
            case "WARN" -> ChatColor.YELLOW;
            case "KICK" -> ChatColor.GOLD;
            case "BAN", "BANIP" -> ChatColor.RED;
            case "REVOKE", "INVREDO" -> ChatColor.AQUA;
            default -> ChatColor.GREEN;
        };
    }

    private static void wrap(List<String> lore, String text, ChatColor color) {
        if (text == null || text.isEmpty()) {
            return;
        }
        List<String> wrapped = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String raw : text.split(" ")) {
            String word = raw;
            while (word.length() > MAX_LORE_LINE) {
                if (line.length() > 0) {
                    wrapped.add(line.toString());
                    line.setLength(0);
                }
                wrapped.add(word.substring(0, MAX_LORE_LINE));
                word = word.substring(MAX_LORE_LINE);
            }
            if (line.length() > 0 && line.length() + 1 + word.length() > MAX_LORE_LINE) {
                wrapped.add(line.toString());
                line.setLength(0);
            }
            if (line.length() > 0) {
                line.append(' ');
            }
            line.append(word);
        }
        if (line.length() > 0) {
            wrapped.add(line.toString());
        }
        int count = Math.min(wrapped.size(), MAX_LORE_LINES);
        for (int i = 0; i < count; i++) {
            lore.add(color + wrapped.get(i));
        }
        if (wrapped.size() > MAX_LORE_LINES) {
            lore.add(ChatColor.DARK_GRAY + "...");
        }
    }

    private String time(long millis) {
        return timeFormat.format(Instant.ofEpochMilli(millis));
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

    // ---- clicks -----------------------------------------------------------

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        Inventory top = event.getInventory();
        if (!(top.getHolder() instanceof PanelHolder holder)) {
            return;
        }
        event.setCancelled(true); // nothing can be taken out of, or put into, the panel
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!staff.isStaff(player)) {
            player.closeInventory();
            return;
        }
        if (event.getClickedInventory() != top) {
            return;
        }
        handleClick(player, holder, event.getSlot());
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof PanelHolder) {
            event.setCancelled(true);
        }
    }

    private void handleClick(Player player, PanelHolder holder, int slot) {
        if (holder.kind == Kind.MENU) {
            switch (slot) {
                case SLOT_SEARCH -> beginSearch(player);
                case SLOT_PUNISHMENTS -> openPunishments(player);
                case SLOT_COMMANDS -> openCommands(player);
                default -> {
                    String name = holder.headSlots.get(slot);
                    if (name != null) {
                        openPlayer(player, name);
                    }
                }
            }
            return;
        }

        switch (slot) {
            case SLOT_PREV -> {
                if (holder.page > 0) {
                    holder.page--;
                    render(holder);
                }
            }
            case SLOT_NEXT -> {
                if (holder.page < pages(holder) - 1) {
                    holder.page++;
                    render(holder);
                }
            }
            case SLOT_MENU -> openMenu(player);
            case SLOT_FILTER -> {
                if (holder.kind == Kind.PLAYER) {
                    holder.filter = holder.filter.next();
                    holder.page = 0;
                    applyFilter(holder);
                    render(holder);
                }
            }
            default -> {
            }
        }
    }

    // ---- searching by typing a username -----------------------------------

    private void beginSearch(Player player) {
        searching.add(player.getUniqueId());
        player.closeInventory();
        player.sendMessage(Util.color(plugin.getConfig().getString("prefix", "")
                + "&bType the player's username in chat. &7(Type &fcancel &7to go back.)"));
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncPlayerChatEvent event) {
        Player player = event.getPlayer();
        if (!searching.remove(player.getUniqueId())) {
            return;
        }
        event.setCancelled(true); // this message is a search, not chat
        String text = event.getMessage().trim();
        sync(player, () -> {
            if (text.equalsIgnoreCase("cancel")) {
                openMenu(player);
            } else if (!Util.PLAYER_NAME.matcher(text).matches()) {
                player.sendMessage(Util.color(plugin.getConfig().getString("prefix", "")
                        + "&cThat isn't a valid player name."));
                openMenu(player);
            } else {
                openPlayer(player, text);
            }
        });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        searching.remove(event.getPlayer().getUniqueId());
    }
}
