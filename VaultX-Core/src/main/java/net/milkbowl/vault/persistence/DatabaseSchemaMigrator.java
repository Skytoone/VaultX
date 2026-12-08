package net.milkbowl.vault.persistence;

import org.bukkit.plugin.Plugin;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

public class DatabaseSchemaMigrator {

    private final DatabaseConnectionManager dbManager;

    public DatabaseSchemaMigrator(DatabaseConnectionManager dbManager) {
        this.dbManager = dbManager;
    }

    public void initDatabase() {
        Plugin plugin = dbManager.getPlugin();
        boolean isMySQL = dbManager.isMySQL();
        boolean isPostgreSQL = dbManager.isPostgreSQL();

        dbManager.executeDatabaseOperation(conn -> {
            try (Statement stmt = conn.createStatement()) {
                String autoIncrementKey = isMySQL ? "BIGINT PRIMARY KEY AUTO_INCREMENT" : (isPostgreSQL ? "BIGSERIAL PRIMARY KEY" : "INTEGER PRIMARY KEY AUTOINCREMENT");
                String bigintType = (isMySQL || isPostgreSQL) ? "BIGINT" : "LONG";
                String doubleType = isPostgreSQL ? "DOUBLE PRECISION" : "DOUBLE";

                stmt.execute("CREATE TABLE IF NOT EXISTS pending_syncs (" +
                        "id " + autoIncrementKey + ", " +
                        "uuid VARCHAR(36) NOT NULL, " +
                        "currency VARCHAR(32) NOT NULL, " +
                        "balance " + doubleType + " NOT NULL, " +
                        "timestamp " + bigintType + " NOT NULL)");

                stmt.execute("CREATE TABLE IF NOT EXISTS local_banks (" +
                        "name VARCHAR(64) PRIMARY KEY, " +
                        "balance " + doubleType + " NOT NULL)");

                stmt.execute("CREATE TABLE IF NOT EXISTS security_audits (" +
                        "id " + autoIncrementKey + ", " +
                        "timestamp " + bigintType + " NOT NULL, " +
                        "uuid VARCHAR(36), " +
                        "name VARCHAR(64), " +
                        "amount " + doubleType + ", " +
                        "action VARCHAR(32), " +
                        "details TEXT)");

                stmt.execute("CREATE TABLE IF NOT EXISTS custom_currency_balances (" +
                        "uuid VARCHAR(36) NOT NULL, " +
                        "currency VARCHAR(32) NOT NULL, " +
                        "balance " + doubleType + " NOT NULL, " +
                        "last_updated " + bigintType + " NOT NULL DEFAULT 0, " +
                        "PRIMARY KEY (uuid, currency))");

                stmt.execute("CREATE TABLE IF NOT EXISTS player_transactions (" +
                        "id " + autoIncrementKey + ", " +
                        "timestamp " + bigintType + " NOT NULL, " +
                        "uuid VARCHAR(36) NOT NULL, " +
                        "type VARCHAR(32) NOT NULL, " +
                        "currency VARCHAR(32) NOT NULL, " +
                        "amount " + doubleType + " NOT NULL, " +
                        "other_party VARCHAR(64), " +
                        "category VARCHAR(32) NOT NULL DEFAULT 'OTHER')");

                stmt.execute("CREATE TABLE IF NOT EXISTS daily_analytics (" +
                        "day_timestamp " + bigintType + " NOT NULL, " +
                        "currency VARCHAR(32) NOT NULL, " +
                        "category VARCHAR(32) NOT NULL, " +
                        "amount_created " + doubleType + " NOT NULL, " +
                        "amount_destroyed " + doubleType + " NOT NULL, " +
                        "PRIMARY KEY (day_timestamp, currency, category))");

                stmt.execute("CREATE TABLE IF NOT EXISTS pending_webhooks (" +
                        "id " + autoIncrementKey + ", " +
                        "payload TEXT NOT NULL, " +
                        "attempts INT NOT NULL, " +
                        "next_retry " + bigintType + " NOT NULL)");

                stmt.execute("CREATE TABLE IF NOT EXISTS local_escrows (" +
                        "id VARCHAR(36) PRIMARY KEY, " +
                        "sender VARCHAR(36) NOT NULL, " +
                        "receiver VARCHAR(36) NOT NULL, " +
                        "amount " + doubleType + " NOT NULL, " +
                        "currency VARCHAR(32) NOT NULL, " +
                        "status VARCHAR(16) NOT NULL, " +
                        "timeout_at " + bigintType + " NOT NULL)");

                stmt.execute("CREATE TABLE IF NOT EXISTS exchange_rates (" +
                        "currency VARCHAR(32) PRIMARY KEY, " +
                        "rate " + doubleType + " NOT NULL, " +
                        "last_updated " + bigintType + " NOT NULL)");

                stmt.execute("CREATE TABLE IF NOT EXISTS bank_accounts (" +
                        "name VARCHAR(64) PRIMARY KEY, " +
                        "owner_uuid VARCHAR(36) NOT NULL, " +
                        "created_at " + bigintType + " NOT NULL)");

                stmt.execute("CREATE TABLE IF NOT EXISTS bank_members (" +
                        "bank_name VARCHAR(64) NOT NULL, " +
                        "uuid VARCHAR(36) NOT NULL, " +
                        "role VARCHAR(16) NOT NULL, " +
                        "PRIMARY KEY (bank_name, uuid))");

                stmt.execute("CREATE TABLE IF NOT EXISTS player_mailbox (" +
                        "id " + autoIncrementKey + ", " +
                        "uuid VARCHAR(36) NOT NULL, " +
                        "sender_name VARCHAR(64), " +
                        "message TEXT, " +
                        "amount " + doubleType + " NOT NULL, " +
                        "currency VARCHAR(32) NOT NULL, " +
                        "status VARCHAR(16) NOT NULL, " +
                        "timestamp " + bigintType + " NOT NULL)");

                stmt.execute("CREATE TABLE IF NOT EXISTS economic_settings (" +
                        "key_name VARCHAR(64) PRIMARY KEY, " +
                        "val VARCHAR(128) NOT NULL)");

                stmt.execute("CREATE TABLE IF NOT EXISTS vaultx_gifts (" +
                        "gift_id VARCHAR(36) PRIMARY KEY, " +
                        "sender_uuid VARCHAR(36) NOT NULL, " +
                        "sender_name VARCHAR(64), " +
                        "recipient_uuid VARCHAR(36), " +
                        "recipient_name VARCHAR(64), " +
                        "currency VARCHAR(32) NOT NULL, " +
                        "amount " + doubleType + " NOT NULL, " +
                        "note TEXT, " +
                        "created_at " + bigintType + " NOT NULL)");

                stmt.execute("CREATE TABLE IF NOT EXISTS vaultx_orderbook (" +
                        "order_id VARCHAR(36) PRIMARY KEY, " +
                        "seller_uuid VARCHAR(36) NOT NULL, " +
                        "seller_name VARCHAR(64), " +
                        "sell_currency VARCHAR(32) NOT NULL, " +
                        "sell_amount " + doubleType + " NOT NULL, " +
                        "buy_currency VARCHAR(32) NOT NULL, " +
                        "buy_amount " + doubleType + " NOT NULL, " +
                        "created_at " + bigintType + " NOT NULL)");

                stmt.execute("CREATE TABLE IF NOT EXISTS vaultx_lottery_tickets (" +
                        "player_uuid VARCHAR(36) PRIMARY KEY, " +
                        "player_name VARCHAR(64), " +
                        "ticket_count INT NOT NULL, " +
                        "contributed_pot " + doubleType + " NOT NULL)");

                stmt.execute("CREATE TABLE IF NOT EXISTS vaultx_pay_toggle (" +
                        "uuid VARCHAR(36) PRIMARY KEY)");

                stmt.execute("CREATE TABLE IF NOT EXISTS player_stocks (" +
                        "uuid VARCHAR(36) NOT NULL, " +
                        "commodity VARCHAR(32) NOT NULL, " +
                        "shares " + doubleType + " NOT NULL, " +
                        "PRIMARY KEY (uuid, commodity))");

                stmt.execute("CREATE TABLE IF NOT EXISTS commodity_prices (" +
                        "commodity VARCHAR(32) PRIMARY KEY, " +
                        "price " + doubleType + " NOT NULL, " +
                        "last_updated " + bigintType + " NOT NULL)");

                stmt.execute("CREATE TABLE IF NOT EXISTS active_checks (" +
                        "id VARCHAR(36) PRIMARY KEY, " +
                        "amount " + doubleType + " NOT NULL, " +
                        "currency VARCHAR(32) NOT NULL, " +
                        "creator_uuid VARCHAR(36) NOT NULL, " +
                        "status VARCHAR(16) NOT NULL, " +
                        "created_at " + bigintType + " NOT NULL DEFAULT 0)");

                stmt.execute("CREATE TABLE IF NOT EXISTS bank_loans (" +
                        "id VARCHAR(36) PRIMARY KEY, " +
                        "borrower VARCHAR(36) NOT NULL, " +
                        "bank_name VARCHAR(64) NOT NULL, " +
                        "principal " + doubleType + " NOT NULL, " +
                        "remaining " + doubleType + " NOT NULL, " +
                        "interest_rate " + doubleType + " NOT NULL, " +
                        "next_billing " + bigintType + " NOT NULL, " +
                        "status VARCHAR(16) NOT NULL)");

                stmt.execute("CREATE TABLE IF NOT EXISTS player_debts (" +
                        "uuid VARCHAR(36) PRIMARY KEY, " +
                        "amount " + doubleType + " NOT NULL)");

                stmt.execute("CREATE TABLE IF NOT EXISTS player_subscriptions (" +
                        "id VARCHAR(36) PRIMARY KEY, " +
                        "subscriber VARCHAR(36) NOT NULL, " +
                        "target_type VARCHAR(16) NOT NULL, " +
                        "target VARCHAR(64) NOT NULL, " +
                        "amount " + doubleType + " NOT NULL, " +
                        "currency VARCHAR(32) NOT NULL, " +
                        "interval_hours INT NOT NULL, " +
                        "last_billing " + bigintType + " NOT NULL, " +
                        "next_billing " + bigintType + " NOT NULL, " +
                        "status VARCHAR(16) NOT NULL, " +
                        "created_at " + bigintType + " NOT NULL)");

                stmt.execute("CREATE TABLE IF NOT EXISTS local_uuid_cache (" +
                        "name VARCHAR(64) PRIMARY KEY, " +
                        "uuid VARCHAR(36) NOT NULL, " +
                        "last_updated " + bigintType + " NOT NULL)");

                stmt.execute("CREATE TABLE IF NOT EXISTS discord_accounts (" +
                        "uuid VARCHAR(36) PRIMARY KEY, " +
                        "discord_tag VARCHAR(64) NOT NULL)");

                stmt.execute("CREATE TABLE IF NOT EXISTS economy_snapshots (" +
                        "snapshot_id VARCHAR(64) PRIMARY KEY, " +
                        "label VARCHAR(128) NOT NULL, " +
                        "timestamp " + bigintType + " NOT NULL, " +
                        "total_accounts INT NOT NULL, " +
                        "total_net_worth " + doubleType + " NOT NULL)");

                stmt.execute("CREATE TABLE IF NOT EXISTS snapshot_balances (" +
                        "snapshot_id VARCHAR(64) NOT NULL, " +
                        "uuid VARCHAR(36) NOT NULL, " +
                        "currency VARCHAR(32) NOT NULL, " +
                        "balance " + doubleType + " NOT NULL, " +
                        "PRIMARY KEY (snapshot_id, uuid, currency))");

                stmt.execute("CREATE TABLE IF NOT EXISTS crypto_wallets (" +
                        "uuid VARCHAR(36) NOT NULL, " +
                        "crypto_name VARCHAR(32) NOT NULL, " +
                        "balance " + doubleType + " NOT NULL, " +
                        "PRIMARY KEY (uuid, crypto_name))");

                stmt.execute("CREATE TABLE IF NOT EXISTS local_auctions (" +
                        "auction_id VARCHAR(64) PRIMARY KEY, " +
                        "seller_uuid VARCHAR(36) NOT NULL, " +
                        "item_data TEXT NOT NULL, " +
                        "currency VARCHAR(32) NOT NULL, " +
                        "starting_price " + doubleType + " NOT NULL, " +
                        "current_bid " + doubleType + " NOT NULL, " +
                        "highest_bidder_uuid VARCHAR(36), " +
                        "duration_ms " + bigintType + " NOT NULL, " +
                        "expires_at_ms " + bigintType + " NOT NULL, " +
                        "is_closed INT NOT NULL)");

                stmt.execute("CREATE TABLE IF NOT EXISTS local_pending_auction_items (" +
                        "id INTEGER PRIMARY KEY " + ((!isMySQL && !isPostgreSQL) ? "AUTOINCREMENT" : (isPostgreSQL ? "GENERATED ALWAYS AS IDENTITY" : "AUTO_INCREMENT")) + ", " +
                        "uuid VARCHAR(36) NOT NULL, " +
                        "item_data TEXT NOT NULL)");

                stmt.execute("CREATE TABLE IF NOT EXISTS local_stakes (" +
                        "deposit_id VARCHAR(64) PRIMARY KEY, " +
                        "player_uuid VARCHAR(36) NOT NULL, " +
                        "currency VARCHAR(32) NOT NULL, " +
                        "principal " + doubleType + " NOT NULL, " +
                        "interest_rate " + doubleType + " NOT NULL, " +
                        "staked_at_ms " + bigintType + " NOT NULL, " +
                        "lock_period_ms " + bigintType + " NOT NULL, " +
                        "is_matured INT NOT NULL, " +
                        "is_claimed INT NOT NULL)");

                stmt.execute("CREATE TABLE IF NOT EXISTS local_credit_accounts (" +
                        "uuid VARCHAR(36) NOT NULL, " +
                        "currency VARCHAR(32) NOT NULL, " +
                        "overdraft_limit " + doubleType + " NOT NULL, " +
                        "current_used_credit " + doubleType + " NOT NULL, " +
                        "credit_score INT NOT NULL, " +
                        "is_frozen INT NOT NULL, " +
                        "PRIMARY KEY (uuid, currency))");

                stmt.execute("CREATE TABLE IF NOT EXISTS dirty_balances (" +
                        "uuid VARCHAR(36) PRIMARY KEY, " +
                        "amount " + doubleType + " NOT NULL)");

                // Enterprise banking tables (MultiSig, AMM, Smart Contracts, Standing Orders, Loyalty)
                stmt.execute("CREATE TABLE IF NOT EXISTS multisig_accounts (" +
                        "account_id VARCHAR(64) PRIMARY KEY, " +
                        "name VARCHAR(128) NOT NULL, " +
                        "currency VARCHAR(32) NOT NULL, " +
                        "balance " + doubleType + " NOT NULL, " +
                        "required_signatures INT NOT NULL, " +
                        "members_csv TEXT NOT NULL)");

                stmt.execute("CREATE TABLE IF NOT EXISTS multisig_transactions (" +
                        "tx_id VARCHAR(64) PRIMARY KEY, " +
                        "account_id VARCHAR(64) NOT NULL, " +
                        "requester_uuid VARCHAR(36) NOT NULL, " +
                        "target_uuid VARCHAR(36) NOT NULL, " +
                        "amount " + doubleType + " NOT NULL, " +
                        "currency VARCHAR(32) NOT NULL, " +
                        "signers_csv TEXT NOT NULL, " +
                        "required_signatures INT NOT NULL, " +
                        "expires_at " + bigintType + " NOT NULL, " +
                        "status VARCHAR(16) NOT NULL)");

                stmt.execute("CREATE TABLE IF NOT EXISTS amm_pools (" +
                        "pool_id VARCHAR(128) PRIMARY KEY, " +
                        "base_currency VARCHAR(32) NOT NULL, " +
                        "target_currency VARCHAR(32) NOT NULL, " +
                        "base_reserve " + doubleType + " NOT NULL, " +
                        "target_reserve " + doubleType + " NOT NULL, " +
                        "fee_percentage " + doubleType + " NOT NULL)");

                stmt.execute("CREATE TABLE IF NOT EXISTS smart_contracts (" +
                        "contract_id VARCHAR(64) PRIMARY KEY, " +
                        "creator_uuid VARCHAR(36) NOT NULL, " +
                        "target_uuid VARCHAR(36), " +
                        "contract_type VARCHAR(16) NOT NULL, " +
                        "locked_amount " + doubleType + " NOT NULL, " +
                        "currency VARCHAR(32) NOT NULL, " +
                        "expires_at " + bigintType + " NOT NULL, " +
                        "status VARCHAR(16) NOT NULL)");

                stmt.execute("CREATE TABLE IF NOT EXISTS standing_orders (" +
                        "order_id VARCHAR(64) PRIMARY KEY, " +
                        "payer_uuid VARCHAR(36) NOT NULL, " +
                        "payee_uuid VARCHAR(36) NOT NULL, " +
                        "amount " + doubleType + " NOT NULL, " +
                        "currency VARCHAR(32) NOT NULL, " +
                        "interval_seconds " + bigintType + " NOT NULL, " +
                        "next_payment_time " + bigintType + " NOT NULL, " +
                        "status VARCHAR(32) NOT NULL, " +
                        "consecutive_failures INT NOT NULL)");

                stmt.execute("CREATE TABLE IF NOT EXISTS loyalty_profiles (" +
                        "uuid VARCHAR(36) PRIMARY KEY, " +
                        "total_spent " + doubleType + " NOT NULL, " +
                        "loyalty_points " + doubleType + " NOT NULL)");

                stmt.execute("CREATE TABLE IF NOT EXISTS player_transfers (" +
                        "id " + autoIncrementKey + ", " +
                        "timestamp " + bigintType + " NOT NULL, " +
                        "sender_uuid VARCHAR(36) NOT NULL, " +
                        "receiver_uuid VARCHAR(36) NOT NULL, " +
                        "currency VARCHAR(32) NOT NULL, " +
                        "amount " + doubleType + " NOT NULL, " +
                        "source VARCHAR(32) NOT NULL)");

                stmt.execute("CREATE TABLE IF NOT EXISTS player_corporations (" +
                        "corp_id VARCHAR(64) PRIMARY KEY, " +
                        "name VARCHAR(64) NOT NULL, " +
                        "ceo_uuid VARCHAR(36) NOT NULL, " +
                        "treasury_balance " + doubleType + " NOT NULL, " +
                        "currency VARCHAR(32) NOT NULL, " +
                        "tax_rate_percent " + doubleType + " NOT NULL, " +
                        "created_at " + bigintType + " NOT NULL)");

                stmt.execute("CREATE TABLE IF NOT EXISTS corporation_members (" +
                        "corp_id VARCHAR(64) NOT NULL, " +
                        "player_uuid VARCHAR(36) NOT NULL, " +
                        "role VARCHAR(16) NOT NULL, " +
                        "salary " + doubleType + " NOT NULL, " +
                        "joined_at " + bigintType + " NOT NULL, " +
                        "PRIMARY KEY (corp_id, player_uuid))");

                try {
                    stmt.execute("ALTER TABLE active_checks ADD COLUMN created_at " + bigintType + " NOT NULL DEFAULT 0");
                } catch (SQLException ignored) {}

                try {
                    stmt.execute("ALTER TABLE custom_currency_balances ADD COLUMN last_updated " + bigintType + " NOT NULL DEFAULT 0");
                } catch (SQLException ignored) {}

                try {
                    stmt.execute("ALTER TABLE player_transactions ADD COLUMN category VARCHAR(32) NOT NULL DEFAULT 'OTHER'");
                } catch (SQLException ignored) {}

                if (isMySQL) {
                    createIndexMySQL(conn, plugin, "corporation_members", "idx_corporation_members_player", "player_uuid");
                    createIndexMySQL(conn, plugin, "player_transfers", "idx_player_transfers_sender_ts", "sender_uuid, timestamp");
                    createIndexMySQL(conn, plugin, "player_transfers", "idx_player_transfers_receiver_ts", "receiver_uuid, timestamp");
                    createIndexMySQL(conn, plugin, "custom_currency_balances", "idx_custom_currency_balances_curr_bal", "currency, balance DESC");
                    createIndexMySQL(conn, plugin, "custom_currency_balances", "idx_custom_currency_balances_updated", "last_updated");
                    createIndexMySQL(conn, plugin, "player_stocks", "idx_player_stocks_commodity", "commodity");
                    createIndexMySQL(conn, plugin, "local_escrows", "idx_local_escrows_receiver", "receiver");
                    createIndexMySQL(conn, plugin, "player_transactions", "idx_player_transactions_curr_ts", "currency, timestamp");
                    createIndexMySQL(conn, plugin, "player_transactions", "idx_player_transactions_uuid_id", "uuid, id");
                    createIndexMySQL(conn, plugin, "player_transactions", "idx_player_transactions_timestamp", "timestamp");
                    createIndexMySQL(conn, plugin, "security_audits", "idx_security_audits_uuid_id", "uuid, id");
                    createIndexMySQL(conn, plugin, "security_audits", "idx_security_audits_timestamp", "timestamp");
                    createIndexMySQL(conn, plugin, "player_mailbox", "idx_player_mailbox_uuid_status", "uuid, status");
                    createIndexMySQL(conn, plugin, "bank_members", "idx_bank_members_uuid", "uuid");
                    createIndexMySQL(conn, plugin, "local_escrows", "idx_local_escrows_actors", "sender, receiver");
                    createIndexMySQL(conn, plugin, "local_escrows", "idx_local_escrows_timeout", "status, timeout_at");
                    createIndexMySQL(conn, plugin, "pending_webhooks", "idx_pending_webhooks_retry", "next_retry");
                    createIndexMySQL(conn, plugin, "player_subscriptions", "idx_player_subscriptions_subscriber", "subscriber");
                    createIndexMySQL(conn, plugin, "local_uuid_cache", "idx_local_uuid_cache_uuid", "uuid");
                } else {
                    try {
                        stmt.execute("CREATE INDEX IF NOT EXISTS idx_player_transactions_uuid_id ON player_transactions (uuid, id)");
                    } catch (SQLException e) {
                        plugin.getLogger().warning("[Vault Failover] Could not create index on player_transactions: " + e.getMessage());
                    }
                    try {
                        stmt.execute("CREATE INDEX IF NOT EXISTS idx_player_transactions_timestamp ON player_transactions (timestamp)");
                    } catch (SQLException e) {
                        plugin.getLogger().warning("[Vault Failover] Could not create timestamp index on player_transactions: " + e.getMessage());
                    }
                    try {
                        stmt.execute("CREATE INDEX IF NOT EXISTS idx_security_audits_uuid_id ON security_audits (uuid, id)");
                    } catch (SQLException e) {
                        plugin.getLogger().warning("[Vault Failover] Could not create index on security_audits: " + e.getMessage());
                    }
                    try {
                        stmt.execute("CREATE INDEX IF NOT EXISTS idx_security_audits_timestamp ON security_audits (timestamp)");
                    } catch (SQLException e) {
                        plugin.getLogger().warning("[Vault Failover] Could not create timestamp index on security_audits: " + e.getMessage());
                    }
                    try {
                        stmt.execute("CREATE INDEX IF NOT EXISTS idx_player_mailbox_uuid_status ON player_mailbox (uuid, status)");
                    } catch (SQLException e) {
                        plugin.getLogger().warning("[Vault Failover] Could not create index on player_mailbox: " + e.getMessage());
                    }
                    try {
                        stmt.execute("CREATE INDEX IF NOT EXISTS idx_bank_members_uuid ON bank_members (uuid)");
                    } catch (SQLException e) {
                        plugin.getLogger().warning("[Vault Failover] Could not create index on bank_members: " + e.getMessage());
                    }
                    try {
                        stmt.execute("CREATE INDEX IF NOT EXISTS idx_local_escrows_actors ON local_escrows (sender, receiver)");
                    } catch (SQLException e) {
                        plugin.getLogger().warning("[Vault Failover] Could not create index on local_escrows: " + e.getMessage());
                    }
                    try {
                        stmt.execute("CREATE INDEX IF NOT EXISTS idx_local_escrows_timeout ON local_escrows (status, timeout_at)");
                    } catch (SQLException e) {
                        plugin.getLogger().warning("[Vault Failover] Could not create index on local_escrows: " + e.getMessage());
                    }
                    try {
                        stmt.execute("CREATE INDEX IF NOT EXISTS idx_pending_webhooks_retry ON pending_webhooks (next_retry)");
                    } catch (SQLException e) {
                        plugin.getLogger().warning("[Vault Failover] Could not create index on pending_webhooks: " + e.getMessage());
                    }
                    try {
                        stmt.execute("CREATE INDEX IF NOT EXISTS idx_player_subscriptions_subscriber ON player_subscriptions (subscriber)");
                    } catch (SQLException e) {
                        plugin.getLogger().warning("[Vault Failover] Could not create index on player_subscriptions: " + e.getMessage());
                    }
                    try {
                        stmt.execute("CREATE INDEX IF NOT EXISTS idx_local_uuid_cache_uuid ON local_uuid_cache (uuid)");
                    } catch (SQLException e) {
                        plugin.getLogger().warning("[Vault Failover] Could not create index on local_uuid_cache: " + e.getMessage());
                    }
                    try {
                        stmt.execute("CREATE INDEX IF NOT EXISTS idx_custom_currency_balances_curr_bal ON custom_currency_balances (currency, balance DESC)");
                    } catch (SQLException e) {
                        plugin.getLogger().warning("[Vault Failover] Could not create currency/balance index on custom_currency_balances: " + e.getMessage());
                    }
                    try {
                        stmt.execute("CREATE INDEX IF NOT EXISTS idx_custom_currency_balances_updated ON custom_currency_balances (last_updated)");
                    } catch (SQLException e) {
                        plugin.getLogger().warning("[Vault Failover] Could not create last_updated index on custom_currency_balances: " + e.getMessage());
                    }
                    try {
                        stmt.execute("CREATE INDEX IF NOT EXISTS idx_player_stocks_commodity ON player_stocks (commodity)");
                    } catch (SQLException e) {
                        plugin.getLogger().warning("[Vault Failover] Could not create commodity index on player_stocks: " + e.getMessage());
                    }
                    try {
                        stmt.execute("CREATE INDEX IF NOT EXISTS idx_local_escrows_receiver ON local_escrows (receiver)");
                    } catch (SQLException e) {
                        plugin.getLogger().warning("[Vault Failover] Could not create receiver index on local_escrows: " + e.getMessage());
                    }
                    try {
                        stmt.execute("CREATE INDEX IF NOT EXISTS idx_player_transactions_curr_ts ON player_transactions (currency, timestamp)");
                    } catch (SQLException e) {
                        plugin.getLogger().warning("[Vault Failover] Could not create currency/timestamp index on player_transactions: " + e.getMessage());
                    }
                    try {
                        stmt.execute("CREATE INDEX IF NOT EXISTS idx_player_transfers_sender_ts ON player_transfers (sender_uuid, timestamp)");
                    } catch (SQLException e) {
                        plugin.getLogger().warning("[Vault Failover] Could not create sender index on player_transfers: " + e.getMessage());
                    }
                    try {
                        stmt.execute("CREATE INDEX IF NOT EXISTS idx_player_transfers_receiver_ts ON player_transfers (receiver_uuid, timestamp)");
                    } catch (SQLException e) {
                        plugin.getLogger().warning("[Vault Failover] Could not create receiver index on player_transfers: " + e.getMessage());
                    }
                    try {
                        stmt.execute("CREATE INDEX IF NOT EXISTS idx_corporation_members_player ON corporation_members (player_uuid)");
                    } catch (SQLException e) {
                        plugin.getLogger().warning("[Vault Failover] Could not create player index on corporation_members: " + e.getMessage());
                    }
                }
            }
        }, "Failed to initialize database");
    }

    private void createIndexMySQL(Connection conn, Plugin plugin, String tableName, String indexName, String columns) {
        String checkQuery = "SELECT 1 FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = ? AND index_name = ? LIMIT 1";
        try (PreparedStatement pstmt = conn.prepareStatement(checkQuery)) {
            pstmt.setString(1, tableName);
            pstmt.setString(2, indexName);
            try (ResultSet rs = pstmt.executeQuery()) {
                if (!rs.next()) {
                    try (Statement stmt = conn.createStatement()) {
                        stmt.execute("CREATE INDEX " + indexName + " ON " + tableName + " (" + columns + ")");
                    }
                }
            }
        } catch (SQLException e) {
            plugin.getLogger().warning("[Vault Failover] Could not create MySQL index " + indexName + " on table " + tableName + ": " + e.getMessage());
        }
    }
}
