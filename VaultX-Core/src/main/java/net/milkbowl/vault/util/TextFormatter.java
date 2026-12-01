package net.milkbowl.vault.util;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;

import java.lang.reflect.Method;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Modern chat/UI text formatter supporting:
 * <ul>
 *     <li>Legacy ampersand color codes ({@code &a}, {@code &l}, etc.)</li>
 *     <li>Hex RGB codes ({@code &#RRGGBB} and {@code <#RRGGBB>}) on MC 1.16+ with graceful fallback on 1.8-1.15</li>
 *     <li>Adventure MiniMessage tags ({@code <gradient:...>}, {@code <rainbow>}, {@code <hover:...>}, {@code <click:...>}) on Paper/Adventure servers</li>
 * </ul>
 */
public final class TextFormatter {

    private static final Pattern HEX_PATTERN = Pattern.compile("(?:&#|<#)([0-9a-fA-F]{6})>?");
    private static final Pattern MINIMESSAGE_TAG_PATTERN = Pattern.compile("<(?:gradient|rainbow|hover|click|color|bold|italic|underlined|strikethrough|obfuscated|reset|black|dark_blue|dark_green|dark_aqua|dark_red|dark_purple|gold|gray|dark_gray|blue|green|aqua|red|light_purple|yellow|white)(?::[^>]*)?>", Pattern.CASE_INSENSITIVE);

    private static final boolean SUPPORTS_RGB;
    private static final boolean MINIMESSAGE_AVAILABLE;
    private static final Object MINIMESSAGE_INSTANCE;
    private static final Method MM_DESERIALIZE;
    private static final Object LEGACY_SERIALIZER;
    private static final Method LEGACY_SERIALIZE;
    private static final Method AUDIENCE_SEND_MESSAGE;

    static {
        boolean rgb = true;
        try {
            String ver = Bukkit.getBukkitVersion();
            if (ver != null) {
                String[] parts = ver.split("\\.");
                if (parts.length >= 2) {
                    int minor = Integer.parseInt(parts[1].replaceAll("[^0-9]", ""));
                    rgb = minor >= 16;
                }
            }
        } catch (Throwable ignored) {
            rgb = true;
        }
        SUPPORTS_RGB = rgb;

        boolean mmAvailable = false;
        Object mmInst = null;
        Method mmDeser = null;
        Object legacySer = null;
        Method legacySerMethod = null;
        Method sendMsgMethod = null;
        try {
            Class<?> mmClass = Class.forName("net.kyori.adventure.text.minimessage.MiniMessage");
            Class<?> componentClass = Class.forName("net.kyori.adventure.text.Component");
            Class<?> legacyClass = Class.forName("net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer");
            mmInst = mmClass.getMethod("miniMessage").invoke(null);
            mmDeser = mmClass.getMethod("deserialize", String.class);
            legacySer = legacyClass.getMethod("legacySection").invoke(null);
            legacySerMethod = legacyClass.getMethod("serialize", componentClass);
            try {
                sendMsgMethod = CommandSender.class.getMethod("sendMessage", componentClass);
            } catch (NoSuchMethodException ignored) {
                // Fallback for older Spigot API without Adventure Audience on CommandSender
            }
            mmAvailable = true;
        } catch (Throwable ignored) {
        }
        MINIMESSAGE_AVAILABLE = mmAvailable;
        MINIMESSAGE_INSTANCE = mmInst;
        MM_DESERIALIZE = mmDeser;
        LEGACY_SERIALIZER = legacySer;
        LEGACY_SERIALIZE = legacySerMethod;
        AUDIENCE_SEND_MESSAGE = sendMsgMethod;
    }

    private TextFormatter() {
    }

    public static boolean supportsRgb() {
        return SUPPORTS_RGB;
    }

    public static boolean isMiniMessageAvailable() {
        return MINIMESSAGE_AVAILABLE;
    }

    /**
     * Formats a message into a legacy Bukkit section-colored String (compatible with GUIs, signs, titles, and chat).
     * Supports MiniMessage tags (if Paper/Adventure is available), {@code &#RRGGBB}/{@code <#RRGGBB>}, and {@code &} codes.
     */
    public static String format(String input) {
        if (input == null || input.isEmpty()) {
            return input == null ? "" : input;
        }

        String text = input;
        if (MINIMESSAGE_AVAILABLE && containsMiniMessageTags(text)) {
            try {
                Object component = MM_DESERIALIZE.invoke(MINIMESSAGE_INSTANCE, text);
                if (component != null) {
                    text = (String) LEGACY_SERIALIZE.invoke(LEGACY_SERIALIZER, component);
                }
            } catch (Throwable ignored) {
            }
        }

        text = translateHexCodes(text);
        return ChatColor.translateAlternateColorCodes('&', text);
    }

    /**
     * Sends a formatted message to a {@link CommandSender}.
     * When Paper/Adventure MiniMessage is available and the text contains MiniMessage tags (such as
     * {@code <click:...>} or {@code <hover:...>}), sends a rich native Adventure {@code Component}.
     */
    public static void send(CommandSender sender, String message) {
        if (sender == null || message == null) {
            return;
        }
        if (MINIMESSAGE_AVAILABLE && AUDIENCE_SEND_MESSAGE != null && containsMiniMessageTags(message)) {
            try {
                Object component = MM_DESERIALIZE.invoke(MINIMESSAGE_INSTANCE, message);
                if (component != null) {
                    AUDIENCE_SEND_MESSAGE.invoke(sender, component);
                    return;
                }
            } catch (Throwable ignored) {
            }
        }
        sender.sendMessage(format(message));
    }

    private static boolean containsMiniMessageTags(String text) {
        return text.indexOf('<') >= 0 && text.indexOf('>') > 0 && MINIMESSAGE_TAG_PATTERN.matcher(text).find();
    }

    public static String translateHexCodes(String text) {
        if (text == null || (!text.contains("&#") && !text.contains("<#"))) {
            return text;
        }
        Matcher matcher = HEX_PATTERN.matcher(text);
        StringBuffer sb = new StringBuffer(text.length() + 16);
        while (matcher.find()) {
            String hex = matcher.group(1);
            String replacement = SUPPORTS_RGB ? toBukkitHex(hex) : toNearestLegacyColor(hex).toString();
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private static String toBukkitHex(String hex) {
        StringBuilder out = new StringBuilder(14);
        out.append('§').append('x');
        for (int i = 0; i < 6; i++) {
            out.append('§').append(Character.toLowerCase(hex.charAt(i)));
        }
        return out.toString();
    }

    private static ChatColor toNearestLegacyColor(String hex) {
        int r = Integer.parseInt(hex.substring(0, 2), 16);
        int g = Integer.parseInt(hex.substring(2, 4), 16);
        int b = Integer.parseInt(hex.substring(4, 6), 16);

        int[][] palette = {
                {0, 0, 0},       // BLACK
                {0, 0, 170},     // DARK_BLUE
                {0, 170, 0},     // DARK_GREEN
                {0, 170, 170},   // DARK_AQUA
                {170, 0, 0},     // DARK_RED
                {170, 0, 170},   // DARK_PURPLE
                {255, 170, 0},   // GOLD
                {170, 170, 170}, // GRAY
                {85, 85, 85},    // DARK_GRAY
                {85, 85, 255},   // BLUE
                {85, 255, 85},   // GREEN
                {85, 255, 255},  // AQUA
                {255, 85, 85},   // RED
                {255, 85, 255},  // LIGHT_PURPLE
                {255, 255, 85},  // YELLOW
                {255, 255, 255}  // WHITE
        };
        ChatColor[] colors = {
                ChatColor.BLACK, ChatColor.DARK_BLUE, ChatColor.DARK_GREEN, ChatColor.DARK_AQUA,
                ChatColor.DARK_RED, ChatColor.DARK_PURPLE, ChatColor.GOLD, ChatColor.GRAY,
                ChatColor.DARK_GRAY, ChatColor.BLUE, ChatColor.GREEN, ChatColor.AQUA,
                ChatColor.RED, ChatColor.LIGHT_PURPLE, ChatColor.YELLOW, ChatColor.WHITE
        };

        int bestIdx = 15;
        int bestDist = Integer.MAX_VALUE;
        for (int i = 0; i < palette.length; i++) {
            int dr = r - palette[i][0];
            int dg = g - palette[i][1];
            int db = b - palette[i][2];
            int dist = dr * dr + dg * dg + db * db;
            if (dist < bestDist) {
                bestDist = dist;
                bestIdx = i;
            }
        }
        return colors[bestIdx];
    }
}
