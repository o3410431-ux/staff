package com.staffmode;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Writes the punishment log and the command log to plain text files
 * (plugins/StaffMode/logs/). One line per entry: time|type|actor|target|detail
 */
final class LogManager {

    record Entry(long time, String type, String actor, String target, String detail) {
    }

    record PendingKick(String actor, String reason) {
    }

    private final StaffModePlugin plugin;
    private final Path punishmentFile;
    private final Path commandFile;
    private final ExecutorService io = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "StaffMode-IO");
        thread.setDaemon(true);
        return thread;
    });

    // Lets the kick listener know who kicked someone (and avoids double-logging bans).
    private final Map<UUID, PendingKick> pendingKicks = new ConcurrentHashMap<>();
    private final Set<UUID> suppressedKicks = ConcurrentHashMap.newKeySet();

    LogManager(StaffModePlugin plugin) {
        this.plugin = plugin;
        Path dir = plugin.getDataFolder().toPath().resolve("logs");
        try {
            Files.createDirectories(dir);
        } catch (IOException ex) {
            plugin.getLogger().warning("Could not create the logs folder: " + ex.getMessage());
        }
        this.punishmentFile = dir.resolve("punishments.log");
        this.commandFile = dir.resolve("commands.log");

        int maxLines = plugin.getConfig().getInt("logs.max-lines", 20000);
        if (maxLines > 0) {
            io.execute(() -> {
                trim(punishmentFile, maxLines);
                trim(commandFile, maxLines);
            });
        }
    }

    // ---- writing ----------------------------------------------------------

    void logPunishment(String type, String actor, String target, String detail) {
        append(punishmentFile, new Entry(System.currentTimeMillis(), type, actor, target, detail));
    }

    void logCommand(String actor, String command) {
        append(commandFile, new Entry(System.currentTimeMillis(), "CMD", actor, "-", command));
    }

    private void append(Path file, Entry entry) {
        String line = entry.time() + "|" + clean(entry.type()) + "|" + clean(entry.actor()) + "|"
                + clean(entry.target()) + "|" + clean(entry.detail()) + "\n";
        Runnable write = () -> {
            try {
                Files.writeString(file, line, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException ex) {
                plugin.getLogger().warning("Could not write to " + file.getFileName() + ": " + ex.getMessage());
            }
        };
        try {
            io.execute(write);
        } catch (RejectedExecutionException ex) {
            write.run(); // already shutting down, write directly
        }
    }

    private static String clean(String value) {
        if (value == null) return "";
        return value.replace('|', '/').replace('\n', ' ').replace('\r', ' ');
    }

    // ---- reading ----------------------------------------------------------

    CompletableFuture<List<Entry>> readPunishments() {
        return CompletableFuture.supplyAsync(() -> read(punishmentFile), io);
    }

    CompletableFuture<List<Entry>> readCommands() {
        return CompletableFuture.supplyAsync(() -> read(commandFile), io);
    }

    private List<Entry> read(Path file) {
        List<Entry> entries = new ArrayList<>();
        if (!Files.exists(file)) {
            return entries;
        }
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                Entry entry = parse(line);
                if (entry != null) {
                    entries.add(entry);
                }
            }
        } catch (IOException ex) {
            plugin.getLogger().warning("Could not read " + file.getFileName() + ": " + ex.getMessage());
        }
        return entries;
    }

    private static Entry parse(String line) {
        String[] parts = line.split("\\|", 5);
        if (parts.length < 5) return null;
        try {
            return new Entry(Long.parseLong(parts[0]), parts[1], parts[2], parts[3], parts[4]);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private void trim(Path file, int maxLines) {
        try {
            if (!Files.exists(file)) return;
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            if (lines.size() <= maxLines) return;
            Files.write(file, lines.subList(lines.size() - maxLines, lines.size()), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            plugin.getLogger().warning("Could not trim " + file.getFileName() + ": " + ex.getMessage());
        }
    }

    // ---- kick bookkeeping -------------------------------------------------

    void expectKick(UUID id, String actor, String reason) {
        pendingKicks.put(id, new PendingKick(actor, reason));
        plugin.getServer().getScheduler().runTask(plugin, () -> pendingKicks.remove(id));
    }

    PendingKick takeKick(UUID id) {
        return pendingKicks.remove(id);
    }

    /** Used for bans: the kick that comes with a ban must not be logged as a separate KICK. */
    void suppressKick(UUID id) {
        suppressedKicks.add(id);
        plugin.getServer().getScheduler().runTask(plugin, () -> suppressedKicks.remove(id));
    }

    boolean isKickSuppressed(UUID id) {
        return suppressedKicks.contains(id);
    }

    // ---- shutdown ---------------------------------------------------------

    void shutdown() {
        io.shutdown();
        try {
            io.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
