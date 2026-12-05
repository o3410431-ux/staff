package com.staffmode;

import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/** Tracks who is in staff mode and who is vanished, and does the vanish / random teleport work. */
final class StaffManager {

    private final StaffModePlugin plugin;
    private final Set<UUID> staff = new HashSet<>();
    private final Set<UUID> vanished = new HashSet<>();
    private final Map<UUID, GameMode> previousMode = new HashMap<>();
    private final Map<UUID, UUID> lastRtpTarget = new HashMap<>();

    // Remembers the game mode of vanished players so a crash / restart can't leave them stuck in spectator.
    private final File stateFile;
    private final YamlConfiguration state;

    private final StaffRoster roster;

    StaffManager(StaffModePlugin plugin, StaffRoster roster) {
        this.plugin = plugin;
        this.roster = roster;
        this.stateFile = new File(plugin.getDataFolder(), "state.yml");
        this.state = YamlConfiguration.loadConfiguration(stateFile);
    }

    // ---- queries ----------------------------------------------------------

    boolean isStaff(Player player) {
        return staff.contains(player.getUniqueId());
    }

    boolean isVanished(Player player) {
        return vanished.contains(player.getUniqueId());
    }

    boolean canSeeVanished(Player viewer) {
        return roster.isOwner(viewer) || roster.isMod(viewer.getName()) || viewer.hasPermission("staffmode.seevanished");
    }

    // ---- staff mode -------------------------------------------------------

    void enterStaffMode(Player player) {
        staff.add(player.getUniqueId());
    }

    void exitStaffMode(Player player, boolean silent) {
        UUID id = player.getUniqueId();
        if (!staff.remove(id)) {
            return;
        }
        disableVanish(player, silent);
        lastRtpTarget.remove(id);
    }

    /** Called when the plugin is disabled so nobody stays vanished. */
    void exitAll() {
        for (UUID id : new ArrayList<>(staff)) {
            Player player = Bukkit.getPlayer(id);
            if (player != null) {
                exitStaffMode(player, true);
            } else {
                staff.remove(id);
            }
        }
    }

    // ---- vanish -----------------------------------------------------------

    /** Returns true if the player is now vanished. */
    boolean toggleVanish(Player player) {
        if (vanished.contains(player.getUniqueId())) {
            disableVanish(player, false);
            return false;
        }
        enableVanish(player);
        return true;
    }

    private void enableVanish(Player player) {
        UUID id = player.getUniqueId();
        if (!vanished.add(id)) {
            return;
        }

        GameMode current = player.getGameMode();
        GameMode previous = current == GameMode.SPECTATOR ? GameMode.SURVIVAL : current;
        previousMode.put(id, previous);
        state.set(id.toString(), previous.name());
        saveState();

        if (plugin.getConfig().getBoolean("vanish.noclip", true)) {
            // Spectator mode = invisible and can fly through blocks.
            player.setGameMode(GameMode.SPECTATOR);
        } else {
            player.addPotionEffect(new PotionEffect(PotionEffectType.INVISIBILITY, Integer.MAX_VALUE, 0, false, false, false));
            player.setAllowFlight(true);
            player.setCollidable(false);
        }

        for (Player other : Bukkit.getOnlinePlayers()) {
            if (!other.equals(player) && !canSeeVanished(other)) {
                other.hidePlayer(plugin, player);
            }
        }
        fakeMessage(player, "vanish.fake-quit-message", "&e%player% left the game");
    }

    private void disableVanish(Player player, boolean silent) {
        UUID id = player.getUniqueId();
        if (!vanished.remove(id)) {
            return;
        }
        GameMode previous = previousMode.remove(id);
        if (previous == null) {
            previous = GameMode.SURVIVAL;
        }

        clearVanishEffects(player);
        restoreMode(player, previous);

        for (Player other : Bukkit.getOnlinePlayers()) {
            if (!other.equals(player)) {
                other.showPlayer(plugin, player);
            }
        }
        if (!silent) {
            fakeMessage(player, "vanish.fake-join-message", "&e%player% joined the game");
        }

        state.set(id.toString(), null);
        saveState();
    }

    private void clearVanishEffects(Player player) {
        player.removePotionEffect(PotionEffectType.INVISIBILITY);
        player.setCollidable(true);
    }

    /** Puts the player back in their old game mode, first moving them out of any blocks they are inside. */
    private void restoreMode(Player player, GameMode mode) {
        Location here = player.getLocation();
        Location safe = safeLocation(here);
        if (safe != here) {
            player.teleport(safe);
        }
        player.setGameMode(mode);
        player.setAllowFlight(mode == GameMode.CREATIVE || mode == GameMode.SPECTATOR);
        player.setFallDistance(0f);
        if (player.getLocation().getBlock().getRelative(BlockFace.DOWN).getType().isAir()) {
            // They were floating in the air - avoid fall damage from un-vanishing
            player.addPotionEffect(new PotionEffect(PotionEffectType.SLOW_FALLING, 20 * 8, 0, false, false, false));
        }
    }

    private void fakeMessage(Player subject, String configKey, String fallback) {
        if (!plugin.getConfig().getBoolean("vanish.fake-join-quit-messages", true)) {
            return;
        }
        String text = Util.color(plugin.getConfig().getString(configKey, fallback).replace("%player%", subject.getName()));
        for (Player other : Bukkit.getOnlinePlayers()) {
            if (!other.equals(subject) && !canSeeVanished(other)) {
                other.sendMessage(text);
            }
        }
    }

    // ---- joining players --------------------------------------------------

    /** A player who joins must not see vanished players (unless they are allowed to). */
    void applyHidingTo(Player joiner) {
        if (canSeeVanished(joiner)) {
            return;
        }
        for (UUID id : vanished) {
            Player hidden = Bukkit.getPlayer(id);
            if (hidden != null && !hidden.equals(joiner)) {
                joiner.hidePlayer(plugin, hidden);
            }
        }
    }

    /** If the server stopped while someone was vanished, put them back to normal when they rejoin. */
    void restoreAfterCrash(Player player) {
        String key = player.getUniqueId().toString();
        String saved = state.getString(key);
        if (saved == null || vanished.contains(player.getUniqueId())) {
            return;
        }
        GameMode mode;
        try {
            mode = GameMode.valueOf(saved);
        } catch (IllegalArgumentException ex) {
            mode = GameMode.SURVIVAL;
        }
        clearVanishEffects(player);
        restoreMode(player, mode);
        state.set(key, null);
        saveState();
        player.sendMessage(Util.color(plugin.getConfig().getString("prefix", "")
                + "&7You were still vanished when the server stopped, so you were restored to normal."));
    }

    // ---- random teleport --------------------------------------------------

    /** Teleports the vanished player to a random eligible player. Returns that player, or null if there is nobody. */
    Player randomTeleport(Player player) {
        boolean includeStaff = plugin.getConfig().getBoolean("rtp.include-staff-in-staff-mode", false);
        List<Player> candidates = new ArrayList<>();
        for (Player other : Bukkit.getOnlinePlayers()) {
            if (other.equals(player)) continue;
            if (vanished.contains(other.getUniqueId())) continue;
            if (!includeStaff && staff.contains(other.getUniqueId())) continue;
            candidates.add(other);
        }
        if (candidates.isEmpty()) {
            return null;
        }

        UUID last = lastRtpTarget.get(player.getUniqueId());
        if (candidates.size() > 1 && last != null) {
            candidates.removeIf(other -> other.getUniqueId().equals(last)); // don't pick the same player twice in a row
        }

        Player target = candidates.get(ThreadLocalRandom.current().nextInt(candidates.size()));
        lastRtpTarget.put(player.getUniqueId(), target.getUniqueId());
        player.teleport(target.getLocation(), PlayerTeleportEvent.TeleportCause.PLUGIN);
        return target;
    }

    // ---- action bar -------------------------------------------------------

    void tickActionBars() {
        for (UUID id : staff) {
            Player player = Bukkit.getPlayer(id);
            if (player == null) continue;
            String text = Util.color(vanished.contains(id)
                    ? "&b&lSTAFF MODE &8| &aVanished"
                    : "&b&lSTAFF MODE &8| &7Visible");
            player.spigot().sendMessage(ChatMessageType.ACTION_BAR, TextComponent.fromLegacyText(text));
        }
    }

    // ---- helpers ----------------------------------------------------------

    /** Returns the same Location object if it is already fine, otherwise the nearest open spot above it. */
    private Location safeLocation(Location loc) {
        World world = loc.getWorld();
        if (world == null) {
            return loc;
        }
        int x = loc.getBlockX();
        int z = loc.getBlockZ();
        int startY = Math.max(loc.getBlockY(), world.getMinHeight());
        int maxY = world.getMaxHeight() - 2;
        for (int y = startY; y <= maxY; y++) {
            if (isOpen(world.getBlockAt(x, y, z)) && isOpen(world.getBlockAt(x, y + 1, z))) {
                if (y == loc.getBlockY()) {
                    return loc;
                }
                return new Location(world, x + 0.5, y, z + 0.5, loc.getYaw(), loc.getPitch());
            }
        }
        return loc;
    }

    private boolean isOpen(Block block) {
        Material type = block.getType();
        return block.isPassable() && type != Material.LAVA && type != Material.FIRE;
    }

    private void saveState() {
        try {
            state.save(stateFile);
        } catch (IOException ex) {
            plugin.getLogger().warning("Could not save state.yml: " + ex.getMessage());
        }
    }
}
