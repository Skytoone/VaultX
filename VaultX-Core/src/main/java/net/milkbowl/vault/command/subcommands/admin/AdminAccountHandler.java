package net.milkbowl.vault.command.subcommands.admin;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.command.VaultXCommand;
import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import net.milkbowl.vault.economy.MultiCurrencyEconomy;
import net.milkbowl.vault.economy.OptimizedEconomy;
import net.milkbowl.vault.util.MoneyMath;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.Arrays;
import java.util.Collection;

public class AdminAccountHandler {

    private final VaultXCommand parent;

    public AdminAccountHandler(VaultXCommand parent) {
        this.parent = parent;
    }

    public boolean handleSnapshot(CommandSender sender, String[] args) {
        net.milkbowl.vault.economy.VaultSnapshotAPI snapshotAPI = Vault.getSnapshotAPI();
        if (snapshotAPI == null) {
            sender.sendMessage(parent.getMsg("commands.admin.snapshot.disabled", "§cSnapshot API is not available."));
            return true;
        }

        if (args.length < 3) {
            sender.sendMessage(parent.getMsg("commands.admin.snapshot.usage",
                    "§cUsage: /vaultx admin snapshot <create [label] | list | rollback <id> [player] | delete <id>>"));
            return true;
        }

        String sub = args[2].toLowerCase();
        if (sub.equals("create")) {
            String snapLabel = args.length >= 4
                    ? String.join(" ", Arrays.copyOfRange(args, 3, args.length))
                    : "Manual Admin Snapshot";
            sender.sendMessage(parent.getMsg("commands.admin.snapshot.creating", "§eCreating atomic economy snapshot..."));
            snapshotAPI.createSnapshotAsync(snapLabel).thenAccept(snap -> parent.runSync(() -> {
                sender.sendMessage(parent.getMsg("commands.admin.snapshot.created",
                        "§a✔ Snapshot created! ID: §e%id% §7(%accounts% accounts, Net Worth: %worth%)")
                        .replace("%id%", snap.snapshotId())
                        .replace("%accounts%", String.valueOf(snap.totalAccountsCaptured()))
                        .replace("%worth%", String.format("%.2f", snap.totalNetWorth())));
            }));
        } else if (sub.equals("list")) {
            snapshotAPI.getSnapshotsAsync(10).thenAccept(list -> parent.runSync(() -> {
                if (list.isEmpty()) {
                    sender.sendMessage(parent.getMsg("commands.admin.snapshot.list-empty", "§cNo snapshots found."));
                    return;
                }
                sender.sendMessage(parent.getMsg("commands.admin.snapshot.list-header", "§6--- VaultX Economy Snapshots ---"));
                for (var snap : list) {
                    sender.sendMessage("§e" + snap.snapshotId() + " §7- " + snap.label() + " §8("
                            + snap.totalAccountsCaptured() + " accounts, $"
                            + String.format("%.2f", snap.totalNetWorth()) + ")");
                }
            }));
        } else if (sub.equals("rollback")) {
            if (args.length < 4) {
                sender.sendMessage(parent.getMsg("commands.admin.snapshot.rollback-usage",
                        "§cUsage: /vaultx admin snapshot rollback <snapshotId> [player]"));
                return true;
            }
            String snapId = args[3];
            if (args.length >= 5) {
                String targetPlayer = args[4];
                OfflinePlayer target = parent.resolvePlayerFast(targetPlayer);
                if (target == null) {
                    sender.sendMessage(parent.getMsg("general.player-not-found", "§cPlayer not found."));
                    return true;
                }
                sender.sendMessage(parent.getMsg("commands.admin.snapshot.rolling-back-player",
                        "§eRolling back player §f%player% §eto snapshot §f%id%§e...")
                        .replace("%player%", targetPlayer).replace("%id%", snapId));
                snapshotAPI.restorePlayerSnapshotAsync(target.getUniqueId(), snapId).thenAccept(success -> parent.runSync(() -> {
                    if (success) {
                        sender.sendMessage(parent.getMsg("commands.admin.snapshot.rollback-player-success",
                                "§a✔ Successfully restored player §e%player% §ato snapshot §e%id%§a!")
                                .replace("%player%", targetPlayer).replace("%id%", snapId));
                    } else {
                        sender.sendMessage(parent.getMsg("commands.admin.snapshot.rollback-player-failed",
                                "§cFailed to restore player snapshot. Snapshot ID or player data not found."));
                    }
                }));
            } else {
                sender.sendMessage(parent.getMsg("commands.admin.snapshot.rolling-back-server",
                        "§eRolling back ENTIRE SERVER economy to snapshot §f%id%§e...").replace("%id%", snapId));
                snapshotAPI.restoreServerSnapshotAsync(snapId).thenAccept(success -> parent.runSync(() -> {
                    if (success) {
                        sender.sendMessage(parent.getMsg("commands.admin.snapshot.rollback-server-success",
                                "§a✔ SERVER ECONOMY ROLLBACK COMPLETE! All account balances restored to snapshot §e%id%§a!")
                                .replace("%id%", snapId));
                    } else {
                        sender.sendMessage(parent.getMsg("commands.admin.snapshot.rollback-server-failed",
                                "§cFailed to restore server snapshot. Invalid Snapshot ID."));
                    }
                }));
            }
        } else if (sub.equals("delete")) {
            if (args.length < 4) {
                sender.sendMessage(parent.getMsg("commands.admin.snapshot.delete-usage",
                        "§cUsage: /vaultx admin snapshot delete <snapshotId>"));
                return true;
            }
            String snapId = args[3];
            snapshotAPI.deleteSnapshotAsync(snapId).thenAccept(success -> parent.runSync(() -> {
                if (success) {
                    sender.sendMessage(parent.getMsg("commands.admin.snapshot.deleted",
                            "§a✔ Deleted snapshot §e%id%").replace("%id%", snapId));
                } else {
                    sender.sendMessage(parent.getMsg("commands.admin.snapshot.delete-failed",
                            "§cFailed to delete snapshot."));
                }
            }));
        } else {
            sender.sendMessage(parent.getMsg("commands.admin.snapshot.usage",
                    "§cUsage: /vaultx admin snapshot <create [label] | list | rollback <id> [player] | delete <id>>"));
        }
        return true;
    }

    public boolean handleFreeze(CommandSender sender, OfflinePlayer target, String targetName, String[] args) {
        StringBuilder reason = new StringBuilder();
        if (args.length >= 4) {
            for (int i = 3; i < args.length; i++) {
                if (reason.length() > 0) reason.append(" ");
                reason.append(args[i]);
            }
        } else {
            reason.append(parent.getMsg("commands.admin.freeze-reason-manual", "Manual freeze by admin"));
        }
        Vault.getFirewall().freezePlayer(target, reason.toString());
        sender.sendMessage(parent.getMsg("commands.admin.freeze-success", "§a§l✔ §aPlayer §e%player% §ahas been frozen.")
                .replace("%player%", parent.getPlayerNameSafe(target, targetName)));
        return true;
    }

    public boolean handleUnfreeze(CommandSender sender, OfflinePlayer target, String targetName) {
        Vault.getFirewall().unfreezePlayer(target);
        sender.sendMessage(parent.getMsg("commands.admin.unfreeze-success", "§a§l✔ §aPlayer §e%player% §ahas been unfrozen.")
                .replace("%player%", parent.getPlayerNameSafe(target, targetName)));
        return true;
    }

    public boolean handleGiveTakeSet(CommandSender sender, String action, OfflinePlayer target, String targetName, String[] args) {
        if (args.length < 4) {
            sender.sendMessage(parent.getMsg("commands.admin.usage-give-take-set",
                    "§cUsage: /vaultx admin [give/take/set] [player] [amount] [currency]"));
            return true;
        }

        double amount;
        try {
            amount = action.equals("set")
                    ? parent.parseSignedDouble(args[3])
                    : parent.parsePositiveDouble(args[3]);
        } catch (NumberFormatException e) {
            sender.sendMessage(parent.getMsg("general.invalid-amount", "§cInvalid amount. Must be a positive number."));
            return true;
        }

        String currency = args.length >= 5 ? args[4] : "default";
        Economy econ = parent.getEconomy();
        if (action.equals("set")) {
            double minBal = 0.0;
            double maxBal = 0.0;
            if (econ instanceof OptimizedEconomy opt) {
                minBal = opt.getLimitsConfig().getMinBalance(currency);
                maxBal = opt.getLimitsConfig().getMaxBalance(currency);
            }
            if (MoneyMath.compare(amount, minBal) < 0 || (maxBal > 0 && MoneyMath.compare(amount, maxBal) > 0)) {
                sender.sendMessage(parent.getMsg("general.invalid-amount", "§cInvalid amount. Must be a positive number."));
                return true;
            }
        }

        EconomyResponse response = null;

        if (action.equals("set") && econ instanceof OptimizedEconomy opt) {
            response = opt.setCurrencyBalance(target, currency, amount);
        } else if (currency.equalsIgnoreCase("default")) {
            switch (action) {
                case "give":
                    response = econ.depositPlayer(target, amount);
                    break;
                case "take":
                    response = econ.withdrawPlayer(target, amount);
                    break;
                case "set":
                    double current = econ.getBalance(target);
                    if (current < amount) {
                        response = econ.depositPlayer(target, amount - current);
                    } else if (current > amount) {
                        response = econ.withdrawPlayer(target, current - amount);
                    } else {
                        response = new EconomyResponse(0, current, EconomyResponse.ResponseType.SUCCESS, "");
                    }
                    break;
                default:
                    sender.sendMessage(parent.getMsg("commands.admin.invalid-action",
                            "§cUnknown action. Use give, take, set, freeze, or unfreeze."));
                    return true;
            }
        } else if (econ instanceof MultiCurrencyEconomy mcEcon) {
            switch (action) {
                case "give":
                    response = mcEcon.depositCurrencyPlayer(target, currency, amount);
                    break;
                case "take":
                    response = mcEcon.withdrawCurrencyPlayer(target, currency, amount);
                    break;
                case "set":
                    double current = mcEcon.getCurrencyBalance(target, currency);
                    if (current < amount) {
                        response = mcEcon.depositCurrencyPlayer(target, currency, amount - current);
                    } else if (current > amount) {
                        response = mcEcon.withdrawCurrencyPlayer(target, currency, current - amount);
                    } else {
                        response = new EconomyResponse(0, current, EconomyResponse.ResponseType.SUCCESS, "");
                    }
                    break;
                default:
                    sender.sendMessage(parent.getMsg("commands.admin.invalid-action",
                            "§cUnknown action. Use give, take, set, freeze, or unfreeze."));
                    return true;
            }
        } else {
            sender.sendMessage(parent.getMsg("commands.admin.multicurrency-unsupported", "§cMulti-currency is not supported."));
            return true;
        }

        if (response != null && response.transactionSuccess()) {
            var fm = Vault.getFailoverManager();
            if (fm != null) {
                fm.invalidateLeaderboardCache(currency);
            }
            String formattedAmt = currency.equalsIgnoreCase("default")
                    ? econ.format(amount)
                    : String.format("%.2f %s", amount, parent.getCurrencyDisplayName(currency));
            sender.sendMessage(parent.getMsg("commands.admin.success-action",
                    "§a§l[VaultX] §aSuccessfully performed §e%action% §aof §f%amount% §7(%currency%) §afor §f%player%")
                    .replace("%action%", action)
                    .replace("%amount%", formattedAmt)
                    .replace("%currency%", currency)
                    .replace("%player%", parent.getPlayerNameSafe(target, targetName)));
        } else {
            sender.sendMessage(parent.getMsg("commands.admin.failure-action", "§c§l[VaultX] §cTransaction failed: %error%")
                    .replace("%error%", (response != null ? response.errorMessage : "Unknown error")));
        }
        return true;
    }

    public boolean handleGiveAll(CommandSender sender, String[] args) {
        if (args.length < 3) {
            sender.sendMessage(parent.getMsg("commands.admin.giveall-usage",
                    "§cUsage: /vaultx admin giveall <amount> [currency]"));
            return true;
        }
        double amount;
        try {
            amount = parent.parsePositiveDouble(args[2]);
        } catch (NumberFormatException e) {
            sender.sendMessage(parent.getMsg("general.invalid-amount", "§cInvalid amount. Must be a positive number."));
            return true;
        }
        String currency = args.length >= 4 ? args[3] : "default";
        Economy econ = parent.getEconomy();
        if (!currency.equalsIgnoreCase("default") && !(econ instanceof MultiCurrencyEconomy)) {
            sender.sendMessage(parent.getMsg("commands.admin.multicurrency-unsupported", "§cMulti-currency is not supported."));
            return true;
        }

        Collection<? extends Player> online = Bukkit.getOnlinePlayers();
        int count = 0;
        String formattedAmt = currency.equalsIgnoreCase("default")
                ? econ.format(amount)
                : String.format("%.2f %s", amount, parent.getCurrencyDisplayName(currency));

        for (Player target : online) {
            EconomyResponse res = currency.equalsIgnoreCase("default")
                    ? econ.depositPlayer(target, amount)
                    : ((MultiCurrencyEconomy) econ).depositCurrencyPlayer(target, currency, amount);
            if (res != null && res.transactionSuccess()) {
                count++;
                target.sendMessage(parent.getMsg("commands.admin.giveall-received",
                        "§a§l[VaultX] §aYou received &e%amount% &7(%currency%) &afrom an admin!")
                        .replace("%amount%", formattedAmt)
                        .replace("%currency%", currency));
            }
        }

        var fm = Vault.getFailoverManager();
        if (fm != null) {
            fm.invalidateLeaderboardCache(currency);
        }
        sender.sendMessage(parent.getMsg("commands.admin.giveall-success",
                "§a§l✔ [VaultX] §aGave &e%amount% &7(%currency%) &ato &e%count% &aonline player(s).")
                .replace("%amount%", formattedAmt)
                .replace("%currency%", currency)
                .replace("%count%", String.valueOf(count)));
        return true;
    }

    public boolean handleTakeAll(CommandSender sender, String[] args) {
        if (args.length < 3) {
            sender.sendMessage(parent.getMsg("commands.admin.takeall-usage",
                    "§cUsage: /vaultx admin takeall <amount> [currency]"));
            return true;
        }
        double amount;
        try {
            amount = parent.parsePositiveDouble(args[2]);
        } catch (NumberFormatException e) {
            sender.sendMessage(parent.getMsg("general.invalid-amount", "§cInvalid amount. Must be a positive number."));
            return true;
        }
        String currency = args.length >= 4 ? args[3] : "default";
        Economy econ = parent.getEconomy();
        if (!currency.equalsIgnoreCase("default") && !(econ instanceof MultiCurrencyEconomy)) {
            sender.sendMessage(parent.getMsg("commands.admin.multicurrency-unsupported", "§cMulti-currency is not supported."));
            return true;
        }

        double minBal = (econ instanceof OptimizedEconomy opt)
                ? opt.getLimitsConfig().getMinBalance(currency)
                : 0.0;

        Collection<? extends Player> online = Bukkit.getOnlinePlayers();
        int count = 0;
        for (Player target : online) {
            double current = currency.equalsIgnoreCase("default")
                    ? econ.getBalance(target)
                    : ((MultiCurrencyEconomy) econ).getCurrencyBalance(target, currency);
            double available = MoneyMath.subtract(current, minBal);
            if (MoneyMath.compare(available, 0.0) <= 0) {
                continue;
            }
            double toWithdraw = Math.min(amount, available);
            EconomyResponse res = currency.equalsIgnoreCase("default")
                    ? econ.withdrawPlayer(target, toWithdraw)
                    : ((MultiCurrencyEconomy) econ).withdrawCurrencyPlayer(target, currency, toWithdraw);
            if (res != null && res.transactionSuccess()) {
                count++;
            }
        }

        var fm = Vault.getFailoverManager();
        if (fm != null) {
            fm.invalidateLeaderboardCache(currency);
        }
        String formattedAmt = currency.equalsIgnoreCase("default")
                ? econ.format(amount)
                : String.format("%.2f %s", amount, parent.getCurrencyDisplayName(currency));
        sender.sendMessage(parent.getMsg("commands.admin.takeall-success",
                "§a§l✔ [VaultX] §aTook up to &e%amount% &7(%currency%) &afrom &e%count% &aonline player(s).")
                .replace("%amount%", formattedAmt)
                .replace("%currency%", currency)
                .replace("%count%", String.valueOf(count)));
        return true;
    }

    public boolean handleReset(CommandSender sender, String[] args) {
        if (args.length < 3) {
            sender.sendMessage(parent.getMsg("commands.admin.reset-usage",
                    "§cUsage: /vaultx admin reset <player|*> [currency] [confirm]"));
            return true;
        }
        Economy econ = parent.getEconomy();
        String targetArg = args[2];
        boolean isAll = targetArg.equals("*") || targetArg.equalsIgnoreCase("all");

        String currency = "default";
        boolean confirmed = false;
        if (args.length >= 4) {
            if (isAll && args[3].equalsIgnoreCase("confirm")) {
                confirmed = true;
            } else {
                currency = args[3];
            }
        }
        if (args.length >= 5 && args[4].equalsIgnoreCase("confirm")) {
            confirmed = true;
        }

        if (!currency.equalsIgnoreCase("default") && !(econ instanceof MultiCurrencyEconomy)) {
            sender.sendMessage(parent.getMsg("commands.admin.multicurrency-unsupported", "§cMulti-currency is not supported."));
            return true;
        }

        double startingBal = (econ instanceof OptimizedEconomy opt)
                ? opt.getLimitsConfig().getStartingBalance(currency)
                : 0.0;

        if (isAll) {
            if (!confirmed) {
                sender.sendMessage(parent.getMsg("commands.admin.reset-all-confirm",
                        "§e§l⚠ §eThis will reset ALL player balances for &f%currency%&e to starting balance (&f%amount%&e). Re-run with &cconfirm&e to proceed.")
                        .replace("%currency%", currency)
                        .replace("%amount%", String.format("%.2f", startingBal)));
                return true;
            }
            final String targetCurrency = currency;
            final double resetValue = startingBal;
            final long now = System.currentTimeMillis();
            parent.runAsync(() -> {
                var fm = Vault.getFailoverManager();
                int sqlUpdated = fm != null ? fm.resetCurrencyBalances(targetCurrency, resetValue, now) : 0;
                parent.runSync(() -> {
                    if (econ instanceof OptimizedEconomy opt) {
                        opt.clearAllCaches();
                    }
                    int onlineReset = 0;
                    for (Player online : Bukkit.getOnlinePlayers()) {
                        if (econ instanceof OptimizedEconomy opt) {
                            EconomyResponse res = opt.setCurrencyBalance(online, targetCurrency, resetValue);
                            if (res != null && res.transactionSuccess()) {
                                onlineReset++;
                            }
                        } else if (targetCurrency.equalsIgnoreCase("default")) {
                            double cur = econ.getBalance(online);
                            if (cur > resetValue) econ.withdrawPlayer(online, cur - resetValue);
                            else if (cur < resetValue) econ.depositPlayer(online, resetValue - cur);
                            onlineReset++;
                        }
                    }
                    if (fm != null) {
                        fm.invalidateLeaderboardCache(targetCurrency);
                    }
                    int totalCount = Math.max(sqlUpdated, onlineReset);
                    sender.sendMessage(parent.getMsg("commands.admin.reset-all-success",
                            "§a§l✔ [VaultX] §aReset &e%count% &aaccount(s) in currency &f%currency% &ato &e%amount%&a.")
                            .replace("%count%", String.valueOf(totalCount))
                            .replace("%currency%", targetCurrency)
                            .replace("%amount%", String.format("%.2f", resetValue)));
                });
            });
            return true;
        }

        OfflinePlayer target = parent.resolvePlayerFast(targetArg);
        if (target == null || (!net.milkbowl.vault.util.UUIDCache.hasPlayedBeforeFast(target) && !target.isOnline())) {
            sender.sendMessage(parent.getMsg("commands.admin.player-not-found", "§cPlayer '%player%' not found.")
                    .replace("%player%", targetArg));
            return true;
        }

        EconomyResponse response;
        if (econ instanceof OptimizedEconomy opt) {
            response = opt.setCurrencyBalance(target, currency, startingBal);
        } else if (currency.equalsIgnoreCase("default")) {
            double cur = econ.getBalance(target);
            if (cur > startingBal) {
                response = econ.withdrawPlayer(target, cur - startingBal);
            } else if (cur < startingBal) {
                response = econ.depositPlayer(target, startingBal - cur);
            } else {
                response = new EconomyResponse(0, startingBal, EconomyResponse.ResponseType.SUCCESS, "");
            }
        } else {
            MultiCurrencyEconomy mcEcon = (MultiCurrencyEconomy) econ;
            double cur = mcEcon.getCurrencyBalance(target, currency);
            if (cur > startingBal) {
                response = mcEcon.withdrawCurrencyPlayer(target, currency, cur - startingBal);
            } else if (cur < startingBal) {
                response = mcEcon.depositCurrencyPlayer(target, currency, startingBal - cur);
            } else {
                response = new EconomyResponse(0, startingBal, EconomyResponse.ResponseType.SUCCESS, "");
            }
        }

        if (response != null && response.transactionSuccess()) {
            var fm = Vault.getFailoverManager();
            if (fm != null) {
                fm.invalidateLeaderboardCache(currency);
            }
            String formattedAmt = currency.equalsIgnoreCase("default")
                    ? econ.format(startingBal)
                    : String.format("%.2f %s", startingBal, parent.getCurrencyDisplayName(currency));
            sender.sendMessage(parent.getMsg("commands.admin.reset-success",
                    "§a§l✔ [VaultX] §aReset &e%player%§a's balance (&7%currency%&a) to &f%amount%&a.")
                    .replace("%player%", parent.getPlayerNameSafe(target, targetArg))
                    .replace("%currency%", currency)
                    .replace("%amount%", formattedAmt));
        } else {
            sender.sendMessage(parent.getMsg("commands.admin.failure-action", "§c§l[VaultX] §cTransaction failed: %error%")
                    .replace("%error%", (response != null ? response.errorMessage : "Unknown error")));
        }
        return true;
    }
}
