package net.milkbowl.vault.economy;

import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.security.SecureRandom;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.bukkit.OfflinePlayer;
import org.bukkit.Bukkit;
import net.milkbowl.vault.economy.events.VaultBlackMarketLaunderEvent;

import net.milkbowl.vault.util.StripedLock;

public class BlackMarketManager implements VaultBlackMarketAPI {

    private static final int MAX_DIRTY_CACHE_SIZE = 5000;
    private final Plugin plugin;
    private final SecureRandom random = new SecureRandom();
    private final Map<UUID, Double> dirtyBalances = new ConcurrentHashMap<>();
    private final StripedLock stripedLock = new StripedLock();
    private final BlackMarketItemHandler itemHandler;

    private java.util.concurrent.locks.ReentrantLock getPlayerLock(UUID uuid) {
        return stripedLock.getLock(uuid);
    }

    private void evictDirtyCacheIfNeeded(UUID incomingUuid) {
        if (dirtyBalances.size() < MAX_DIRTY_CACHE_SIZE || (incomingUuid != null && dirtyBalances.containsKey(incomingUuid))) {
            return;
        }
        boolean hasServer = Bukkit.getServer() != null;
        var it = dirtyBalances.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Double> entry = it.next();
            if (!hasServer || Bukkit.getPlayer(entry.getKey()) == null) {
                saveDirtyBalance(entry.getKey(), entry.getValue());
                it.remove();
            }
        }
        if (dirtyBalances.size() >= MAX_DIRTY_CACHE_SIZE) {
            int toRemove = Math.max(1, MAX_DIRTY_CACHE_SIZE / 4);
            var trimIt = dirtyBalances.entrySet().iterator();
            while (trimIt.hasNext() && toRemove > 0) {
                Map.Entry<UUID, Double> entry = trimIt.next();
                saveDirtyBalance(entry.getKey(), entry.getValue());
                trimIt.remove();
                toRemove--;
            }
        }
    }

    public BlackMarketManager(Plugin plugin) {
        this.plugin = plugin;
        this.itemHandler = new BlackMarketItemHandler(plugin);
        // Dirty balances are lazy-loaded per player on demand to avoid loading all offline accounts into RAM
    }

    private void saveDirtyBalance(UUID uuid, double amount) {
        net.milkbowl.vault.redis.LocalFailoverManager fm = net.milkbowl.vault.Vault.getFailoverManager();
        if (fm == null || uuid == null) {
            return;
        }
        if (plugin != null && Bukkit.getServer() != null && Bukkit.getScheduler() != null) {
            net.milkbowl.vault.util.FoliaScheduler.runAsync(plugin, () -> fm.saveDirtyBalance(uuid, amount));
        } else {
            fm.saveDirtyBalance(uuid, amount);
        }
    }

    public String getMode() {
        return plugin.getConfig().getString("blackmarket.dirty-money-mode", "CURRENCY").toUpperCase();
    }

    private double getOrLoadDirtyBalance(UUID uuid) {
        if (uuid == null) return 0.0;
        Double existing = dirtyBalances.get(uuid);
        if (existing != null) {
            return existing;
        }
        evictDirtyCacheIfNeeded(uuid);
        return dirtyBalances.computeIfAbsent(uuid, k -> {
            net.milkbowl.vault.redis.LocalFailoverManager fm = net.milkbowl.vault.Vault.getFailoverManager();
            return fm != null ? fm.loadDirtyBalanceForPlayer(k) : 0.0;
        });
    }

    public double getDirtyBalance(Player player) {
        if (player == null)
            return 0.0;
        if (getMode().equals("ITEM")) {
            return itemHandler.countDirtyItems(player);
        } else {
            return getOrLoadDirtyBalance(player.getUniqueId());
        }
    }

    @Override
    public double getDirtyBalance(OfflinePlayer player) {
        if (player == null)
            return 0.0;
        if (player.isOnline() && player.getPlayer() != null) {
            return getDirtyBalance(player.getPlayer());
        }
        return getOrLoadDirtyBalance(player.getUniqueId());
    }

    @Override
    public void setDirtyBalance(OfflinePlayer player, double amount) {
        if (player == null || !net.milkbowl.vault.util.MoneyMath.isValidNonNegative(amount))
            return;
        java.util.concurrent.locks.ReentrantLock lock = getPlayerLock(player.getUniqueId());
        lock.lock();
        try {
            double val = Math.max(0.0, amount);
            evictDirtyCacheIfNeeded(player.getUniqueId());
            dirtyBalances.put(player.getUniqueId(), val);
            saveDirtyBalance(player.getUniqueId(), val);
        } finally {
            lock.unlock();
        }
    }

    public void depositDirty(Player player, double amount) {
        if (player == null || !net.milkbowl.vault.util.MoneyMath.isValidPositive(amount))
            return;
        java.util.concurrent.locks.ReentrantLock lock = getPlayerLock(player.getUniqueId());
        lock.lock();
        try {
            if (getMode().equals("ITEM")) {
                itemHandler.giveDirtyItem(player, amount);
            } else {
                double current = getOrLoadDirtyBalance(player.getUniqueId());
                double val = net.milkbowl.vault.util.MoneyMath.add(current, amount);
                dirtyBalances.put(player.getUniqueId(), val);
                saveDirtyBalance(player.getUniqueId(), val);
            }
        } finally {
            lock.unlock();
        }
    }

    public boolean withdrawDirty(Player player, double amount) {
        if (player == null || !net.milkbowl.vault.util.MoneyMath.isValidPositive(amount))
            return false;
        java.util.concurrent.locks.ReentrantLock lock = getPlayerLock(player.getUniqueId());
        lock.lock();
        try {
            double current = getDirtyBalance(player);
            if (current < amount)
                return false;

            if (getMode().equals("ITEM")) {
                return itemHandler.removeDirtyItems(player, amount);
            } else {
                double val = net.milkbowl.vault.util.MoneyMath.subtractNonNegative(current, amount);
                dirtyBalances.put(player.getUniqueId(), val);
                saveDirtyBalance(player.getUniqueId(), val);
                return true;
            }
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void addDirtyMoney(OfflinePlayer player, double amount) {
        if (player == null || !net.milkbowl.vault.util.MoneyMath.isValidPositive(amount))
            return;
        java.util.concurrent.locks.ReentrantLock lock = getPlayerLock(player.getUniqueId());
        lock.lock();
        try {
            if (player.isOnline() && player.getPlayer() != null && getMode().equals("ITEM")) {
                itemHandler.giveDirtyItem(player.getPlayer(), amount);
            } else {
                double current = getOrLoadDirtyBalance(player.getUniqueId());
                double val = net.milkbowl.vault.util.MoneyMath.add(current, amount);
                dirtyBalances.put(player.getUniqueId(), val);
                saveDirtyBalance(player.getUniqueId(), val);
            }
        } finally {
            lock.unlock();
        }
    }

    @Override
    public LaunderingResult launder(Player player, double dirtyAmount) {
        return launder(player, dirtyAmount, net.milkbowl.vault.Vault.getPrimaryEconomy());
    }

    public LaunderingResult launder(Player player, double dirtyAmount, Economy econ) {
        if (player == null || !net.milkbowl.vault.util.MoneyMath.isValidPositive(dirtyAmount)) {
            return new LaunderingResult(false, false, 0, 0, 0);
        }

        VaultBlackMarketLaunderEvent event = new VaultBlackMarketLaunderEvent(player, dirtyAmount);
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled()) {
            return new LaunderingResult(false, false, 0, 0, 0);
        }
        dirtyAmount = event.getDirtyAmount();
        if (!net.milkbowl.vault.util.MoneyMath.isValidPositive(dirtyAmount)) {
            return new LaunderingResult(false, false, 0, 0, 0);
        }

        double maxAllowed = plugin.getConfig().getDouble("blackmarket.max-per-transaction", 500000.0);
        if (maxAllowed > 0 && dirtyAmount > maxAllowed) {
            return new LaunderingResult(false, false, 0, 0, 0);
        }

        double feePercent = Math.max(0.0, Math.min(100.0, plugin.getConfig().getDouble("blackmarket.laundering-fee-percent", 20.0)));
        double seizureRisk = Math.max(0.0, Math.min(100.0, plugin.getConfig().getDouble("blackmarket.seizure-risk-percent", 5.0)));

        java.util.concurrent.locks.ReentrantLock lock = getPlayerLock(player.getUniqueId());
        lock.lock();
        try {
            if (getMode().equals("ITEM")) {
                int items = (int) Math.ceil(dirtyAmount / 100.0);
                dirtyAmount = items * 100.0;
            }

            double currentDirty = getDirtyBalance(player);
            if (currentDirty < dirtyAmount) {
                return new LaunderingResult(false, false, 0, 0, 0);
            }

            if (!withdrawDirty(player, dirtyAmount)) {
                return new LaunderingResult(false, false, 0, 0, 0);
            }

            boolean isSeized = (random.nextDouble() * 100.0) < seizureRisk;

            if (isSeized) {
                return new LaunderingResult(true, true, dirtyAmount, 0, 0);
            }

            double fee = net.milkbowl.vault.util.MoneyMath.percent(dirtyAmount, feePercent);
            double cleanReceived = net.milkbowl.vault.util.MoneyMath.subtractNonNegative(dirtyAmount, fee);

            if (econ != null) {
                EconomyResponse depRes = econ.depositPlayer(player, cleanReceived);
                if (depRes == null || !depRes.transactionSuccess()) {
                    // Refund dirty money if clean deposit failed (e.g. firewall freeze)
                    depositDirty(player, dirtyAmount);
                    return new LaunderingResult(false, false, 0, 0, 0);
                }
            }

            return new LaunderingResult(true, false, dirtyAmount, cleanReceived, fee);
        } finally {
            lock.unlock();
        }
    }

    public void cleanupPlayer(UUID uuid) {
        if (uuid != null) {
            java.util.concurrent.locks.ReentrantLock lock = getPlayerLock(uuid);
            lock.lock();
            try {
                Double amount = dirtyBalances.get(uuid);
                if (amount != null) {
                    saveDirtyBalance(uuid, amount);
                }
                dirtyBalances.remove(uuid);
            } finally {
                lock.unlock();
            }
        }
    }

    public void close() {
        net.milkbowl.vault.redis.LocalFailoverManager fm = net.milkbowl.vault.Vault.getFailoverManager();
        if (fm != null) {
            for (Map.Entry<UUID, Double> entry : dirtyBalances.entrySet()) {
                fm.saveDirtyBalance(entry.getKey(), entry.getValue());
            }
        }
        dirtyBalances.clear();
    }
}
