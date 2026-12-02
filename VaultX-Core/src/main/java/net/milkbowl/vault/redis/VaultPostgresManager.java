package net.milkbowl.vault.redis;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import net.milkbowl.vault.economy.OptimizedEconomy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * VaultPostgresManager handles cross-server synchronization and RAM cache invalidation
 * using PostgreSQL's native LISTEN / NOTIFY mechanism.
 */
public class VaultPostgresManager {

    private static VaultPostgresManager instance;

    private final Plugin plugin;
    private final String serverId;
    private final String channel;
    private final String jdbcUrl;
    private final String dbUser;
    private final String dbPass;
    private final LocalFailoverManager failoverManager;
    private final ExecutorService executor;

    private volatile boolean running = true;
    private Thread listenerThread;
    private volatile Connection listenerConnection;
    private volatile Connection publisherConnection;

    public VaultPostgresManager(Plugin plugin, String host, int port, String database, String username, String password, String serverId, String channel, String properties) {
        this.plugin = plugin;
        this.serverId = serverId;
        String candidateChannel = (channel == null || channel.isEmpty()) ? "vaultx_sync" : channel.trim();
        if (!candidateChannel.matches("^[a-zA-Z_][a-zA-Z0-9_]*$")) {
            plugin.getLogger().warning("[VaultPostgres] Invalid LISTEN/NOTIFY channel name '" + candidateChannel + "'. Falling back to 'vaultx_sync'.");
            candidateChannel = "vaultx_sync";
        }
        this.channel = candidateChannel;
        this.dbUser = username;
        this.dbPass = password;
        this.failoverManager = net.milkbowl.vault.Vault.getFailoverManager();
        this.executor = new java.util.concurrent.ThreadPoolExecutor(
                1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
                new java.util.concurrent.ArrayBlockingQueue<>(4096),
                r -> {
                    Thread t = new Thread(r, "VaultX-Postgres-Publisher");
                    t.setDaemon(true);
                    return t;
                },
                new java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy()
        );

        String props = (properties != null && !properties.isEmpty()) ? (properties.startsWith("?") ? properties : "?" + properties) : "";
        this.jdbcUrl = "jdbc:postgresql://" + host + ":" + port + "/" + database + props;

        instance = this;
        startListener();

        plugin.getLogger().info("[VaultPostgres] PostgreSQL LISTEN/NOTIFY synchronization enabled on channel '" + this.channel + "' for server: " + serverId);
    }

    private Connection openDirectConnection() throws SQLException {
        // Instantiate shaded driver directly to avoid DriverManager classloader conflicts with other plugins
        java.util.Properties connProps = new java.util.Properties();
        if (dbUser != null) connProps.setProperty("user", dbUser);
        if (dbPass != null) connProps.setProperty("password", dbPass);
        Connection conn = new org.postgresql.Driver().connect(jdbcUrl, connProps);
        if (conn == null) {
            return DriverManager.getConnection(jdbcUrl, dbUser, dbPass);
        }
        return conn;
    }

    public static VaultPostgresManager getInstance() {
        return instance;
    }

    public LocalFailoverManager getFailoverManager() {
        return failoverManager;
    }

    private void startListener() {
        listenerThread = new Thread(() -> {
            while (running) {
                try {
                    if (listenerConnection == null || listenerConnection.isClosed()) {
                        listenerConnection = openDirectConnection();
                        try (Statement stmt = listenerConnection.createStatement()) {
                            stmt.execute("LISTEN " + channel);
                        }
                        plugin.getLogger().info("[VaultPostgres] Connected and listening on channel: " + channel);
                    }

                    org.postgresql.PGConnection pgConn = listenerConnection.unwrap(org.postgresql.PGConnection.class);
                    org.postgresql.PGNotification[] notifications = pgConn.getNotifications(1000);

                    if (notifications != null) {
                        for (org.postgresql.PGNotification notification : notifications) {
                            String payload = notification.getParameter();
                            if (payload != null && !payload.isEmpty()) {
                                handleSyncMessage(payload);
                            }
                        }
                    }
                } catch (SQLException e) {
                    if (running) {
                        plugin.getLogger().warning("[VaultPostgres] Listener connection error: " + e.getMessage() + ". Retrying in 5 seconds...");
                        closeListenerConnection();
                        try {
                            Thread.sleep(5000);
                        } catch (InterruptedException ignored) {
                            Thread.currentThread().interrupt();
                        }
                    }
                } catch (Exception e) {
                    if (running) {
                        plugin.getLogger().warning("[VaultPostgres] Unexpected error in listener: " + e.getMessage());
                    }
                }
            }
        }, "VaultX-Postgres-Listener");

        listenerThread.setDaemon(true);
        listenerThread.start();
    }

    private void handleSyncMessage(String message) {
        String[] parts = message.split(":", 4);
        if (parts.length >= 3) {
            String originServer = parts[0];
            if (originServer.equals(this.serverId)) {
                return; // Ignore messages published by self
            }

            if ("BANK_MEMBER_UPDATE".equals(parts[1])) {
                String[] memberParts = message.split(":");
                if (memberParts.length >= 5) {
                    try {
                        final String bankName = memberParts[2];
                        final UUID uuid = UUID.fromString(memberParts[3]);
                        final String role = memberParts[4];
                        if (failoverManager != null) {
                            net.milkbowl.vault.util.FoliaScheduler.runAsync(plugin, () -> {
                                if ("REMOVE".equals(role)) {
                                    failoverManager.removeBankMember(bankName, uuid);
                                } else {
                                    failoverManager.addBankMember(bankName, uuid, role);
                                }
                            });
                        }
                    } catch (Exception ignored) {}
                }
                return;
            }

            if ("BANK".equals(parts[1]) && parts.length >= 4) {
                try {
                    String bankName = parts[2];
                    double balance = Double.parseDouble(parts[3]);
                    org.bukkit.plugin.RegisteredServiceProvider<net.milkbowl.vault.economy.Economy> rsp = Bukkit
                            .getServicesManager().getRegistration(net.milkbowl.vault.economy.Economy.class);
                    if (rsp != null && rsp.getProvider() instanceof OptimizedEconomy) {
                        ((OptimizedEconomy) rsp.getProvider()).updateBankCacheFromRedis(bankName, balance);
                    }
                } catch (Exception ignored) {}
                return;
            }

            if ("FREEZE".equals(parts[1])) {
                try {
                    final UUID uuid = UUID.fromString(parts[2]);
                    final String reason = parts.length > 3 ? parts[3] : "Synchronized from PostgreSQL";
                    net.milkbowl.vault.util.FoliaScheduler.runSync(plugin, () -> {
                        if (net.milkbowl.vault.Vault.getFirewall() != null) {
                            net.milkbowl.vault.Vault.getFirewall().freezePlayerLocal(uuid, reason);
                        }
                    });
                } catch (Exception ignored) {}
                return;
            }

            if ("UNFREEZE".equals(parts[1])) {
                try {
                    final UUID uuid = UUID.fromString(parts[2]);
                    net.milkbowl.vault.util.FoliaScheduler.runSync(plugin, () -> {
                        if (net.milkbowl.vault.Vault.getFirewall() != null) {
                            net.milkbowl.vault.Vault.getFirewall().unfreezePlayerLocal(uuid);
                        }
                    });
                } catch (Exception ignored) {}
                return;
            }

            // Player balance update: serverId:uuid:currency:balance
            if (parts.length >= 4) {
                try {
                    UUID uuid = UUID.fromString(parts[1]);
                    String currency = parts[2];
                    double balance = Double.parseDouble(parts[3]);

                    org.bukkit.plugin.RegisteredServiceProvider<net.milkbowl.vault.economy.Economy> rsp = Bukkit
                            .getServicesManager().getRegistration(net.milkbowl.vault.economy.Economy.class);
                    if (rsp != null && rsp.getProvider() instanceof OptimizedEconomy) {
                        ((OptimizedEconomy) rsp.getProvider()).updateCacheFromRedis(uuid, currency, balance);
                    }
                } catch (Exception ignored) {}
            }
        }
    }

    public void publishSyncMessage(String message) {
        if (!running) return;
        executor.submit(() -> {
            if (failoverManager != null && failoverManager.getDbManager() != null && failoverManager.getDbManager().isPostgreSQL()) {
                try (Connection connection = failoverManager.getDbManager().acquireConnection();
                     PreparedStatement stmt = connection.prepareStatement("SELECT pg_notify(?, ?)")) {
                    stmt.setString(1, channel);
                    stmt.setString(2, message);
                    stmt.execute();
                } catch (SQLException e) {
                    plugin.getLogger().warning("[VaultPostgres] Failed to publish NOTIFY event: " + e.getMessage());
                }
                return;
            }
            // Reuse persistent publisher connection when local storage is not PostgreSQL
            try {
                if (publisherConnection == null || publisherConnection.isClosed()) {
                    publisherConnection = openDirectConnection();
                }
                try (PreparedStatement stmt = publisherConnection.prepareStatement("SELECT pg_notify(?, ?)")) {
                    stmt.setString(1, channel);
                    stmt.setString(2, message);
                    stmt.execute();
                }
            } catch (SQLException e) {
                closePublisherConnection();
                plugin.getLogger().warning("[VaultPostgres] Failed to publish NOTIFY event: " + e.getMessage());
            }
        });
    }

    public void updateBalance(UUID uuid, String currency, double balance) {
        String payload = serverId + ":" + uuid.toString() + ":" + (currency == null ? "default" : currency) + ":" + balance;
        publishSyncMessage(payload);
    }

    public void setBankBalance(String bankName, double balance) {
        String payload = serverId + ":BANK:" + bankName + ":" + balance;
        publishSyncMessage(payload);
    }

    public void freezePlayer(UUID uuid, String reason) {
        String payload = serverId + ":FREEZE:" + uuid.toString() + ":" + (reason == null ? "Frozen" : reason);
        publishSyncMessage(payload);
    }

    public void unfreezePlayer(UUID uuid) {
        String payload = serverId + ":UNFREEZE:" + uuid.toString();
        publishSyncMessage(payload);
    }

    private void closeListenerConnection() {
        Connection conn = listenerConnection;
        listenerConnection = null;
        if (conn != null) {
            try {
                conn.close();
            } catch (Exception ignored) {}
        }
    }

    private void closePublisherConnection() {
        Connection conn = publisherConnection;
        publisherConnection = null;
        if (conn != null) {
            try {
                conn.close();
            } catch (Exception ignored) {}
        }
    }

    public void close() {
        running = false;
        if (listenerThread != null) {
            listenerThread.interrupt();
        }
        closeListenerConnection();
        closePublisherConnection();
        executor.shutdownNow();
        if (instance == this) {
            instance = null;
        }
        plugin.getLogger().info("[VaultPostgres] PostgreSQL LISTEN/NOTIFY synchronization manager stopped.");
    }
}
