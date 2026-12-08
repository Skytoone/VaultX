package net.milkbowl.vault.economy;

import net.milkbowl.vault.Vault;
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
    private final Map<UUID, Double> contributions = new ConcurrentHashMap<>();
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
        var repo = getRepo();
        if (repo != null) {
            try {
                var rows = repo.loadAllLotteryEntries();
                synchronized (potLock) {
                    for (var row : rows) {
                        tickets.put(row.playerUuid(), row.ticketCount());
                        if (row.playerName() != null) {
                            names.put(row.playerUuid(), row.playerName());
                        }
                        contributions.put(row.playerUuid(), row.contributedPot());
                        currentPot = MoneyMath.add(currentPot, row.contributedPot());
                    }
                }
            } catch (Exception ignored) {
            }
        }
    }

    private net.milkbowl.vault.persistence.repository.CommunityEconomyRepository getRepo() {
        var fm = net.milkbowl.vault.redis.LocalFailoverManager.getInstance();
        return fm != null ? fm.getCommunityEconomyRepository() : null;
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
        synchronized (potLock) {
            tickets.clear();
            names.clear();
            contributions.clear();
            currentPot = 0.0;
        }
    }

    public EconomyResponse buyTickets(OfflinePlayer player, int count, MultiCurrencyEconomy economy) {
        if (player == null || economy == null || count <= 0) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE,
                    Vault.getMessage("commands.lottery.invalid-count", "Invalid ticket count or player"));
        }
        synchronized (potLock) {
            int owned = tickets.getOrDefault(player.getUniqueId(), 0);
            if (owned + count > maxTicketsPerPlayer) {
                return new EconomyResponse(0, economy.getCurrencyBalance(player, currency),
                        EconomyResponse.ResponseType.FAILURE,
                        Vault.getMessage("commands.lottery.max-tickets", "Max tickets per player is %max%")
                                .replace("%max%", String.valueOf(maxTicketsPerPlayer)));
            }
            double cost = MoneyMath.multiply(ticketPrice, count);
            EconomyResponse wRes = "default".equals(currency)
                    ? economy.withdrawPlayer(player, cost)
                    : economy.withdrawCurrencyPlayer(player, currency, cost);
            if (!wRes.transactionSuccess()) {
                return wRes;
            }
            int newTotal = owned + count;
            tickets.put(player.getUniqueId(), newTotal);
            String pName = player.getName();
            if (pName != null) {
                names.put(player.getUniqueId(), pName);
            } else {
                pName = names.get(player.getUniqueId());
            }
            double newContribution = MoneyMath.add(contributions.getOrDefault(player.getUniqueId(), 0.0), cost);
            contributions.put(player.getUniqueId(), newContribution);
            currentPot = MoneyMath.add(currentPot, cost);

            var repo = getRepo();
            if (repo != null) {
                repo.upsertLotteryTicket(player.getUniqueId(), pName, newTotal, newContribution);
            }

            return new EconomyResponse(cost, wRes.balance, EconomyResponse.ResponseType.SUCCESS,
                    Vault.getMessage("commands.lottery.bought-msg", "Bought %count% lottery ticket(s)")
                            .replace("%count%", String.valueOf(count)));
        }
    }

    public DrawResult drawWinner(MultiCurrencyEconomy economy) {
        final UUID winnerUuid;
        final String winnerName;
        final double gross;
        final double burned;
        final double net;

        synchronized (potLock) {
            if (tickets.isEmpty() || currentPot <= 0.0 || economy == null) {
                return new DrawResult(false, null, null, 0, 0, 0, currency,
                        Vault.getMessage("commands.lottery.empty-pot", "No tickets in current lottery pot."));
            }
            int totalTickets = 0;
            for (int count : tickets.values()) {
                if (count > 0) totalTickets += count;
            }
            if (totalTickets <= 0) {
                return new DrawResult(false, null, null, 0, 0, 0, currency,
                        Vault.getMessage("commands.lottery.empty-pot", "No tickets in current lottery pot."));
            }

            int winningIndex = ThreadLocalRandom.current().nextInt(totalTickets);
            UUID selected = null;
            for (Map.Entry<UUID, Integer> entry : tickets.entrySet()) {
                int count = entry.getValue();
                if (count <= 0) continue;
                winningIndex -= count;
                if (winningIndex < 0) {
                    selected = entry.getKey();
                    break;
                }
            }
            if (selected == null) {
                selected = tickets.keySet().iterator().next();
            }

            winnerUuid = selected;
            winnerName = names.getOrDefault(winnerUuid, winnerUuid.toString().substring(0, 8));
            gross = currentPot;
            burned = taxBurnPercent > 0.0 ? MoneyMath.percent(gross, taxBurnPercent) : 0.0;
            net = MoneyMath.subtractNonNegative(gross, burned);

            tickets.clear();
            names.clear();
            contributions.clear();
            currentPot = 0.0;
            var repo = getRepo();
            if (repo != null) {
                repo.clearLotteryTickets();
            }
        }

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

        try {
            if (Bukkit.getServer() != null) {
                String broadcastMsg = Vault.getMessage("commands.lottery.broadcast-winner",
                                "§6[VaultX Lottery] §e%winner% §awon the jackpot of §e%amount% %currency% §7(%burned% burned anti-inflation)!")
                        .replace("%winner%", winnerName)
                        .replace("%amount%", String.format("%.2f", net))
                        .replace("%currency%", currency)
                        .replace("%burned%", String.format("%.2f", burned));
                if (plugin != null && !Bukkit.isPrimaryThread()) {
                    FoliaScheduler.runSync(plugin, () -> Bukkit.broadcastMessage(broadcastMsg));
                } else {
                    Bukkit.broadcastMessage(broadcastMsg);
                }
            }
        } catch (Throwable ignored) {
        }

        return new DrawResult(true, winnerUuid, winnerName, gross, net, burned, currency, "Jackpot drawn!");
    }

    public double getCurrentPot() {
        synchronized (potLock) {
            return currentPot;
        }
    }

    public int getTotalTickets() {
        int total = 0;
        for (int count : tickets.values()) {
            total += count;
        }
        return total;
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
