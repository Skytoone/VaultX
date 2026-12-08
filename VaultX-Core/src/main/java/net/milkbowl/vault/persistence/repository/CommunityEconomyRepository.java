package net.milkbowl.vault.persistence.repository;

import net.milkbowl.vault.economy.CurrencyOrderBookManager;
import net.milkbowl.vault.economy.GiftManager;
import net.milkbowl.vault.persistence.DatabaseConnectionManager;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Persistence repository for community economy features introduced in 1.1.8:
 * physical gifts ({@code vaultx_gifts}), P2P order book ({@code vaultx_orderbook}),
 * and server lottery pot/tickets ({@code vaultx_lottery_tickets}).
 */
public class CommunityEconomyRepository {

    public record LotteryTicketRow(
            UUID playerUuid,
            String playerName,
            int ticketCount,
            double contributedPot
    ) {}

    private final DatabaseConnectionManager dbManager;

    public CommunityEconomyRepository(DatabaseConnectionManager dbManager) {
        this.dbManager = dbManager;
    }

    // --- Physical Gifts ---

    public void saveGift(GiftManager.GiftRecord record) {
        if (record == null) return;
        String query;
        if (dbManager.isMySQL()) {
            query = "INSERT INTO vaultx_gifts (gift_id, sender_uuid, sender_name, recipient_uuid, recipient_name, currency, amount, note, created_at) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) ON DUPLICATE KEY UPDATE amount = VALUES(amount), note = VALUES(note)";
        } else if (dbManager.isPostgreSQL()) {
            query = "INSERT INTO vaultx_gifts (gift_id, sender_uuid, sender_name, recipient_uuid, recipient_name, currency, amount, note, created_at) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT(gift_id) DO UPDATE SET amount = excluded.amount, note = excluded.note";
        } else {
            query = "INSERT OR REPLACE INTO vaultx_gifts (gift_id, sender_uuid, sender_name, recipient_uuid, recipient_name, currency, amount, note, created_at) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";
        }
        dbManager.executeDatabaseOperation(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(query)) {
                ps.setString(1, record.giftId());
                ps.setString(2, record.senderUuid().toString());
                ps.setString(3, record.senderName());
                ps.setString(4, record.recipientUuid() != null ? record.recipientUuid().toString() : null);
                ps.setString(5, record.recipientName());
                ps.setString(6, record.currency());
                ps.setDouble(7, record.amount());
                ps.setString(8, record.note());
                ps.setLong(9, record.createdAtMs());
                ps.executeUpdate();
            }
        }, "Failed to save gift record " + record.giftId());
    }

    public void deleteGift(String giftId) {
        if (giftId == null) return;
        dbManager.executeDatabaseOperation(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM vaultx_gifts WHERE gift_id = ?")) {
                ps.setString(1, giftId);
                ps.executeUpdate();
            }
        }, "Failed to delete gift record " + giftId);
    }

    public Map<String, GiftManager.GiftRecord> loadAllGifts() {
        Map<String, GiftManager.GiftRecord> result = new HashMap<>();
        dbManager.executeDatabaseOperation(conn -> {
            try (Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery(
                         "SELECT gift_id, sender_uuid, sender_name, recipient_uuid, recipient_name, currency, amount, note, created_at FROM vaultx_gifts")) {
                while (rs.next()) {
                    try {
                        String id = rs.getString("gift_id");
                        UUID senderUuid = UUID.fromString(rs.getString("sender_uuid"));
                        String senderName = rs.getString("sender_name");
                        String recStr = rs.getString("recipient_uuid");
                        UUID recUuid = (recStr != null && !recStr.isBlank()) ? UUID.fromString(recStr) : null;
                        String recName = rs.getString("recipient_name");
                        String currency = rs.getString("currency");
                        double amount = rs.getDouble("amount");
                        String note = rs.getString("note");
                        long createdAt = rs.getLong("created_at");
                        result.put(id, new GiftManager.GiftRecord(id, senderUuid, senderName, recUuid, recName, currency, amount, note, createdAt));
                    } catch (Exception ignored) {
                    }
                }
            }
        }, "Failed to load persisted gifts");
        return result;
    }

    // --- P2P Currency Order Book ---

    public void saveOrder(CurrencyOrderBookManager.CurrencyOrder order) {
        if (order == null) return;
        String query;
        if (dbManager.isMySQL()) {
            query = "INSERT INTO vaultx_orderbook (order_id, seller_uuid, seller_name, sell_currency, sell_amount, buy_currency, buy_amount, created_at) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON DUPLICATE KEY UPDATE sell_amount = VALUES(sell_amount), buy_amount = VALUES(buy_amount)";
        } else if (dbManager.isPostgreSQL()) {
            query = "INSERT INTO vaultx_orderbook (order_id, seller_uuid, seller_name, sell_currency, sell_amount, buy_currency, buy_amount, created_at) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT(order_id) DO UPDATE SET sell_amount = excluded.sell_amount, buy_amount = excluded.buy_amount";
        } else {
            query = "INSERT OR REPLACE INTO vaultx_orderbook (order_id, seller_uuid, seller_name, sell_currency, sell_amount, buy_currency, buy_amount, created_at) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?)";
        }
        dbManager.executeDatabaseOperation(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(query)) {
                ps.setString(1, order.orderId());
                ps.setString(2, order.sellerUuid().toString());
                ps.setString(3, order.sellerName());
                ps.setString(4, order.sellCurrency());
                ps.setDouble(5, order.sellAmount());
                ps.setString(6, order.buyCurrency());
                ps.setDouble(7, order.buyAmount());
                ps.setLong(8, order.createdAtMs());
                ps.executeUpdate();
            }
        }, "Failed to save currency order " + order.orderId());
    }

    public void deleteOrder(String orderId) {
        if (orderId == null) return;
        dbManager.executeDatabaseOperation(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM vaultx_orderbook WHERE order_id = ?")) {
                ps.setString(1, orderId);
                ps.executeUpdate();
            }
        }, "Failed to delete currency order " + orderId);
    }

    public Map<String, CurrencyOrderBookManager.CurrencyOrder> loadAllOrders() {
        Map<String, CurrencyOrderBookManager.CurrencyOrder> result = new HashMap<>();
        dbManager.executeDatabaseOperation(conn -> {
            try (Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery(
                         "SELECT order_id, seller_uuid, seller_name, sell_currency, sell_amount, buy_currency, buy_amount, created_at FROM vaultx_orderbook")) {
                while (rs.next()) {
                    try {
                        String id = rs.getString("order_id");
                        UUID sellerUuid = UUID.fromString(rs.getString("seller_uuid"));
                        String sellerName = rs.getString("seller_name");
                        String sellCurr = rs.getString("sell_currency");
                        double sellAmt = rs.getDouble("sell_amount");
                        String buyCurr = rs.getString("buy_currency");
                        double buyAmt = rs.getDouble("buy_amount");
                        long createdAt = rs.getLong("created_at");
                        result.put(id, new CurrencyOrderBookManager.CurrencyOrder(id, sellerUuid, sellerName, sellCurr, sellAmt, buyCurr, buyAmt, createdAt));
                    } catch (Exception ignored) {
                    }
                }
            }
        }, "Failed to load persisted currency orders");
        return result;
    }

    // --- Server Lottery ---

    public void upsertLotteryTicket(UUID playerUuid, String playerName, int ticketCount, double contributedPot) {
        if (playerUuid == null) return;
        String query;
        if (dbManager.isMySQL()) {
            query = "INSERT INTO vaultx_lottery_tickets (player_uuid, player_name, ticket_count, contributed_pot) " +
                    "VALUES (?, ?, ?, ?) ON DUPLICATE KEY UPDATE player_name = VALUES(player_name), ticket_count = VALUES(ticket_count), contributed_pot = VALUES(contributed_pot)";
        } else if (dbManager.isPostgreSQL()) {
            query = "INSERT INTO vaultx_lottery_tickets (player_uuid, player_name, ticket_count, contributed_pot) " +
                    "VALUES (?, ?, ?, ?) ON CONFLICT(player_uuid) DO UPDATE SET player_name = excluded.player_name, ticket_count = excluded.ticket_count, contributed_pot = excluded.contributed_pot";
        } else {
            query = "INSERT OR REPLACE INTO vaultx_lottery_tickets (player_uuid, player_name, ticket_count, contributed_pot) " +
                    "VALUES (?, ?, ?, ?)";
        }
        dbManager.executeDatabaseOperation(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(query)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, playerName);
                ps.setInt(3, ticketCount);
                ps.setDouble(4, contributedPot);
                ps.executeUpdate();
            }
        }, "Failed to upsert lottery ticket for " + playerUuid);
    }

    public void clearLotteryTickets() {
        dbManager.executeDatabaseOperation(conn -> {
            try (Statement stmt = conn.createStatement()) {
                stmt.executeUpdate("DELETE FROM vaultx_lottery_tickets");
            }
        }, "Failed to clear lottery tickets");
    }

    public List<LotteryTicketRow> loadAllLotteryEntries() {
        List<LotteryTicketRow> rows = new ArrayList<>();
        dbManager.executeDatabaseOperation(conn -> {
            try (Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery(
                         "SELECT player_uuid, player_name, ticket_count, contributed_pot FROM vaultx_lottery_tickets")) {
                while (rs.next()) {
                    try {
                        UUID uuid = UUID.fromString(rs.getString("player_uuid"));
                        String name = rs.getString("player_name");
                        int count = rs.getInt("ticket_count");
                        double pot = rs.getDouble("contributed_pot");
                        if (count > 0) {
                            rows.add(new LotteryTicketRow(uuid, name, count, pot));
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
        }, "Failed to load persisted lottery tickets");
        return rows;
    }

    // --- Pay Toggle ---

    public void savePayToggle(UUID uuid, boolean disabled) {
        if (uuid == null) return;
        String query;
        if (disabled) {
            if (dbManager.isMySQL()) {
                query = "INSERT IGNORE INTO vaultx_pay_toggle (uuid) VALUES (?)";
            } else if (dbManager.isPostgreSQL()) {
                query = "INSERT INTO vaultx_pay_toggle (uuid) VALUES (?) ON CONFLICT(uuid) DO NOTHING";
            } else {
                query = "INSERT OR IGNORE INTO vaultx_pay_toggle (uuid) VALUES (?)";
            }
        } else {
            query = "DELETE FROM vaultx_pay_toggle WHERE uuid = ?";
        }
        dbManager.executeDatabaseOperation(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(query)) {
                ps.setString(1, uuid.toString());
                ps.executeUpdate();
            }
        }, "Failed to save pay toggle for " + uuid);
    }

    public Set<UUID> loadPayToggleDisabled() {
        Set<UUID> result = new HashSet<>();
        dbManager.executeDatabaseOperation(conn -> {
            try (Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery("SELECT uuid FROM vaultx_pay_toggle")) {
                while (rs.next()) {
                    try {
                        String raw = rs.getString("uuid");
                        if (raw != null && !raw.isBlank()) {
                            result.add(UUID.fromString(raw));
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
        }, "Failed to load persisted pay toggles");
        return result;
    }
}
