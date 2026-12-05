package com.staffmode;

import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.api.chat.hover.content.Text;
import org.bukkit.BanList;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * The /slog panel: a clickable chat panel (title bar, buttons, pages) instead of a chest inventory.
 * Every button runs "/slog @something ...". Those internal commands are not written to the command log.
 */
final class LogPanel {

    private static final net.md_5.bungee.api.chat.BaseComponent[] NONE = new BaseComponent[0];
    private static final net.md_5.bungee.api.ChatColor WHITE = net.md_5.bungee.api.ChatColor.WHITE;
    private static final net.md_5.bungee.api.ChatColor GRAY = net.md_5.bungee.api.ChatColor.GRAY;

    private static final int SIDE = 14;   // width of each side of the title bar
    private static final int FOOT = 52;   // width of the bottom bar
    private static final int CLEAR_LINES = 20;

    private static final Map<String, String> DEFAULT_COLORS = Map.of(
            "WARN", "&e", "KICK", "&6", "BAN", "&c", "BANIP", "&c",
            "UNBAN", "&a", "UNBANIP", "&a", "REVOKE", "&b", "INVREDO", "&b");

    private enum Kind { MENU, PLAYER, PUNISHMENTS, COMMANDS }

    private enum Filter {
        ALL("Everything"), PUNISHMENTS("Punishments"), COMMANDS("Commands");

        final String label;

        Filter(String label) {
            this.label = label;
        }

        static Filter of(String name) {
            try {
                return valueOf(name.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                return ALL;
            }
        }
    }

    /** What the player is looking at. Encoded as one token (no spaces) so it can ride along in a click command. */
    private record View(Kind kind, String player, int page, Filter filter) {

        static View menu() {
            return new View(Kind.MENU, null, 0, Filter.ALL);
        }

        View withPage(int newPage) {
            return new View(kind, player, Math.max(0, newPage), filter);
        }

        View withFilter(Filter newFilter) {
            return new View(kind, player, 0, newFilter);
        }

        String spec() {
            return switch (kind) {
                case MENU -> "M";
                case PLAYER -> "P:" + player + ":" + page + ":" + filter.name();
                case PUNISHMENTS -> "A:" + page;
                case COMMANDS -> "C:" + page;
            };
        }

        static View parse(String spec) {
            if (spec == null) return menu();
            String[] p = spec.split(":");
            try {
                if (p[0].equals("P") && p.length >= 4 && Util.PLAYER_NAME.matcher(p[1]).matches()) {
                    return new View(Kind.PLAYER, p[1], Math.max(0, Integer.parseInt(p[2])), Filter.of(p[3]));
                }
                if (p[0].equals("A") && p.length >= 2) {
                    return new View(Kind.PUNISHMENTS, null, Math.max(0, Integer.parseInt(p[1])), Filter.ALL);
                }
                if (p[0].equals("C") && p.length >= 2) {
                    return new View(Kind.COMMANDS, null, Math.max(0, Integer.parseInt(p[1])), Filter.ALL);
                }
            } catch (NumberFormatException ex) {
                // fall through to the menu
            }
            return menu();
        }
    }

    private static final class Data {
        List<LogManager.Entry> all = new ArrayList<>();       // newest first
        Set<String> revoked = new HashSet<>();                // "TYPE#time#target" of revoked entries
        Map<String, Long> latestBan = new HashMap<>();        // target (lower case) -> time of their newest BAN
    }

    /** A line of chat made of plain text, colored text, hover texts and buttons. */
    private static final class Line {
        final TextComponent root = new TextComponent("");

        /** Trusted text (written by us / the config): & colour codes are translated. */
        Line t(String legacy) {
            for (BaseComponent c : TextComponent.fromLegacyText(Util.color(legacy))) {
                root.addExtra(c);
            }
            return this;
        }

        /** Untrusted text (names, reasons, commands): shown exactly as it is, no colour codes. */
        Line v(String raw, net.md_5.bungee.api.ChatColor color) {
            TextComponent c = new TextComponent(plain(raw));
            c.setColor(color);
            root.addExtra(c);
            return this;
        }

        Line v(String raw) {
            return v(raw, WHITE);
        }

        Line nl() {
            root.addExtra(new TextComponent("\n"));
            return this;
        }

        /** Puts a hover text on everything added so far. */
        Line hover(Line tip) {
            HoverEvent event = new HoverEvent(HoverEvent.Action.SHOW_TEXT, new Text(new BaseComponent[]{tip.root}));
            if (root.getExtra() != null) {
                for (BaseComponent c : root.getExtra()) {
                    c.setHoverEvent(event);
                }
            }
            return this;
        }

        Line button(String label, Line tip, ClickEvent.Action action, String value) {
            ClickEvent click = new ClickEvent(action, value);
            HoverEvent hover = tip == null ? null
                    : new HoverEvent(HoverEvent.Action.SHOW_TEXT, new Text(new BaseComponent[]{tip.root}));
            for (BaseComponent c : TextComponent.fromLegacyText(Util.color(label))) {
                c.setClickEvent(click);
                if (hover != null) c.setHoverEvent(hover);
                root.addExtra(c);
            }
            return this;
        }

        static Line tip(String... lines) {
            Line line = new Line();
            for (int i = 0; i < lines.length; i++) {
                if (i > 0) line.nl();
                line.t(lines[i]);
            }
            return line;
        }

        private static String plain(String raw) {
            return raw == null ? "" : raw.replace('\u00a7', '?');
        }
    }

    private final StaffModePlugin plugin;
    private final StaffManager staff;
    private final LogManager logs;
    private final StaffRoster roster;
    private final DateTimeFormatter timeFormat;

    // customisable through config.yml ("panel:")
    private final String prefix;
    private final String menuTitle;
    private final String playerTitle;
    private final String punishmentsTitle;
    private final String commandsTitle;
    private final String border;
    private final String titleColor;
    private final int perPage;
    private final boolean clearChat;
    private final boolean revokeEnabled;
    private final boolean revokeConfirm;
    private final boolean revokeOwnerOnly;

    LogPanel(StaffModePlugin plugin, StaffManager staff, LogManager logs, StaffRoster roster) {
        this.plugin = plugin;
        this.staff = staff;
        this.logs = logs;
        this.roster = roster;

        var config = plugin.getConfig();
        this.prefix = config.getString("prefix", "");
        this.menuTitle = config.getString("panel.titles.menu", "Staff Logs");
        this.playerTitle = config.getString("panel.titles.player", "Logs: %player%");
        this.punishmentsTitle = config.getString("panel.titles.punishments", "Punishment Log");
        this.commandsTitle = config.getString("panel.titles.commands", "Command Log");
        this.border = config.getString("panel.border-color", "&8");
        this.titleColor = config.getString("panel.title-color", "&b&l");
        this.perPage = Math.max(3, Math.min(12, config.getInt("panel.per-page", 7)));
        this.clearChat = config.getBoolean("panel.clear-chat", true);
        this.revokeEnabled = config.getBoolean("panel.revoke.enabled", true);
        this.revokeConfirm = config.getBoolean("panel.revoke.confirm", true);
        this.revokeOwnerOnly = config.getBoolean("panel.revoke.owner-only", false);

        ZoneId zone;
        try {
            zone = ZoneId.of(config.getString("log-timezone", "UTC"));
        } catch (DateTimeException ex) {
            plugin.getLogger().warning("Invalid log-timezone in config.yml, using UTC.");
            zone = ZoneId.of("UTC");
        }
        DateTimeFormatter format;
        try {
            format = DateTimeFormatter.ofPattern(config.getString("panel.time-format", "dd MMM HH:mm"), Locale.ENGLISH);
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().warning("Invalid panel.time-format in config.yml, using the default.");
            format = DateTimeFormatter.ofPattern("dd MMM HH:mm", Locale.ENGLISH);
        }
        this.timeFormat = format.withZone(zone);
    }

    // ---- entry points -----------------------------------------------------

    void openMenu(Player viewer) {
        renderMenu(viewer);
    }

    void openPlayer(Player viewer, String name) {
        open(viewer, new View(Kind.PLAYER, name, 0, Filter.ALL));
    }

    /** Handles the internal "/slog @..." commands that the panel's buttons run. */
    void handleAction(Player viewer, String[] args) {
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "@view" -> open(viewer, args.length > 1 ? View.parse(args[1]) : View.menu());
            case "@ask" -> revokeAction(viewer, args, false);
            case "@do" -> revokeAction(viewer, args, true);
            default -> renderMenu(viewer);
        }
    }

    private void open(Player viewer, View view) {
        if (view.kind() == Kind.MENU) {
            renderMenu(viewer);
            return;
        }
        fetch(view)
                .thenAccept(data -> sync(viewer, () -> renderLog(viewer, view, data)))
                .exceptionally(ex -> {
                    plugin.getLogger().warning("Could not read the logs: " + ex);
                    return null;
                });
    }

    /** Runs on the main thread, and only if the player is still online and still in staff mode. */
    private void sync(Player viewer, Runnable task) {
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (viewer.isOnline() && staff.isStaff(viewer)) {
                task.run();
            }
        });
    }

    // ---- loading ----------------------------------------------------------

    private CompletableFuture<Data> fetch(View view) {
        switch (view.kind()) {
            case PLAYER -> {
                String name = view.player();
                return logs.readPunishments().thenCombine(logs.readCommands(), (punishments, commands) -> {
                    Data data = new Data();
                    index(data, punishments);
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
                    data.all = merged;
                    return data;
                });
            }
            case PUNISHMENTS -> {
                return logs.readPunishments().thenApply(list -> {
                    Data data = new Data();
                    index(data, list);
                    data.all = newestFirst(list);
                    return data;
                });
            }
            default -> {
                return logs.readCommands().thenApply(list -> {
                    Data data = new Data();
                    data.all = newestFirst(list);
                    return data;
                });
            }
        }
    }

    private static List<LogManager.Entry> newestFirst(List<LogManager.Entry> list) {
        List<LogManager.Entry> copy = new ArrayList<>(list);
        Collections.reverse(copy);
        return copy;
    }

    // ---- rendering --------------------------------------------------------

    private void renderMenu(Player viewer) {
        begin(viewer, menuTitle);
        send(viewer, new Line().t("&7Pick what to look at:"));
        send(viewer, new Line().t(" ").button("&8[ &bSearch a player &8]",
                Line.tip("&7Click, then type a username", "&7after /slog and press enter."),
                ClickEvent.Action.SUGGEST_COMMAND, "/slog "));
        send(viewer, new Line().t(" ").button("&8[ &eAll punishments &8]",
                Line.tip("&7Warnings, kicks and bans", "&7from every player."),
                ClickEvent.Action.RUN_COMMAND, "/slog @view A:0"));
        send(viewer, new Line().t(" ").button("&8[ &dCommand log &8]",
                Line.tip("&7Every command that was run."),
                ClickEvent.Action.RUN_COMMAND, "/slog @view C:0"));

        Line online = new Line().t("&7Online: ");
        int count = 0;
        for (Player other : Bukkit.getOnlinePlayers()) {
            if (!viewer.canSee(other)) continue; // don't show vanished staff
            if (count > 0) online.t("&8, ");
            online.button("&f" + other.getName(), Line.tip("&7Click to view their logs"),
                    ClickEvent.Action.RUN_COMMAND, "/slog @view P:" + other.getName() + ":0:ALL");
            count++;
        }
        if (count == 0) online.t("&8nobody");
        send(viewer, online);
        end(viewer);
    }

    private void renderLog(Player viewer, View view, Data data) {
        boolean may = mayRevoke(viewer);

        List<LogManager.Entry> shown = new ArrayList<>();
        for (LogManager.Entry entry : data.all) {
            boolean command = entry.type().equals("CMD");
            if (view.kind() == Kind.PLAYER) {
                if (view.filter() == Filter.PUNISHMENTS && command) continue;
                if (view.filter() == Filter.COMMANDS && !command) continue;
            }
            shown.add(entry);
        }
        int pages = Math.max(1, (shown.size() + perPage - 1) / perPage);
        int page = Math.min(view.page(), pages - 1);
        View current = view.withPage(page);

        begin(viewer, titleOf(view));

        if (view.kind() == Kind.PLAYER) {
            Line filters = new Line().t("&7Show: ");
            for (Filter filter : Filter.values()) {
                boolean on = filter == view.filter();
                filters.button("&8[" + (on ? "&a&l" : "&7") + filter.label + "&8]",
                        Line.tip("&7Show " + filter.label.toLowerCase(Locale.ROOT)),
                        ClickEvent.Action.RUN_COMMAND, "/slog @view " + view.withFilter(filter).spec());
                filters.t(" ");
            }
            send(viewer, filters);
            send(viewer, statsLine(view, data));
        } else {
            send(viewer, new Line().t("&7" + shown.size() + " entries"
                    + (may ? " &8| &eclick [Revoke] on a warning or ban to undo it" : "")));
        }

        if (shown.isEmpty()) {
            send(viewer, new Line().t("&8Nothing logged here yet."));
        }
        int from = page * perPage;
        int to = Math.min(shown.size(), from + perPage);
        for (int i = from; i < to; i++) {
            send(viewer, entryLine(data, current, may, shown.get(i), true));
        }

        Line nav = new Line();
        if (page > 0) {
            nav.button("&b\u00ab Prev", Line.tip("&7Previous page"), ClickEvent.Action.RUN_COMMAND,
                    "/slog @view " + current.withPage(page - 1).spec());
        } else {
            nav.t("&8\u00ab Prev");
        }
        nav.t(" &7Page &f" + (page + 1) + "&7/&f" + pages + " ");
        if (page < pages - 1) {
            nav.button("&bNext \u00bb", Line.tip("&7Next page"), ClickEvent.Action.RUN_COMMAND,
                    "/slog @view " + current.withPage(page + 1).spec());
        } else {
            nav.t("&8Next \u00bb");
        }
        nav.t("  ").button("&8[&eMenu&8]", Line.tip("&7Back to the main menu"),
                ClickEvent.Action.RUN_COMMAND, "/slog @view M");
        send(viewer, nav);
        end(viewer);
    }

    private Line statsLine(View view, Data data) {
        int warns = 0;
        int kicks = 0;
        int bans = 0;
        int commands = 0;
        int revoked = 0;
        for (LogManager.Entry entry : data.all) {
            if (entry.type().equals("CMD")) {
                commands++;
            } else if (entry.target().equalsIgnoreCase(view.player())) {
                switch (entry.type()) {
                    case "WARN" -> warns++;
                    case "KICK" -> kicks++;
                    case "BAN", "BANIP" -> bans++;
                    case "REVOKE" -> {
                        revoked++;
                        if (entry.detail().startsWith("WARN#") || entry.detail().startsWith("Warning")) warns--;
                    }
                    default -> {
                    }
                }
            }
        }
        return new Line().t("&eWarnings &f" + Math.max(0, warns) + " &8| &6Kicks &f" + kicks + " &8| &cBans &f" + bans
                + " &8| &dCommands &f" + commands + " &8| &aRevoked &f" + revoked);
    }

    /** One log entry on one line. Hover for the details; punishments you may revoke get a [Revoke] button. */
    private Line entryLine(Data data, View current, boolean may, LogManager.Entry entry, boolean button) {
        String when = time(entry.time());
        Line line = new Line().t("&8[&7" + when + "&8] ");
        Line tip = new Line();

        if (entry.type().equals("CMD")) {
            line.v(entry.actor()).t(" &8\u00bb ").v(cut(entry.detail(), 32), GRAY);
            tip.t("&7" + when).nl().t("&7By: ").v(entry.actor()).nl().t("&7Command: ").v(entry.detail(), GRAY);
            return line.hover(tip);
        }

        if (entry.type().equals("REVOKE")) {
            String[] info = revokeInfo(entry.detail());
            line.t(colorOf("REVOKE") + "REVOKE &r").v(entry.target()).t(" &7by ").v(entry.actor())
                    .t(" &8\u00bb &7" + (info[0].isEmpty() ? "entry" : info[0].toLowerCase(Locale.ROOT)) + " ")
                    .v(cut(info[1], 16), GRAY);
            tip.t(colorOf("REVOKE") + "REVOKE &8- &7" + when).nl().t("&7Player: ").v(entry.target())
                    .nl().t("&7Revoked by: ").v(entry.actor());
            if (!info[0].isEmpty()) tip.nl().t("&7Revoked: &f" + info[0]);
            if (!info[1].isEmpty()) tip.nl().t("&7Original reason: ").v(info[1], GRAY);
            return line.hover(tip);
        }

        boolean revoked = data.revoked.contains(key(entry.type(), entry.time(), entry.target()));
        String color = colorOf(entry.type());
        line.t(color + (revoked ? "&m" : "") + entry.type() + "&r ").v(entry.target()).t(" &7by ").v(entry.actor());
        if (!entry.detail().isEmpty()) {
            line.t(" &8\u00bb ").v(cut(entry.detail(), 16), GRAY);
        }
        if (revoked) {
            line.t(" &a(revoked)");
        }
        tip.t(color + entry.type() + " &8- &7" + when).nl().t("&7Player: ").v(entry.target())
                .nl().t("&7By: ").v(entry.actor());
        if (!entry.detail().isEmpty()) tip.nl().t("&7Reason: ").v(entry.detail(), GRAY);
        if (revoked) tip.nl().t("&aThis was revoked.");
        line.hover(tip);

        if (button && revokable(data, entry, may)) {
            line.t(" ").button("&8[&eRevoke&8]",
                    Line.tip("&eClick to revoke this " + entry.type().toLowerCase(Locale.ROOT)),
                    ClickEvent.Action.RUN_COMMAND,
                    "/slog " + (revokeConfirm ? "@ask " : "@do ") + entry.type() + " " + entry.time() + " "
                            + entry.target() + " " + current.spec());
        }
        return line;
    }

    private void renderConfirm(Player viewer, LogManager.Entry entry, View back) {
        boolean ban = entry.type().equals("BAN");
        begin(viewer, "Revoke this " + entry.type().toLowerCase(Locale.ROOT) + "?");
        send(viewer, entryLine(new Data(), back, false, entry, false));
        Line what = new Line().t(ban ? "&7This will unban " : "&7This removes the warning from ").v(entry.target());
        what.t(ban ? "&7." : "&7's record.");
        send(viewer, what);
        String command = entry.type() + " " + entry.time() + " " + entry.target() + " " + back.spec();
        send(viewer, new Line().t(" ")
                .button("&8[ &aConfirm &8]", Line.tip("&7Revoke it"), ClickEvent.Action.RUN_COMMAND, "/slog @do " + command)
                .t("  ")
                .button("&8[ &cCancel &8]", Line.tip("&7Go back"), ClickEvent.Action.RUN_COMMAND, "/slog @view " + back.spec()));
        end(viewer);
    }

    private String titleOf(View view) {
        return switch (view.kind()) {
            case MENU -> menuTitle;
            case PLAYER -> playerTitle.replace("%player%", String.valueOf(view.player()));
            case PUNISHMENTS -> punishmentsTitle;
            case COMMANDS -> commandsTitle;
        };
    }

    private void begin(Player viewer, String title) {
        if (clearChat) {
            for (int i = 0; i < CLEAR_LINES; i++) {
                viewer.sendMessage(" ");
            }
        }
        send(viewer, new Line().t(border + "&m" + " ".repeat(SIDE) + "&r " + titleColor + title + " " + border + "&m" + " ".repeat(SIDE)));
    }

    private void end(Player viewer) {
        send(viewer, new Line().t(border + "&m" + " ".repeat(FOOT)));
    }

    private static void send(Player viewer, Line line) {
        viewer.spigot().sendMessage(line.root);
    }

    // ---- revoking ---------------------------------------------------------

    private boolean mayRevoke(Player viewer) {
        return revokeEnabled && (!revokeOwnerOnly || roster.isOwner(viewer));
    }

    /** "/slog @ask|@do TYPE time target view" - re-reads the log so a stale or forged click can't revoke twice. */
    private void revokeAction(Player viewer, String[] args, boolean confirmed) {
        if (args.length < 5) {
            renderMenu(viewer);
            return;
        }
        final String type = args[1].toUpperCase(Locale.ROOT);
        final String target = args[3];
        final View back = View.parse(args[4]);
        final long time = parseTime(args[2]);
        if (time < 0 || !(type.equals("WARN") || type.equals("BAN")) || !Util.PLAYER_NAME.matcher(target).matches()) {
            open(viewer, back);
            return;
        }
        final boolean may = mayRevoke(viewer);
        logs.readPunishments()
                .thenAccept(list -> sync(viewer, () -> {
                    Data fresh = new Data();
                    index(fresh, list);
                    LogManager.Entry found = null;
                    for (LogManager.Entry entry : list) {
                        if (entry.type().equals(type) && entry.time() == time && entry.target().equalsIgnoreCase(target)) {
                            found = entry;
                            break;
                        }
                    }
                    if (found == null || !revokable(fresh, found, may)) {
                        msg(viewer, "&cThat entry was already revoked, or can't be revoked any more.");
                        open(viewer, back);
                    } else if (!confirmed && revokeConfirm) {
                        renderConfirm(viewer, found, back);
                    } else {
                        applyRevoke(viewer, found);
                        open(viewer, back);
                    }
                }))
                .exceptionally(ex -> {
                    plugin.getLogger().warning("Could not read the punishment log: " + ex);
                    return null;
                });
    }

    private static long parseTime(String text) {
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    private void applyRevoke(Player viewer, LogManager.Entry entry) {
        String target = entry.target();
        boolean ban = entry.type().equals("BAN");
        if (ban) {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "pardon " + target);
        }
        logs.logPunishment("REVOKE", viewer.getName(), target, entry.type() + "#" + entry.time() + " " + entry.detail());

        String what = ban ? "ban" : "warning";
        msg(viewer, "&aRevoked the " + what + " on &f" + target + "&a.");
        String line = Util.color(prefix + "&f" + viewer.getName() + " &7revoked a " + what + " on &f" + target + "&7.");
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (staff.isStaff(online) && !online.equals(viewer)) {
                online.sendMessage(line);
            }
        }
        plugin.getLogger().info(ChatColor.stripColor(line));
        if (!ban) {
            Player warned = Bukkit.getPlayerExact(target);
            if (warned != null) {
                warned.sendMessage(Util.color("&aA warning against you was revoked by staff."));
            }
        }
    }

    private void msg(Player player, String text) {
        player.sendMessage(Util.color(prefix + text));
    }

    // ---- revoke state -----------------------------------------------------

    private static String key(String type, long time, String target) {
        return type + "#" + time + "#" + target.toLowerCase(Locale.ROOT);
    }

    /** A REVOKE entry's detail is "TYPE#time original reason". Returns {type, reason} for display. */
    private static String[] revokeInfo(String detail) {
        int hash = detail.indexOf('#');
        if (hash <= 0) {
            return new String[]{"", detail}; // older entry without a reference
        }
        int space = detail.indexOf(' ', hash);
        return new String[]{detail.substring(0, hash), space < 0 ? "" : detail.substring(space + 1)};
    }

    private static String revokedKey(LogManager.Entry revoke) {
        String detail = revoke.detail();
        int hash = detail.indexOf('#');
        if (hash <= 0) return null;
        int space = detail.indexOf(' ', hash);
        String number = space < 0 ? detail.substring(hash + 1) : detail.substring(hash + 1, space);
        try {
            return key(detail.substring(0, hash), Long.parseLong(number), revoke.target());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /** Works out which entries are already revoked and which BAN is each player's newest. Needs the FULL punishment log. */
    private void index(Data data, List<LogManager.Entry> punishments) {
        data.revoked = new HashSet<>();
        data.latestBan = new HashMap<>();
        for (LogManager.Entry entry : punishments) {
            if (entry.type().equals("REVOKE")) {
                String key = revokedKey(entry);
                if (key != null) data.revoked.add(key);
            } else if (entry.type().equals("BAN")) {
                data.latestBan.merge(entry.target().toLowerCase(Locale.ROOT), entry.time(), Math::max);
            }
        }
    }

    /** A warning can be revoked once. A ban only while the player is still banned, and only their newest one. */
    @SuppressWarnings("deprecation")
    private boolean revokable(Data data, LogManager.Entry entry, boolean may) {
        if (!may || data.revoked.contains(key(entry.type(), entry.time(), entry.target()))) {
            return false;
        }
        return switch (entry.type()) {
            case "WARN" -> true;
            case "BAN" -> {
                Long newest = data.latestBan.get(entry.target().toLowerCase(Locale.ROOT));
                yield newest != null && newest == entry.time()
                        && Util.PLAYER_NAME.matcher(entry.target()).matches()
                        && Bukkit.getBanList(BanList.Type.NAME).isBanned(entry.target());
            }
            default -> false;
        };
    }

    // ---- helpers ----------------------------------------------------------

    private String colorOf(String type) {
        return Util.color(plugin.getConfig().getString("panel.colors." + type, DEFAULT_COLORS.getOrDefault(type, "&a")));
    }

    private String time(long millis) {
        return timeFormat.format(Instant.ofEpochMilli(millis));
    }

    private static String cut(String text, int max) {
        if (text == null) return "";
        return text.length() <= max ? text : text.substring(0, max - 1) + "\u2026";
    }
}
