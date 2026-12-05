package com.staffmode;

import org.bukkit.ChatColor;

import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class Util {

    /** Valid Minecraft / Floodgate style names. Also blocks selectors such as @a. */
    static final Pattern PLAYER_NAME = Pattern.compile("[A-Za-z0-9_.]{1,32}");

    private static final Pattern DURATION_FULL = Pattern.compile("(\\d+[smhdw])+", Pattern.CASE_INSENSITIVE);
    private static final Pattern DURATION_PART = Pattern.compile("(\\d+)([smhdw])", Pattern.CASE_INSENSITIVE);
    private static final long MAX_DURATION_MS = 3650L * 86_400_000L; // ten years

    private Util() {
    }

    static String color(String text) {
        return ChatColor.translateAlternateColorCodes('&', text);
    }

    static String join(String[] args, int from) {
        return String.join(" ", Arrays.copyOfRange(args, from, args.length));
    }

    /** Parses things like 30m, 2h, 7d, 1d12h. Returns milliseconds, or -1 if it isn't a duration. */
    static long parseDuration(String text) {
        if (text == null || !DURATION_FULL.matcher(text).matches()) {
            return -1;
        }
        long total = 0;
        Matcher m = DURATION_PART.matcher(text);
        try {
            while (m.find()) {
                long amount = Long.parseLong(m.group(1));
                long unit = switch (Character.toLowerCase(m.group(2).charAt(0))) {
                    case 's' -> 1_000L;
                    case 'm' -> 60_000L;
                    case 'h' -> 3_600_000L;
                    case 'd' -> 86_400_000L;
                    default -> 604_800_000L; // w
                };
                total = Math.addExact(total, Math.multiplyExact(amount, unit));
            }
        } catch (NumberFormatException | ArithmeticException ex) {
            return MAX_DURATION_MS;
        }
        if (total <= 0) {
            return -1;
        }
        return Math.min(total, MAX_DURATION_MS);
    }

    static String formatDuration(long millis) {
        long seconds = millis / 1000;
        long days = seconds / 86_400;
        seconds %= 86_400;
        long hours = seconds / 3_600;
        seconds %= 3_600;
        long minutes = seconds / 60;
        seconds %= 60;

        StringBuilder sb = new StringBuilder();
        if (days > 0) sb.append(days).append("d ");
        if (hours > 0) sb.append(hours).append("h ");
        if (minutes > 0) sb.append(minutes).append("m ");
        if (seconds > 0 || sb.length() == 0) sb.append(seconds).append("s");
        return sb.toString().trim();
    }
}
