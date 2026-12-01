package net.milkbowl.vault.persistence.repository;

import net.milkbowl.vault.economy.VaultAMMExchangeAPI.LiquidityPool;
import net.milkbowl.vault.economy.VaultMultiSigAPI.MultiSigAccountDetails;
import net.milkbowl.vault.economy.VaultMultiSigAPI.PendingMultiSigTransaction;
import net.milkbowl.vault.economy.VaultSmartContractAPI.ContractStatus;
import net.milkbowl.vault.economy.VaultSmartContractAPI.ContractType;
import net.milkbowl.vault.economy.VaultSmartContractAPI.SmartContract;
import net.milkbowl.vault.economy.VaultStandingOrderAPI.OrderStatus;
import net.milkbowl.vault.economy.VaultStandingOrderAPI.StandingOrder;
import net.milkbowl.vault.persistence.DatabaseConnectionManager;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.*;

/**
 * Persistence repository for VaultX Enterprise Banking modules:
 * Multi-Signature accounts, AMM liquidity pools, Smart Contracts, Standing Orders, and Loyalty Profiles.
 */
public class EnterpriseBankingRepository {

    private final DatabaseConnectionManager dbManager;

    public EnterpriseBankingRepository(DatabaseConnectionManager dbManager) {
        this.dbManager = dbManager;
    }

    private static String encodeUuids(List<UUID> uuids) {
        if (uuids == null || uuids.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (UUID u : uuids) {
            if (u == null) continue;
            if (sb.length() > 0) sb.append(',');
            sb.append(u);
        }
        return sb.toString();
    }

    private static List<UUID> decodeUuids(String csv) {
        List<UUID> list = new ArrayList<>();
        if (csv == null || csv.isEmpty()) return list;
        for (String part : csv.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                try {
                    list.add(UUID.fromString(trimmed));
                } catch (IllegalArgumentException ignored) {}
            }
        }
        return list;
    }

    // --- MultiSig ---

    public void saveMultiSigAccount(MultiSigAccountDetails acc) {
        String sql = dbManager.isPostgreSQL()
                ? "INSERT INTO multisig_accounts (account_id, name, currency, balance, required_signatures, members_csv) VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (account_id) DO UPDATE SET name = EXCLUDED.name, currency = EXCLUDED.currency, balance = EXCLUDED.balance, required_signatures = EXCLUDED.required_signatures, members_csv = EXCLUDED.members_csv"
                : (dbManager.isMySQL()
                ? "INSERT INTO multisig_accounts (account_id, name, currency, balance, required_signatures, members_csv) VALUES (?, ?, ?, ?, ?, ?) ON DUPLICATE KEY UPDATE name = VALUES(name), currency = VALUES(currency), balance = VALUES(balance), required_signatures = VALUES(required_signatures), members_csv = VALUES(members_csv)"
                : "INSERT OR REPLACE INTO multisig_accounts (account_id, name, currency, balance, required_signatures, members_csv) VALUES (?, ?, ?, ?, ?, ?)");
        dbManager.executeDatabaseOperation(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, acc.accountId);
                ps.setString(2, acc.name);
                ps.setString(3, acc.currency);
                ps.setDouble(4, acc.balance);
                ps.setInt(5, acc.requiredSignatures);
                ps.setString(6, encodeUuids(acc.memberUuids));
                ps.executeUpdate();
            }
        }, "Failed to save multisig account " + acc.accountId);
    }

    public Map<String, MultiSigAccountDetails> loadAllMultiSigAccounts() {
        String sql = "SELECT account_id, name, currency, balance, required_signatures, members_csv FROM multisig_accounts";
        return dbManager.executeDatabaseQuery(conn -> {
            Map<String, MultiSigAccountDetails> map = new HashMap<>();
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                while (rs.next()) {
                    String id = rs.getString("account_id");
                    map.put(id, new MultiSigAccountDetails(
                            id,
                            rs.getString("name"),
                            rs.getString("currency"),
                            rs.getDouble("balance"),
                            rs.getInt("required_signatures"),
                            decodeUuids(rs.getString("members_csv")),
                            new HashMap<>()
                    ));
                }
            }
            return map;
        }, new HashMap<>(), "Failed to load multisig accounts");
    }

    public void saveMultiSigTransaction(PendingMultiSigTransaction tx, String status) {
        String sql = dbManager.isPostgreSQL()
                ? "INSERT INTO multisig_transactions (tx_id, account_id, requester_uuid, target_uuid, amount, currency, signers_csv, required_signatures, expires_at, status) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (tx_id) DO UPDATE SET signers_csv = EXCLUDED.signers_csv, status = EXCLUDED.status"
                : (dbManager.isMySQL()
                ? "INSERT INTO multisig_transactions (tx_id, account_id, requester_uuid, target_uuid, amount, currency, signers_csv, required_signatures, expires_at, status) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON DUPLICATE KEY UPDATE signers_csv = VALUES(signers_csv), status = VALUES(status)"
                : "INSERT OR REPLACE INTO multisig_transactions (tx_id, account_id, requester_uuid, target_uuid, amount, currency, signers_csv, required_signatures, expires_at, status) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
        dbManager.executeDatabaseOperation(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, tx.txId);
                ps.setString(2, tx.accountId);
                ps.setString(3, tx.requesterUuid.toString());
                ps.setString(4, tx.targetUuid.toString());
                ps.setDouble(5, tx.amount);
                ps.setString(6, tx.currency);
                ps.setString(7, encodeUuids(tx.currentSigners));
                ps.setInt(8, tx.requiredSignatures);
                ps.setLong(9, tx.expiresAt);
                ps.setString(10, status);
                ps.executeUpdate();
            }
        }, "Failed to save multisig transaction " + tx.txId);
    }

    public Map<String, PendingMultiSigTransaction> loadPendingMultiSigTransactions() {
        String sql = "SELECT tx_id, account_id, requester_uuid, target_uuid, amount, currency, signers_csv, required_signatures, expires_at FROM multisig_transactions WHERE status = 'PENDING'";
        return dbManager.executeDatabaseQuery(conn -> {
            Map<String, PendingMultiSigTransaction> map = new HashMap<>();
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                while (rs.next()) {
                    String txId = rs.getString("tx_id");
                    map.put(txId, new PendingMultiSigTransaction(
                            txId,
                            rs.getString("account_id"),
                            UUID.fromString(rs.getString("requester_uuid")),
                            UUID.fromString(rs.getString("target_uuid")),
                            rs.getDouble("amount"),
                            rs.getString("currency"),
                            decodeUuids(rs.getString("signers_csv")),
                            rs.getInt("required_signatures"),
                            rs.getLong("expires_at")
                    ));
                }
            }
            return map;
        }, new HashMap<>(), "Failed to load pending multisig transactions");
    }

    // --- AMM Pools ---

    public void saveAmmPool(LiquidityPool pool) {
        String sql = dbManager.isPostgreSQL()
                ? "INSERT INTO amm_pools (pool_id, base_currency, target_currency, base_reserve, target_reserve, fee_percentage) VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (pool_id) DO UPDATE SET base_reserve = EXCLUDED.base_reserve, target_reserve = EXCLUDED.target_reserve, fee_percentage = EXCLUDED.fee_percentage"
                : (dbManager.isMySQL()
                ? "INSERT INTO amm_pools (pool_id, base_currency, target_currency, base_reserve, target_reserve, fee_percentage) VALUES (?, ?, ?, ?, ?, ?) ON DUPLICATE KEY UPDATE base_reserve = VALUES(base_reserve), target_reserve = VALUES(target_reserve), fee_percentage = VALUES(fee_percentage)"
                : "INSERT OR REPLACE INTO amm_pools (pool_id, base_currency, target_currency, base_reserve, target_reserve, fee_percentage) VALUES (?, ?, ?, ?, ?, ?)");
        dbManager.executeDatabaseOperation(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, pool.poolId);
                ps.setString(2, pool.baseCurrency);
                ps.setString(3, pool.targetCurrency);
                ps.setDouble(4, pool.baseReserve);
                ps.setDouble(5, pool.targetReserve);
                ps.setDouble(6, pool.feePercentage);
                ps.executeUpdate();
            }
        }, "Failed to save AMM pool " + pool.poolId);
    }

    public Map<String, LiquidityPool> loadAllAmmPools() {
        String sql = "SELECT pool_id, base_currency, target_currency, base_reserve, target_reserve, fee_percentage FROM amm_pools";
        return dbManager.executeDatabaseQuery(conn -> {
            Map<String, LiquidityPool> map = new HashMap<>();
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                while (rs.next()) {
                    String id = rs.getString("pool_id");
                    map.put(id, new LiquidityPool(
                            id,
                            rs.getString("base_currency"),
                            rs.getString("target_currency"),
                            rs.getDouble("base_reserve"),
                            rs.getDouble("target_reserve"),
                            rs.getDouble("fee_percentage")
                    ));
                }
            }
            return map;
        }, new HashMap<>(), "Failed to load AMM pools");
    }

    // --- Smart Contracts ---

    public void saveSmartContract(SmartContract contract) {
        String sql = dbManager.isPostgreSQL()
                ? "INSERT INTO smart_contracts (contract_id, creator_uuid, target_uuid, contract_type, locked_amount, currency, expires_at, status) VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (contract_id) DO UPDATE SET status = EXCLUDED.status"
                : (dbManager.isMySQL()
                ? "INSERT INTO smart_contracts (contract_id, creator_uuid, target_uuid, contract_type, locked_amount, currency, expires_at, status) VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON DUPLICATE KEY UPDATE status = VALUES(status)"
                : "INSERT OR REPLACE INTO smart_contracts (contract_id, creator_uuid, target_uuid, contract_type, locked_amount, currency, expires_at, status) VALUES (?, ?, ?, ?, ?, ?, ?, ?)");
        dbManager.executeDatabaseOperation(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, contract.contractId);
                ps.setString(2, contract.creatorUuid.toString());
                ps.setString(3, contract.targetUuid != null ? contract.targetUuid.toString() : null);
                ps.setString(4, contract.type.name());
                ps.setDouble(5, contract.lockedAmount);
                ps.setString(6, contract.currency);
                ps.setLong(7, contract.expiresAt);
                ps.setString(8, contract.status.name());
                ps.executeUpdate();
            }
        }, "Failed to save smart contract " + contract.contractId);
    }

    public Map<String, SmartContract> loadActiveSmartContracts() {
        String sql = "SELECT contract_id, creator_uuid, target_uuid, contract_type, locked_amount, currency, expires_at, status FROM smart_contracts WHERE status = 'ACTIVE'";
        return dbManager.executeDatabaseQuery(conn -> {
            Map<String, SmartContract> map = new HashMap<>();
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                while (rs.next()) {
                    String id = rs.getString("contract_id");
                    String targetStr = rs.getString("target_uuid");
                    UUID targetUuid = (targetStr != null && !targetStr.isEmpty()) ? UUID.fromString(targetStr) : null;
                    map.put(id, new SmartContract(
                            id,
                            UUID.fromString(rs.getString("creator_uuid")),
                            targetUuid,
                            ContractType.valueOf(rs.getString("contract_type")),
                            rs.getDouble("locked_amount"),
                            rs.getString("currency"),
                            rs.getLong("expires_at"),
                            ContractStatus.valueOf(rs.getString("status"))
                    ));
                }
            }
            return map;
        }, new HashMap<>(), "Failed to load active smart contracts");
    }

    // --- Standing Orders ---

    public void saveStandingOrder(StandingOrder order) {
        String sql = dbManager.isPostgreSQL()
                ? "INSERT INTO standing_orders (order_id, payer_uuid, payee_uuid, amount, currency, interval_seconds, next_payment_time, status, consecutive_failures) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (order_id) DO UPDATE SET next_payment_time = EXCLUDED.next_payment_time, status = EXCLUDED.status, consecutive_failures = EXCLUDED.consecutive_failures"
                : (dbManager.isMySQL()
                ? "INSERT INTO standing_orders (order_id, payer_uuid, payee_uuid, amount, currency, interval_seconds, next_payment_time, status, consecutive_failures) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) ON DUPLICATE KEY UPDATE next_payment_time = VALUES(next_payment_time), status = VALUES(status), consecutive_failures = VALUES(consecutive_failures)"
                : "INSERT OR REPLACE INTO standing_orders (order_id, payer_uuid, payee_uuid, amount, currency, interval_seconds, next_payment_time, status, consecutive_failures) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)");
        dbManager.executeDatabaseOperation(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, order.orderId);
                ps.setString(2, order.payerUuid.toString());
                ps.setString(3, order.payeeUuid.toString());
                ps.setDouble(4, order.amount);
                ps.setString(5, order.currency);
                ps.setLong(6, order.intervalSeconds);
                ps.setLong(7, order.nextPaymentTime);
                ps.setString(8, order.status.name());
                ps.setInt(9, order.consecutiveFailures);
                ps.executeUpdate();
            }
        }, "Failed to save standing order " + order.orderId);
    }

    public Map<String, StandingOrder> loadAllStandingOrders() {
        String sql = "SELECT order_id, payer_uuid, payee_uuid, amount, currency, interval_seconds, next_payment_time, status, consecutive_failures FROM standing_orders";
        return dbManager.executeDatabaseQuery(conn -> {
            Map<String, StandingOrder> map = new HashMap<>();
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                while (rs.next()) {
                    String id = rs.getString("order_id");
                    map.put(id, new StandingOrder(
                            id,
                            UUID.fromString(rs.getString("payer_uuid")),
                            UUID.fromString(rs.getString("payee_uuid")),
                            rs.getDouble("amount"),
                            rs.getString("currency"),
                            rs.getLong("interval_seconds"),
                            rs.getLong("next_payment_time"),
                            OrderStatus.valueOf(rs.getString("status")),
                            rs.getInt("consecutive_failures")
                    ));
                }
            }
            return map;
        }, new HashMap<>(), "Failed to load standing orders");
    }

    // --- Loyalty Profiles ---

    public void saveLoyaltyData(UUID uuid, double totalSpent, double loyaltyPoints) {
        String sql = dbManager.isPostgreSQL()
                ? "INSERT INTO loyalty_profiles (uuid, total_spent, loyalty_points) VALUES (?, ?, ?) ON CONFLICT (uuid) DO UPDATE SET total_spent = EXCLUDED.total_spent, loyalty_points = EXCLUDED.loyalty_points"
                : (dbManager.isMySQL()
                ? "INSERT INTO loyalty_profiles (uuid, total_spent, loyalty_points) VALUES (?, ?, ?) ON DUPLICATE KEY UPDATE total_spent = VALUES(total_spent), loyalty_points = VALUES(loyalty_points)"
                : "INSERT OR REPLACE INTO loyalty_profiles (uuid, total_spent, loyalty_points) VALUES (?, ?, ?)");
        dbManager.executeDatabaseOperation(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, uuid.toString());
                ps.setDouble(2, totalSpent);
                ps.setDouble(3, loyaltyPoints);
                ps.executeUpdate();
            }
        }, "Failed to save loyalty profile for " + uuid);
    }

    public double[] loadLoyaltyData(UUID uuid) {
        String sql = "SELECT total_spent, loyalty_points FROM loyalty_profiles WHERE uuid = ?";
        return dbManager.executeDatabaseQuery(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, uuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        return new double[]{rs.getDouble("total_spent"), rs.getDouble("loyalty_points")};
                    }
                }
            }
            return new double[]{0.0, 0.0};
        }, new double[]{0.0, 0.0}, "Failed to load loyalty profile for " + uuid);
    }
}
