package net.milkbowl.vault.discord;

import org.bukkit.plugin.Plugin;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

public class DiscordManager {

    private final Plugin plugin;
    private final Map<String, LinkCode> activeLinkCodes = new ConcurrentHashMap<>();
    private final Map<UUID, String> linkedAccounts = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();
    // Rate limiting: track last code generation time per player
    private final Map<UUID, Long> lastCodeGenTime = new ConcurrentHashMap<>();
    private static final long RATE_LIMIT_MS = 60_000L; // 1 minute between code generations
    private static final int MAX_ACTIVE_CODES = 500; // Global cap to prevent memory DoS
    private static final int MAX_LINKED_CACHE_SIZE = 10_000;

    public static class LinkCode {
        private final UUID playerUuid;
        private final String code;
        private final long expiresAt;

        public LinkCode(UUID playerUuid, String code, long durationMinutes) {
            this.playerUuid = playerUuid;
            this.code = code;
            this.expiresAt = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(durationMinutes);
        }

        public UUID getPlayerUuid() {
            return playerUuid;
        }

        public String getCode() {
            return code;
        }

        public boolean isExpired() {
            return System.currentTimeMillis() > expiresAt;
        }
    }

    public DiscordManager(Plugin plugin) {
        this.plugin = plugin;
        net.milkbowl.vault.redis.LocalFailoverManager fm = net.milkbowl.vault.Vault.getFailoverManager();
        if (fm != null) {
            net.milkbowl.vault.util.FoliaScheduler.runAsync(plugin, () -> {
                try {
                    Map<UUID, String> savedLinks = fm.loadAllDiscordLinks();
                    if (savedLinks != null && !savedLinks.isEmpty()) {
                        for (Map.Entry<UUID, String> entry : savedLinks.entrySet()) {
                            if (linkedAccounts.size() >= MAX_LINKED_CACHE_SIZE) {
                                break;
                            }
                            if (entry.getKey() != null && entry.getValue() != null) {
                                linkedAccounts.put(entry.getKey(), entry.getValue());
                            }
                        }
                    }
                } catch (Exception ignored) {}
            });
        }

        // Warn administrators if the Discord bot is enabled but not yet implemented
        if (isBotEnabled()) {
            String token = getBotToken();
            if (token == null || token.isEmpty() || token.equals("YOUR_DISCORD_BOT_TOKEN_HERE")) {
                plugin.getLogger().warning(
                        "[DiscordManager] discord.bot.enabled is true but no valid token was provided in discord.bot.token.");
            } else {
                plugin.getLogger().warning(
                        "[DiscordManager] discord.bot.enabled is true, but the Discord bot feature is not yet implemented. "
                        + "The token is configured but will not be used until a JDA integration is added.");
            }
        }
    }

    /**
     * Generates a new link code for the given player.
     * Returns null if rate-limited (player generated a code too recently),
     * or if the server-wide active code cap has been reached.
     */
    public String generateLinkCode(UUID playerUuid) {
        long now = System.currentTimeMillis();

        // Clean up expired codes and rate limit entries
        activeLinkCodes.entrySet().removeIf(entry -> entry.getValue().isExpired());
        lastCodeGenTime.entrySet().removeIf(entry -> (now - entry.getValue()) > RATE_LIMIT_MS);

        // Rate limit: prevent spam / brute-force of other players' codes
        Long lastGen = lastCodeGenTime.get(playerUuid);
        if (lastGen != null && (now - lastGen) < RATE_LIMIT_MS) {
            return null; // caller should inform the player to wait
        }

        // Global cap to prevent memory exhaustion DoS
        if (activeLinkCodes.size() >= MAX_ACTIVE_CODES) {
            return null;
        }

        long duration = Math.max(1L, plugin.getConfig().getLong("discord.account-linking.link-code-expire-minutes", 10));
        String code = null;
        for (int attempt = 0; attempt < 10; attempt++) {
            int num = random.nextInt(900000) + 100000;
            String candidate = String.valueOf(num);
            LinkCode linkCode = new LinkCode(playerUuid, candidate, duration);
            if (activeLinkCodes.putIfAbsent(candidate, linkCode) == null) {
                code = candidate;
                break;
            }
        }
        if (code == null) {
            return null;
        }
        lastCodeGenTime.put(playerUuid, now);
        return code;
    }

    private void evictLinkedAccountsIfNeeded(UUID incomingUuid) {
        if (linkedAccounts.size() < MAX_LINKED_CACHE_SIZE || (incomingUuid != null && linkedAccounts.containsKey(incomingUuid))) {
            return;
        }
        boolean hasServer = org.bukkit.Bukkit.getServer() != null;
        var it = linkedAccounts.entrySet().iterator();
        while (it.hasNext() && linkedAccounts.size() >= MAX_LINKED_CACHE_SIZE) {
            Map.Entry<UUID, String> entry = it.next();
            if (!hasServer || org.bukkit.Bukkit.getPlayer(entry.getKey()) == null) {
                it.remove();
            }
        }
    }

    public boolean linkAccount(String code, String discordTag) {
        if (code == null || discordTag == null) {
            return false;
        }
        LinkCode linkCode = activeLinkCodes.remove(code);
        if (linkCode == null || linkCode.isExpired()) {
            return false;
        }
        UUID playerUuid = linkCode.getPlayerUuid();
        evictLinkedAccountsIfNeeded(playerUuid);
        linkedAccounts.put(playerUuid, discordTag);

        net.milkbowl.vault.redis.LocalFailoverManager fm = net.milkbowl.vault.Vault.getFailoverManager();
        if (fm != null) {
            fm.saveDiscordLink(playerUuid, discordTag);
        }
        return true;
    }

    public void cleanupPlayer(UUID playerUuid) {
        if (playerUuid != null) {
            lastCodeGenTime.remove(playerUuid);
            activeLinkCodes.entrySet().removeIf(entry ->
                    entry.getValue().isExpired() && playerUuid.equals(entry.getValue().getPlayerUuid()));
        }
    }

    public String getLinkedDiscordTag(UUID playerUuid) {
        if (playerUuid == null) {
            return null;
        }
        String cached = linkedAccounts.get(playerUuid);
        if (cached != null) {
            return cached;
        }
        net.milkbowl.vault.redis.LocalFailoverManager fm = net.milkbowl.vault.Vault.getFailoverManager();
        if (fm != null) {
            String persisted = fm.getDiscordLink(playerUuid);
            if (persisted != null) {
                evictLinkedAccountsIfNeeded(playerUuid);
                linkedAccounts.put(playerUuid, persisted);
                return persisted;
            }
        }
        return null;
    }

    public static String escapeJsonString(String input) {
        if (input == null) return "";
        StringBuilder sb = new StringBuilder(input.length() + 16);
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }

    public boolean isLinked(UUID playerUuid) {
        return linkedAccounts.containsKey(playerUuid);
    }

    public void sendWebhook(String webhookKey, String content) {
        if (!plugin.getConfig().getBoolean("discord.enabled", true)) {
            return;
        }

        boolean enabled = plugin.getConfig().getBoolean("discord.webhooks." + webhookKey + ".enabled", true);
        String urlStr = plugin.getConfig().getString("discord.webhooks." + webhookKey + ".url", "");

        if (!enabled || urlStr == null || urlStr.isEmpty() || urlStr.contains("YOUR_DISCORD_WEBHOOK_URL")) {
            return;
        }
        String trimmedUrl = urlStr.trim();
        if (!trimmedUrl.startsWith("https://") && !trimmedUrl.startsWith("http://")) {
            plugin.getLogger().warning("[DiscordManager] Ignoring invalid webhook URL for '" + webhookKey + "' (must start with https:// or http://).");
            return;
        }
        if (content == null) {
            return;
        }

        net.milkbowl.vault.util.FoliaScheduler.runAsync(plugin, () -> {
            HttpURLConnection conn = null;
            try {
                URL url = URI.create(trimmedUrl).toURL();
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                conn.setRequestProperty("User-Agent", "VaultX-Minecraft-Plugin");
                conn.setDoOutput(true);
                conn.setConnectTimeout(5000);
                conn.setReadTimeout(5000);

                // Escape JSON special & control characters safely
                String escapedContent = escapeJsonString(content);

                String jsonPayload = "{\"content\": \"" + escapedContent + "\"}";

                try (OutputStream os = conn.getOutputStream()) {
                    byte[] input = jsonPayload.getBytes(StandardCharsets.UTF_8);
                    os.write(input, 0, input.length);
                }

                int responseCode = conn.getResponseCode();
                if (responseCode < 200 || responseCode >= 300) {
                    plugin.getLogger().warning(
                            "[DiscordManager] Webhook POST failed (" + webhookKey + ") HTTP response: " + responseCode);
                }
            } catch (Exception e) {
                plugin.getLogger().warning(
                        "[DiscordManager] Failed to send Discord webhook (" + webhookKey + "): " + e.getMessage());
            } finally {
                if (conn != null) {
                    try {
                        conn.disconnect();
                    } catch (Exception ignored) {}
                }
            }
        });
    }

    public boolean isBotEnabled() {
        return plugin.getConfig().getBoolean("discord.bot.enabled", false);
    }

    public String getBotToken() {
        return plugin.getConfig().getString("discord.bot.token", "");
    }

    public void close() {
        activeLinkCodes.clear();
        linkedAccounts.clear();
        lastCodeGenTime.clear();
    }
}
