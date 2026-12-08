package net.milkbowl.vault.gui.view;

import java.util.*;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import net.milkbowl.vault.redis.LocalFailoverManager;
import net.milkbowl.vault.util.FoliaScheduler;
import net.milkbowl.vault.util.VaultXGUI;
import net.milkbowl.vault.util.VaultXGUI.GUIStocksHolder;
import net.milkbowl.vault.util.VaultXVisuals;

import static net.milkbowl.vault.gui.view.GUIHelper.*;

public class StocksGUIView {

    private final Plugin plugin;
    private final java.util.Set<String> activeBankShareTx = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public StocksGUIView(Plugin plugin) {
        this.plugin = plugin;
    }

    public void clearPlayer(UUID uuid) {
        if (uuid != null) {
            activeBankShareTx.removeIf(k -> k.startsWith("p:" + uuid + ":"));
        }
    }

    public void clearAll() {
        activeBankShareTx.clear();
    }

    private ItemStack loadCommodityItem(String key, Material defMat, String defName, double price, double shares, Economy econ) {
        Map<String, String> reps = new HashMap<>();
        reps.put("%price%", econ != null ? econ.format(price) : String.valueOf(price));
        reps.put("%shares%", String.format("%.2f", shares));
        reps.put("%value%", econ != null ? econ.format(price * shares) : String.format("%.2f", price * shares));

        String[] defLore = new String[] {
            "§7Current price: §e" + (econ != null ? econ.format(price) : price),
            "§7Your shares: §f" + String.format("%.2f", shares),
            "§7Value: §a" + (econ != null ? econ.format(price * shares) : String.format("%.2f", price * shares)),
            "",
            "§e▶ Left Click: §fBuy 1 share",
            "§e▶ Right Click: §fSell 1 share",
            "§e▶ Shift + Left: §fBuy 10 shares",
            "§e▶ Shift + Right: §fSell 10 shares"
        };

        return loadItem("stocks.items." + key, defMat, 0, defName, defLore, reps);
    }

    private ItemStack loadBankSharesItem(String bank, double shares, double bal, double sharePrice, Economy econ) {
        Map<String, String> reps = new HashMap<>();
        reps.put("%bank%", bank.toUpperCase());
        reps.put("%balance%", econ != null ? econ.format(bal) : String.valueOf(bal));
        reps.put("%price%", econ != null ? econ.format(sharePrice) : String.valueOf(sharePrice));
        reps.put("%sell_price%", econ != null ? econ.format(sharePrice * 0.95) : String.valueOf(sharePrice * 0.95));
        reps.put("%owned%", String.format("%.2f", shares));
        reps.put("%value%", econ != null ? econ.format(sharePrice * shares) : String.format("%.2f", sharePrice * shares));

        String[] defLore = new String[] {
            "§7Bank balance: §a" + (econ != null ? econ.format(bal) : bal),
            "§7Price of a share (1%): §e" + (econ != null ? econ.format(sharePrice) : sharePrice),
            "§7Your shares: §f" + String.format("%.2f", shares) + " §7/ 100.0",
            "§7Value: §a" + (econ != null ? econ.format(sharePrice * shares) : String.format("%.2f", sharePrice * shares)),
            "",
            "§e▶ Left Click: §fBuy 1 share",
            "§e▶ Right Click: §fSell 1 share",
            "§e▶ Shift + Left: §fBuy 10 shares",
            "§e▶ Shift + Right: §fSell 10 shares"
        };

        return loadItem("stocks.items.bank-shares", CHEST, 0, "§d§lShares: " + bank.toUpperCase(), defLore, reps);
    }

    public void openStocks(Player player) {
        String title = getGuiTitle("stocks", "§d§lStock & Bank Market");
        Inventory inv = Bukkit.createInventory(new GUIStocksHolder(), getGuiSize("stocks", 36), title);
        LocalFailoverManager fm = Vault.getFailoverManager();
        if (fm == null)
            return;

        FoliaScheduler.runAsync(plugin, () -> {
            double goldPrice = fm.getCommodityPrice("gold");
            double ironPrice = fm.getCommodityPrice("iron");
            double emeraldPrice = fm.getCommodityPrice("emerald");
            double diamondPrice = fm.getCommodityPrice("diamond");

            double goldShares = fm.getPlayerStockShares(player.getUniqueId(), "gold");
            double ironShares = fm.getPlayerStockShares(player.getUniqueId(), "iron");
            double emeraldShares = fm.getPlayerStockShares(player.getUniqueId(), "emerald");
            double diamondShares = fm.getPlayerStockShares(player.getUniqueId(), "diamond");

            List<String> playerBanks = fm.getBanksForPlayer(player.getUniqueId());
            Map<String, Double> bankShares = new HashMap<>();
            Map<String, Double> bankBalances = new HashMap<>();
            Map<String, Double> bankSharePrices = new HashMap<>();

            Economy econ = getEconomy();

            for (String bank : playerBanks) {
                double shares = fm.getPlayerStockShares(player.getUniqueId(), "bank:" + bank.toLowerCase());
                bankShares.put(bank, shares);
                bankBalances.put(bank, fm.getBankBalance(bank));
            }

            FoliaScheduler.runEntitySync(plugin, player, () -> {
                if (!player.isOnline()) return;
                for (String bank : playerBanks) {
                    double bal = bankBalances.getOrDefault(bank, 0.0);
                    if (econ != null) {
                        EconomyResponse bRes = econ.bankBalance(bank);
                        if (bRes != null && (bRes.balance != 0.0 || bRes.transactionSuccess())) {
                            bal = bRes.balance;
                        }
                    }
                    bankBalances.put(bank, bal);
                    bankSharePrices.put(bank, Math.max(10.0, bal / 100.0));
                }
                inv.setItem(getSlot("stocks.items.gold", 10), loadCommodityItem("gold", GOLD_INGOT, "§e§lGold", goldPrice, goldShares, econ));
                inv.setItem(getSlot("stocks.items.iron", 12), loadCommodityItem("iron", IRON_INGOT, "§f§lIron", ironPrice, ironShares, econ));
                inv.setItem(getSlot("stocks.items.emerald", 14), loadCommodityItem("emerald", EMERALD, "§a§lEmerald", emeraldPrice, emeraldShares, econ));
                inv.setItem(getSlot("stocks.items.diamond", 16), loadCommodityItem("diamond", DIAMOND, "§b§lDiamond", diamondPrice, diamondShares, econ));

                int slot = 28;
                for (String bank : playerBanks) {
                    if (slot > 34)
                        break;
                    double shares = bankShares.get(bank);
                    double bal = bankBalances.get(bank);
                    double sharePrice = bankSharePrices.get(bank);

                    inv.setItem(slot++, loadBankSharesItem(bank, shares, bal, sharePrice, econ));
                }

                inv.setItem(getSlot("back-item", 31), loadItem("back-item", BARRIER, 0, "§cBack", new String[]{"§7Return to the dashboard"}, null));
                fillBorder(inv);
                player.openInventory(inv);
            });
        });
    }

    public void handleClick(Player player, int slot, InventoryClickEvent event, VaultXGUI gui) {
        if (slot == getSlot("back-item", 31)) {
            gui.openDashboard(player);
            return;
        }

        LocalFailoverManager fm = Vault.getFailoverManager();
        Economy econ = getEconomy();
        if (fm == null || econ == null)
            return;

        double amount = event.isShiftClick() ? 10.0 : 1.0;
        boolean buy = event.isLeftClick();

        int goldSlot = getSlot("stocks.items.gold", 10);
        int ironSlot = getSlot("stocks.items.iron", 12);
        int emeraldSlot = getSlot("stocks.items.emerald", 14);
        int diamondSlot = getSlot("stocks.items.diamond", 16);

        if (slot == goldSlot || slot == ironSlot || slot == emeraldSlot || slot == diamondSlot) {
            String commodity = "gold";
            if (slot == ironSlot)
                commodity = "iron";
            else if (slot == emeraldSlot)
                commodity = "emerald";
            else if (slot == diamondSlot)
                commodity = "diamond";

            final String finalComm = commodity;
            final double finalAmt = amount;
            net.milkbowl.vault.economy.StockExchangeManager stockManager = Vault.getStockExchangeManager();
            if (stockManager != null) {
                java.util.concurrent.CompletableFuture<Boolean> txFuture = buy
                        ? stockManager.buySharesAsync(player, finalComm, finalAmt)
                        : stockManager.sellSharesAsync(player, finalComm, finalAmt);
                txFuture.thenAccept(success -> FoliaScheduler.runEntitySync(plugin, player, () -> {
                    if (!player.isOnline()) return;
                    if (Boolean.TRUE.equals(success)) {
                        if (buy) {
                            player.sendMessage(Vault.getMessage("commands.stocks.buy-success", "§a§l✔ §aSuccessfully purchased %amount% shares of %commodity%!")
                                    .replace("%amount%", String.valueOf(finalAmt))
                                    .replace("%commodity%", finalComm.toUpperCase()));
                        } else {
                            player.sendMessage(Vault.getMessage("commands.stocks.sell-success", "§a§l✔ §aSuccessfully sold %amount% shares of %commodity%!")
                                    .replace("%amount%", String.valueOf(finalAmt))
                                    .replace("%commodity%", finalComm.toUpperCase()));
                        }
                        openStocks(player);
                    } else {
                        player.sendMessage(Vault.getMessage(
                                buy ? "commands.stocks.insufficient-funds" : "commands.stocks.insufficient-shares",
                                buy ? "§cYou do not have enough funds." : "§cYou do not own enough shares."));
                        VaultXVisuals.playFailureSound(player);
                    }
                }));
            }
        } else if (slot >= 28 && slot <= 34) {
            ItemStack clickedItem = event.getCurrentItem();
            if (clickedItem == null || clickedItem.getType() != Material.CHEST)
                return;

            final double finalAmt = amount;
            final String playerLockKey = "p:" + player.getUniqueId() + ":slot:" + slot;
            if (!activeBankShareTx.add(playerLockKey)) {
                return;
            }
            // Extract ItemMeta display name synchronously (never access ItemMeta from async thread)
            String fallbackName = null;
            if (clickedItem.hasItemMeta() && clickedItem.getItemMeta().hasDisplayName()) {
                String display = ChatColor.stripColor(clickedItem.getItemMeta().getDisplayName());
                if (display != null && display.startsWith("Shares: ")) {
                    fallbackName = display.substring(8).toLowerCase();
                }
            }
            final String syncFallbackBankName = fallbackName;

            FoliaScheduler.runAsync(plugin, () -> {
                String resolvedBankLock = null;
                boolean handedOffToSync = false;
                try {
                    List<String> playerBanks = fm.getBanksForPlayer(player.getUniqueId());
                    int bankIdx = slot - 28;
                    String bankName = null;
                    if (bankIdx >= 0 && bankIdx < playerBanks.size()) {
                        bankName = playerBanks.get(bankIdx);
                    } else if (syncFallbackBankName != null) {
                        bankName = syncFallbackBankName;
                    }
                    if (bankName == null) {
                        return;
                    }
                    final String finalBank = bankName.toLowerCase();
                    resolvedBankLock = "bank:" + finalBank;
                    if (!activeBankShareTx.add(resolvedBankLock)) {
                        return;
                    }

                    double dbBankBal = fm.getBankBalance(finalBank);
                    double outstandingShares = fm.getOutstandingBankShares(finalBank);
                    double currentShares = fm.getPlayerStockShares(player.getUniqueId(), "bank:" + finalBank);
                    final String bankLockToRelease = resolvedBankLock;

                    handedOffToSync = true;
                    FoliaScheduler.runEntitySync(plugin, player, () -> {
                        boolean handedOffBackToAsync = false;
                        try {
                            if (!player.isOnline()) {
                                return;
                            }
                            double bankBal = econ.bankBalance(finalBank).balance;
                            if (bankBal == 0.0 && !econ.bankBalance(finalBank).transactionSuccess()) {
                                bankBal = dbBankBal;
                            }
                            double sharePrice = Math.max(10.0, bankBal / 100.0);

                            if (buy) {
                                double cost = sharePrice * finalAmt;
                                double bal = econ.getBalance(player);
                                if (bal < cost) {
                                    player.sendMessage(Vault.getMessage("commands.stocks.insufficient-funds", "§cYou do not have enough funds (Cost: %cost%).")
                                            .replace("%cost%", econ.format(cost)));
                                    VaultXVisuals.playFailureSound(player);
                                    return;
                                }

                                if (outstandingShares + finalAmt > 100.0) {
                                    player.sendMessage(Vault.getMessage("commands.stocks.bank-outstanding-limit",
                                            "§cCannot buy: global limit of 100 bank shares reached."));
                                    VaultXVisuals.playFailureSound(player);
                                    return;
                                }

                                EconomyResponse wRes = econ.withdrawPlayer(player, cost);
                                if (wRes.transactionSuccess()) {
                                    EconomyResponse bDep = econ.bankDeposit(finalBank, cost);
                                    if (bDep == null || !bDep.transactionSuccess()) {
                                        econ.depositPlayer(player, cost);
                                        player.sendMessage(Vault.getMessage("commands.stocks.pay-failed", "&cPayment failed: %error%")
                                                .replace("%error%", bDep != null && bDep.errorMessage != null ? bDep.errorMessage : "Bank deposit failed"));
                                        VaultXVisuals.playFailureSound(player);
                                        return;
                                    }
                                    boolean externalEcon = !(econ instanceof net.milkbowl.vault.economy.OptimizedEconomy);
                                    double authoritativeBankBal = bDep.balance;

                                    handedOffBackToAsync = true;
                                    FoliaScheduler.runAsync(plugin, () -> {
                                        try {
                                            if (externalEcon) {
                                                fm.saveBankBalance(finalBank, authoritativeBankBal);
                                            }
                                            fm.addPlayerStockSharesAtomic(player.getUniqueId(), "bank:" + finalBank, finalAmt);
                                            fm.savePlayerTransaction(player.getUniqueId(), "WITHDRAW_BANK_SHARE_BUY", "default", cost,
                                                    finalBank.toUpperCase());
                                        } finally {
                                            activeBankShareTx.remove(playerLockKey);
                                            activeBankShareTx.remove(bankLockToRelease);
                                        }
                                    });

                                    player.sendMessage(Vault.getMessage("commands.stocks.bank-buy-success", "§a§l✔ §aSuccessfully purchased %amount% shares of bank %bank%!")
                                            .replace("%amount%", String.valueOf(finalAmt))
                                            .replace("%bank%", finalBank.toUpperCase()));
                                    openStocks(player);
                                } else {
                                    player.sendMessage(Vault.getMessage("commands.stocks.pay-failed", "&cPayment failed: %error%")
                                            .replace("%error%", wRes.errorMessage));
                                    VaultXVisuals.playFailureSound(player);
                                }
                            } else { // sell
                                if (currentShares < finalAmt) {
                                    player.sendMessage(Vault.getMessage("commands.stocks.insufficient-shares", "§cYou do not own enough shares (Available: %available%).")
                                            .replace("%available%", String.valueOf(currentShares)));
                                    VaultXVisuals.playFailureSound(player);
                                    return;
                                }

                                double payout = sharePrice * finalAmt;
                                if (bankBal < payout) {
                                    player.sendMessage(Vault.getMessage("commands.stocks.bank-insufficient-liquidity",
                                            "§cThe bank does not have enough liquidity to buy back your shares."));
                                    VaultXVisuals.playFailureSound(player);
                                    return;
                                }

                                // Atomically deduct shares in DB BEFORE paying out to prevent duplication on concurrent spam
                                handedOffBackToAsync = true;
                                FoliaScheduler.runAsync(plugin, () -> {
                                    boolean handedToPaySync = false;
                                    try {
                                        if (!fm.deductPlayerStockSharesAtomic(player.getUniqueId(), "bank:" + finalBank, finalAmt)) {
                                            return;
                                        }
                                        handedToPaySync = true;
                                        FoliaScheduler.runEntitySync(plugin, player, () -> {
                                            boolean rollingBackAsync = false;
                                            try {
                                                EconomyResponse wRes = econ.bankWithdraw(finalBank, payout);
                                                if (wRes != null && wRes.transactionSuccess()) {
                                                    EconomyResponse depRes = econ.depositPlayer(player, payout);
                                                    if (depRes != null && depRes.transactionSuccess()) {
                                                        boolean externalEcon = !(econ instanceof net.milkbowl.vault.economy.OptimizedEconomy);
                                                        double authoritativeBankBal = Math.max(0.0, wRes.balance);
                                                        rollingBackAsync = true;
                                                        FoliaScheduler.runAsync(plugin, () -> {
                                                            try {
                                                                if (externalEcon) {
                                                                    fm.saveBankBalance(finalBank, authoritativeBankBal);
                                                                }
                                                                fm.savePlayerTransaction(player.getUniqueId(), "DEPOSIT_BANK_SHARE_SELL", "default", payout,
                                                                        finalBank.toUpperCase());
                                                            } finally {
                                                                activeBankShareTx.remove(playerLockKey);
                                                                activeBankShareTx.remove(bankLockToRelease);
                                                            }
                                                        });
                                                        if (player.isOnline()) {
                                                            player.sendMessage(Vault.getMessage("commands.stocks.bank-sell-success", "§a§l✔ §aSuccessfully sold %amount% shares of bank %bank%!")
                                                                    .replace("%amount%", String.valueOf(finalAmt))
                                                                    .replace("%bank%", finalBank.toUpperCase()));
                                                            openStocks(player);
                                                        }
                                                        return;
                                                    }
                                                    econ.bankDeposit(finalBank, payout);
                                                }
                                                rollingBackAsync = true;
                                                FoliaScheduler.runAsync(plugin, () -> {
                                                    try {
                                                        fm.addPlayerStockSharesAtomic(player.getUniqueId(), "bank:" + finalBank, finalAmt);
                                                    } finally {
                                                        activeBankShareTx.remove(playerLockKey);
                                                        activeBankShareTx.remove(bankLockToRelease);
                                                    }
                                                });
                                                if (player.isOnline()) {
                                                    player.sendMessage(Vault.getMessage("commands.stocks.buyback-failed", "&cBuyback failed: %error%")
                                                            .replace("%error%", wRes != null && wRes.errorMessage != null ? wRes.errorMessage : "Transaction failed"));
                                                    VaultXVisuals.playFailureSound(player);
                                                }
                                            } finally {
                                                if (!rollingBackAsync) {
                                                    activeBankShareTx.remove(playerLockKey);
                                                    activeBankShareTx.remove(bankLockToRelease);
                                                }
                                            }
                                        });
                                    } finally {
                                        if (!handedToPaySync) {
                                            activeBankShareTx.remove(playerLockKey);
                                            activeBankShareTx.remove(bankLockToRelease);
                                        }
                                    }
                                });
                            }
                        } finally {
                            if (!handedOffBackToAsync) {
                                activeBankShareTx.remove(playerLockKey);
                                activeBankShareTx.remove(bankLockToRelease);
                            }
                        }
                    });
                } finally {
                    if (!handedOffToSync) {
                        activeBankShareTx.remove(playerLockKey);
                        if (resolvedBankLock != null) {
                            activeBankShareTx.remove(resolvedBankLock);
                        }
                    }
                }
            });
        }
    }
}
