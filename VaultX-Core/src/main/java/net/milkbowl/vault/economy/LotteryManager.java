package net.milkbowl.vault.economy;

import net.milkbowl.vault.util.FoliaScheduler;
import net.milkbowl.vault.util.MoneyMath;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Anti-inflation server lottery / jackpot manager (/lottery).
 */
public class LotteryManager {

    public record DrawResult(
            boolean drawn,
            UUID winnerUuid,
            String winnerName,
            double grossPot,
            double netPayout,
            double burnedTax,
            String currency,
            String message
    ) {}

    private final Plugin plugin;
    private final Map<UUID, Integer> tickets = new ConcurrentHashMap<>();
    private final Map<UUID, String> names = new ConcurrentHashMap<>();
    private final Object potLock = new Object();

    private double currentPot = 0.0;
    private final double ticketPrice;
    private final String currency;
    private final double taxBurnPercent;
    private final int maxTicketsPerPlayer;
    private final int drawIntervalMinutes;
    private BukkitTask drawTask;

    public LotteryManager(Plugin plugin) {
        this.plugin = plugin;
        if (plugin != null && plugin.getConfig() != null) {
            this.ticketPrice = Math.max(1.0, plugin.getConfig().getDouble("lottery.ticket-price", 100.0));
            this.currency = plugin.getConfig().getString("lottery.currency", "default").toLowerCase();
            this.taxBurnPercent = Math.max(0.0, Math.min(90.0, plugin.getConfig().getDouble("lottery.tax-burn-percent", 10.0)));
            this.maxTicketsPerPlayer = Math.max(1, plugin.getConfig().getInt("lottery.max-tickets-per-player", 25));
            this.drawIntervalMinutes = Math.max(1, plugin.getConfig().getInt("lottery.draw-interval-minutes", 30));
        } else {
            this.ticketPrice = 100.0;
            this.currency = "default";
            this.taxBurnPercent = 10.0;
            this.maxTicketsPerPlayer = 25;
            this.drawIntervalMinutes = 30;
        }
    }

    public void startScheduler(MultiCurrencyEconomy economy) {
        if (plugin == null || economy == null) return;
        long ticks = drawIntervalMinutes * 60L * 20L;
        drawTask = FoliaScheduler.runTimerAsync(plugin, () -> drawWinner(economy), ticks, ticks);
    }

    public void close() {
        if (drawTask != null) {
            try {
                drawTask.cancel();
            } catch (Exception ignored) {
            }
            drawTask = null;
        }
    }

    public EconomyResponse buyTickets(OfflinePlayer player, int count, MultiCurrencyEconomy economy) {
        if (player == null || economy == null || count <= 0) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Invalid ticket count or player");
        }
        synchronized (potLock) {
            int owned = tickets.getOrDefault(player.getUniqueId(), 0);
            if (owned + count > maxTicketsPerPlayer) {
                return new EconomyResponse(0, economy.getCurrencyBalance(player, currency),
                        EconomyResponse.ResponseType.FAILURE, "Max tickets per player is " + maxTicketsPerPlayer);
            }
            double cost = MoneyMath.multiply(ticketPrice, count);
            EconomyResponse wRes = "default".equals(currency)
                    ? economy.withdrawPlayer(player, cost)
                    : economy.withdrawCurrencyPlayer(player, currency, cost);
            if (!wRes.transactionSuccess()) {
                return wRes;
            }
            tickets.put(player.getUniqueId(), owned + count);
            if (player.getName() != null) {
                names.put(player.getUniqueId(), player.getName());
            }
            currentPot = MoneyMath.add(currentPot, cost);
            return new EconomyResponse(cost, wRes.balance, EconomyResponse.ResponseType.SUCCESS,
                    "Bought " + count + " lottery ticket(s)");
        }
    }

    public DrawResult drawWinner(MultiCurrencyEconomy economy) {
        synchronized (potLock) {
            if (tickets.isEmpty() || currentPot <= 0.0 || economy == null) {
                return new DrawResult(false, null, null, 0, 0, 0, currency, "No tickets in current lottery pot.");
            }
            List<UUID> pool = new ArrayList<>();
            for (Map.Entry<UUID, Integer> entry : tickets.entrySet()) {
                for (int i = 0; i < entry.getValue(); i++) {
                    pool.add(entry.getKey());
                }
            }
            UUID winnerUuid = pool.get(ThreadLocalRandom.current().nextInt(pool.size()));
            String winnerName = names.getOrDefault(winnerUuid, winnerUuid.toString().substring(0, 8));

            double gross = currentPot;
            double burned = taxBurnPercent > 0.0 ? MoneyMath.percent(gross, taxBurnPercent) : 0.0;
            double net = MoneyMath.subtractNonNegative(gross, burned);

            OfflinePlayer winner = null;
            try {
                if (Bukkit.getServer() != null) {
                    winner = Bukkit.getOfflinePlayer(winnerUuid);
                }
            } catch (Throwable ignored) {
            }

            if (winner != null) {
                if ("default".equals(currency)) {
                    economy.depositPlayer(winner, net);
                } else {
                    economy.depositCurrencyPlayer(winner, currency, net);
                }
            } else {
                economy.depositCurrencyPlayer(winnerUuid, currency, net);
            }

            tickets.clear();
            names.clear();
            currentPot = 0.0;

            try {
                if (Bukkit.getServer() != null) {
                    Bukkit.broadcastMessage(String.format(
                            "§6[VaultX Lottery] §e%s §awon the jackpot of §e%.2f %s §7(%.2f burned anti-inflation)!",
                            winnerName, net, currency, burned));
                }
            } catch (Throwable ignored) {
            }

            return new DrawResult(true, winnerUuid, winnerName, gross, net, burned, currency, "Jackpot drawn!");
        }
    }

    public double getCurrentPot() {
        synchronized (potLock) {
            return currentPot;
        }
    }

    public int getTotalTickets() {
        return tickets.values().stream().mapToInt(Integer::intValue).sum();
    }

    public int getPlayerTickets(UUID playerUuid) {
        return playerUuid == null ? 0 : tickets.getOrDefault(playerUuid, 0);
    }

    public double getTicketPrice() {
        return ticketPrice;
    }

    public String getCurrency() {
        return currency;
    }

    public double getTaxBurnPercent() {
        return taxBurnPercent;
    }

    public int getMaxTicketsPerPlayer() {
        return maxTicketsPerPlayer;
    }
}
