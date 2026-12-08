package net.milkbowl.vault.economy;

import net.milkbowl.vault.Vault;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Peer-to-peer currency exchange order book (/orderbook).
 * Allows players to list escrow-backed currency swap offers for other players to fill.
 */
public class CurrencyOrderBookManager {

    public record CurrencyOrder(
            String orderId,
            UUID sellerUuid,
            String sellerName,
            String sellCurrency,
            double sellAmount,
            String buyCurrency,
            double buyAmount,
            long createdAtMs
    ) {}

    private final Plugin plugin;
    private final Map<String, CurrencyOrder> orders = new ConcurrentHashMap<>();

    public CurrencyOrderBookManager(Plugin plugin) {
        this.plugin = plugin;
        var repo = getRepo();
        if (repo != null) {
            try {
                orders.putAll(repo.loadAllOrders());
            } catch (Exception ignored) {
            }
        }
    }

    private net.milkbowl.vault.persistence.repository.CommunityEconomyRepository getRepo() {
        var fm = net.milkbowl.vault.redis.LocalFailoverManager.getInstance();
        return fm != null ? fm.getCommunityEconomyRepository() : null;
    }

    public CurrencyOrder createOrder(OfflinePlayer seller, String sellCurrency, double sellAmount,
                                     String buyCurrency, double buyAmount, MultiCurrencyEconomy economy) {
        if (seller == null || economy == null || sellCurrency == null || buyCurrency == null) {
            return null;
        }
        String sCurr = sellCurrency.trim().toLowerCase();
        String bCurr = buyCurrency.trim().toLowerCase();
        if (sCurr.equals(bCurr) || Double.isNaN(sellAmount) || Double.isNaN(buyAmount)
                || sellAmount <= 0 || buyAmount <= 0) {
            return null;
        }

        EconomyResponse escrowWithdraw = economy.withdrawCurrencyPlayer(seller, sCurr, sellAmount);
        if (!escrowWithdraw.transactionSuccess()) {
            return null;
        }

        String id = UUID.randomUUID().toString().substring(0, 8);
        CurrencyOrder order = new CurrencyOrder(
                id,
                seller.getUniqueId(),
                seller.getName() != null ? seller.getName() : seller.getUniqueId().toString().substring(0, 8),
                sCurr,
                sellAmount,
                bCurr,
                buyAmount,
                System.currentTimeMillis()
        );
        orders.put(id, order);
        var repo = getRepo();
        if (repo != null) {
            repo.saveOrder(order);
        }
        return order;
    }

    public EconomyResponse fillOrder(OfflinePlayer buyer, String orderId, MultiCurrencyEconomy economy) {
        if (buyer == null || orderId == null || economy == null) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Invalid arguments");
        }
        CurrencyOrder order = orders.get(orderId);
        if (order == null) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE,
                    Vault.getMessage("commands.orderbook.not-found", "Order not found"));
        }
        if (order.sellerUuid().equals(buyer.getUniqueId())) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE,
                    Vault.getMessage("commands.orderbook.self-fill", "Cannot fill your own order"));
        }
        if (!orders.remove(orderId, order)) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE,
                    Vault.getMessage("commands.orderbook.already-processed", "Order already filled or cancelled"));
        }

        // 1. Withdraw buyAmount of buyCurrency from buyer
        EconomyResponse wBuyer = economy.withdrawCurrencyPlayer(buyer, order.buyCurrency(), order.buyAmount());
        if (!wBuyer.transactionSuccess()) {
            orders.putIfAbsent(orderId, order);
            return wBuyer;
        }

        // 2. Deposit buyAmount of buyCurrency to seller
        EconomyResponse dSeller = depositToUuid(economy, order.sellerUuid(), order.buyCurrency(), order.buyAmount());
        if (!dSeller.transactionSuccess()) {
            economy.depositCurrencyPlayer(buyer, order.buyCurrency(), order.buyAmount());
            orders.putIfAbsent(orderId, order);
            return dSeller;
        }

        // 3. Release escrowed sellAmount of sellCurrency to buyer
        EconomyResponse dBuyer = economy.depositCurrencyPlayer(buyer, order.sellCurrency(), order.sellAmount());
        if (!dBuyer.transactionSuccess()) {
            // Rollback seller & buyer
            withdrawFromUuid(economy, order.sellerUuid(), order.buyCurrency(), order.buyAmount());
            economy.depositCurrencyPlayer(buyer, order.buyCurrency(), order.buyAmount());
            orders.putIfAbsent(orderId, order);
            return dBuyer;
        }

        var repo = getRepo();
        if (repo != null) {
            repo.deleteOrder(orderId);
        }

        return new EconomyResponse(order.sellAmount(), dBuyer.balance, EconomyResponse.ResponseType.SUCCESS,
                Vault.getMessage("commands.orderbook.filled", "Order #%id% filled").replace("%id%", orderId));
    }

    public EconomyResponse cancelOrder(OfflinePlayer requester, String orderId, MultiCurrencyEconomy economy) {
        if (requester == null || orderId == null || economy == null) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Invalid arguments");
        }
        CurrencyOrder order = orders.get(orderId);
        if (order == null) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE,
                    Vault.getMessage("commands.orderbook.not-found", "Order not found"));
        }
        if (!order.sellerUuid().equals(requester.getUniqueId())) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE,
                    Vault.getMessage("commands.orderbook.only-seller-cancel", "Only the seller can cancel this order"));
        }
        if (!orders.remove(orderId, order)) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE,
                    Vault.getMessage("commands.orderbook.already-processed", "Order already processed"));
        }
        EconomyResponse refund = economy.depositCurrencyPlayer(requester, order.sellCurrency(), order.sellAmount());
        if (!refund.transactionSuccess()) {
            orders.putIfAbsent(orderId, order);
            return refund;
        }
        var repo = getRepo();
        if (repo != null) {
            repo.deleteOrder(orderId);
        }
        return refund;
    }

    public List<CurrencyOrder> getActiveOrders() {
        return new ArrayList<>(orders.values());
    }

    public void clear() {
        orders.clear();
    }

    private EconomyResponse depositToUuid(MultiCurrencyEconomy economy, UUID uuid, String currency, double amount) {
        try {
            if (Bukkit.getServer() != null) {
                return economy.depositCurrencyPlayer(Bukkit.getOfflinePlayer(uuid), currency, amount);
            }
        } catch (Throwable ignored) {
        }
        return economy.depositCurrencyPlayer(uuid, currency, amount);
    }

    private EconomyResponse withdrawFromUuid(MultiCurrencyEconomy economy, UUID uuid, String currency, double amount) {
        try {
            if (Bukkit.getServer() != null) {
                return economy.withdrawCurrencyPlayer(Bukkit.getOfflinePlayer(uuid), currency, amount);
            }
        } catch (Throwable ignored) {
        }
        return economy.withdrawCurrencyPlayer(uuid, currency, amount);
    }
}
