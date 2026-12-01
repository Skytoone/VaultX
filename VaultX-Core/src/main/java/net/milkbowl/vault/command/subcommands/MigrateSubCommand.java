package net.milkbowl.vault.command.subcommands;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.command.SubCommand;
import net.milkbowl.vault.command.VaultXCommand;
import net.milkbowl.vault.economy.OptimizedEconomy;
import net.milkbowl.vault.persistence.DatabaseConnectionManager;
import net.milkbowl.vault.redis.LocalFailoverManager;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Built-in migration assistant:
 * /vx migrate <sqlite-to-mysql|sqlite-to-postgres|essentials|playerpoints> [targetCurrency]
 */
public class MigrateSubCommand implements SubCommand {

    private final VaultXCommand parent;

    public MigrateSubCommand(VaultXCommand parent) {
        this.parent = parent;
    }

    @Override
    public String getName() {
        return "migrate";
    }

    @Override
    public List<String> getAliases() {
        return Collections.singletonList("import");
    }

    @Override
    public String getPermission() {
        return "vault.admin";
    }

    @Override
    public boolean execute(CommandSender sender, String label, String[] args) {
        if (!sender.hasPermission("vault.admin")) {
            sender.sendMessage(parent.getMsg("general.no-permission", "&cYou do not have permission to use this command!"));
            return true;
        }
        if (args.length < 2) {
            sender.sendMessage(parent.getMsg("commands.migrate.usage",
                    "&cUsage: /vaultx migrate <sqlite-to-mysql|sqlite-to-postgres|essentials|playerpoints> [currency]"));
            return true;
        }

        String mode = args[1].toLowerCase();
        String targetCurrency = args.length >= 3 ? args[2].toLowerCase() : ("playerpoints".equals(mode) ? "points" : "default");

        sender.sendMessage(parent.getMsg("commands.migrate.started",
                "&e&l[VaultX Migration] &eStarting migration &f%type%&e in the background...")
                .replace("%type%", mode));

        long startMs = System.currentTimeMillis();
        parent.runAsync(() -> {
            try {
                int migrated;
                switch (mode) {
                    case "sqlite-to-mysql" -> migrated = migrateSqliteToRemote(true);
                    case "sqlite-to-postgres", "sqlite-to-postgresql" -> migrated = migrateSqliteToRemote(false);
                    case "essentials", "essentialsx" -> migrated = migrateEssentials(targetCurrency);
                    case "playerpoints" -> migrated = migratePlayerPoints(targetCurrency);
                    default -> {
                        parent.runSync(() -> sender.sendMessage(parent.getMsg("commands.migrate.usage",
                                "&cUsage: /vaultx migrate <sqlite-to-mysql|sqlite-to-postgres|essentials|playerpoints> [currency]")));
                        return;
                    }
                }
                long elapsed = System.currentTimeMillis() - startMs;
                final int total = migrated;
                parent.runSync(() -> sender.sendMessage(parent.getMsg("commands.migrate.completed",
                        "&a&l✔ [VaultX Migration] &aMigration &e%type% &acomplete! (&f%count% &arecords migrated in &f%ms%ms&a)")
                        .replace("%type%", mode)
                        .replace("%count%", String.valueOf(total))
                        .replace("%ms%", String.valueOf(elapsed))));
            } catch (Exception e) {
                final String err = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                parent.runSync(() -> sender.sendMessage(parent.getMsg("commands.migrate.failed",
                        "&c&l❌ [VaultX Migration] &cMigration failed: %error%")
                        .replace("%error%", err)));
            }
        });
        return true;
    }

    private int migrateSqliteToRemote(boolean expectMySQL) throws Exception {
        LocalFailoverManager fm = Vault.getFailoverManager();
        if (fm == null || fm.getDbManager() == null) {
            throw new IllegalStateException("VaultX database manager is not initialized.");
        }
        DatabaseConnectionManager targetDb = fm.getDbManager();
        if (expectMySQL && !targetDb.isMySQL()) {
            throw new IllegalStateException("Configure storage.type: 'mysql' or 'mariadb' in config.yml before running sqlite-to-mysql.");
        }
        if (!expectMySQL && !targetDb.isPostgreSQL()) {
            throw new IllegalStateException("Configure storage.type: 'postgresql' in config.yml before running sqlite-to-postgres.");
        }

        File sqliteFile = new File(parent.getPlugin().getDataFolder(), "failover.db");
        if (!sqliteFile.exists()) {
            throw new IllegalStateException("Source SQLite database not found: " + sqliteFile.getAbsolutePath());
        }

        Class.forName("org.sqlite.JDBC");
        int count = 0;
        try (Connection src = DriverManager.getConnection("jdbc:sqlite:" + sqliteFile.getAbsolutePath())) {
            // 1. Custom & default balances
            count += copyTable(src, "SELECT uuid, currency, balance, last_updated FROM custom_currency_balances", rs -> {
                fm.saveCustomCurrencyBalance(UUID.fromString(rs.getString("uuid")), rs.getString("currency"), rs.getDouble("balance"), rs.getLong("last_updated"));
            });
            // 2. Local banks
            count += copyTable(src, "SELECT name, balance FROM local_banks", rs -> {
                fm.saveBankBalance(rs.getString("name"), rs.getDouble("balance"));
            });
            // 3. Bank accounts & members
            count += copyTable(src, "SELECT name, owner_uuid FROM bank_accounts", rs -> {
                fm.createBankAccount(rs.getString("name"), UUID.fromString(rs.getString("owner_uuid")));
            });
            count += copyTable(src, "SELECT bank_name, uuid, role FROM bank_members", rs -> {
                fm.addBankMember(rs.getString("bank_name"), UUID.fromString(rs.getString("uuid")), rs.getString("role"));
            });
            // 4. Crypto wallets
            count += copyTable(src, "SELECT uuid, crypto_name, balance FROM crypto_wallets", rs -> {
                fm.saveCryptoWallet(UUID.fromString(rs.getString("uuid")), rs.getString("crypto_name"), rs.getDouble("balance"));
            });
            // 5. Dirty balances
            count += copyTable(src, "SELECT uuid, amount FROM dirty_balances", rs -> {
                fm.saveDirtyBalance(UUID.fromString(rs.getString("uuid")), rs.getDouble("amount"));
            });
            // 6. Discord links
            count += copyTable(src, "SELECT uuid, discord_tag FROM discord_accounts", rs -> {
                fm.saveDiscordLink(UUID.fromString(rs.getString("uuid")), rs.getString("discord_tag"));
            });
        }
        return count;
    }

    @FunctionalInterface
    private interface RowConsumer {
        void accept(ResultSet rs) throws Exception;
    }

    private int copyTable(Connection src, String query, RowConsumer consumer) {
        int copied = 0;
        try (Statement st = src.createStatement(); ResultSet rs = st.executeQuery(query)) {
            while (rs.next()) {
                try {
                    consumer.accept(rs);
                    copied++;
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {
            // Table may not exist in older SQLite file; skip gracefully
        }
        return copied;
    }

    private int migrateEssentials(String targetCurrency) throws Exception {
        File pluginsDir = parent.getPlugin().getDataFolder().getParentFile();
        File userdataDir = new File(new File(pluginsDir, "Essentials"), "userdata");
        if (!userdataDir.exists() || !userdataDir.isDirectory()) {
            throw new IllegalStateException("Essentials userdata folder not found: " + userdataDir.getAbsolutePath());
        }
        File[] files = userdataDir.listFiles((dir, name) -> name.endsWith(".yml"));
        if (files == null || files.length == 0) {
            return 0;
        }

        LocalFailoverManager fm = Vault.getFailoverManager();
        OptimizedEconomy primary = Vault.getPrimaryEconomy();
        int count = 0;
        for (File file : files) {
            String baseName = file.getName().substring(0, file.getName().length() - 4);
            UUID uuid;
            try {
                uuid = UUID.fromString(baseName);
            } catch (IllegalArgumentException ignored) {
                continue;
            }
            YamlConfiguration cfg = YamlConfiguration.loadConfiguration(file);
            if (!cfg.contains("money")) continue;
            double money;
            try {
                money = Double.parseDouble(String.valueOf(cfg.get("money")));
            } catch (NumberFormatException ignored) {
                continue;
            }
            if (Double.isNaN(money) || Double.isInfinite(money) || money < 0) continue;

            String lastName = cfg.getString("last-account-name");
            if (lastName != null && !lastName.isEmpty() && fm != null) {
                fm.saveUuidCache(lastName, uuid);
            }
            if (primary != null) {
                OfflinePlayer op = Bukkit.getOfflinePlayer(uuid);
                primary.setCurrencyBalance(op, targetCurrency, money);
            } else if (fm != null) {
                fm.saveCustomCurrencyBalance(uuid, targetCurrency, money);
            }
            count++;
        }
        return count;
    }

    private int migratePlayerPoints(String targetCurrency) throws Exception {
        File pluginsDir = parent.getPlugin().getDataFolder().getParentFile();
        File ppDb = new File(new File(pluginsDir, "PlayerPoints"), "storage.db");
        if (!ppDb.exists()) {
            throw new IllegalStateException("PlayerPoints SQLite file not found: " + ppDb.getAbsolutePath());
        }

        LocalFailoverManager fm = Vault.getFailoverManager();
        OptimizedEconomy primary = Vault.getPrimaryEconomy();
        Class.forName("org.sqlite.JDBC");
        int count = 0;
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + ppDb.getAbsolutePath());
             PreparedStatement ps = conn.prepareStatement("SELECT uuid, points FROM playerpoints_points");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                try {
                    UUID uuid = UUID.fromString(rs.getString("uuid"));
                    double points = rs.getDouble("points");
                    if (points < 0 || Double.isNaN(points)) continue;
                    if (primary != null) {
                        primary.setCurrencyBalance(Bukkit.getOfflinePlayer(uuid), targetCurrency, points);
                    } else if (fm != null) {
                        fm.saveCustomCurrencyBalance(uuid, targetCurrency, points);
                    }
                    count++;
                } catch (Exception ignored) {}
            }
        }
        return count;
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String label, String[] args) {
        if (!sender.hasPermission("vault.admin")) return Collections.emptyList();
        if (args.length == 2) {
            return Arrays.asList("sqlite-to-mysql", "sqlite-to-postgres", "essentials", "playerpoints")
                    .stream().filter(s -> s.startsWith(args[1].toLowerCase())).collect(Collectors.toList());
        }
        if (args.length == 3) {
            return Arrays.asList("default", "points", "gems", "tokens")
                    .stream().filter(s -> s.startsWith(args[2].toLowerCase())).collect(Collectors.toList());
        }
        return Collections.emptyList();
    }
}
