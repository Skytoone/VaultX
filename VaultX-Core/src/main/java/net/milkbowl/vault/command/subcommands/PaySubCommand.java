package net.milkbowl.vault.command.subcommands;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.command.SubCommand;
import net.milkbowl.vault.command.VaultXCommand;
import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import net.milkbowl.vault.economy.MultiCurrencyEconomy;
import net.milkbowl.vault.economy.OptimizedEconomy;
import net.milkbowl.vault.economy.PaySettingsManager;
import net.milkbowl.vault.util.MoneyMath;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

public class PaySubCommand implements SubCommand {

    private final VaultXCommand parent;

    public PaySubCommand(VaultXCommand parent) {
        this.parent = parent;
    }

    @Override
    public String getName() {
        return "pay";
    }

    @Override
    public List<String> getAliases() {
        return Collections.emptyList();
    }

    @Override
    public String getPermission() {
        return "vault.command.pay";
    }

    @Override
    public boolean execute(CommandSender sender, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(parent.getMsg("general.only-players", "§cOnly players can execute this command."));
            return true;
        }

        Economy econ = parent.getEconomy();
        if (econ == null) {
            sender.sendMessage(parent.getMsg("general.economy-not-found", "§cNo economy provider registered!"));
            return true;
        }

        if (args.length == 2) {
            String sub = args[1].toLowerCase();
            if (sub.equals("toggle")) {
                if (!parent.checkPermission(sender, "paytoggle", "vault.command.paytoggle")) {
                    return true;
                }
                return new PayToggleSubCommand(parent).execute(sender, label, args);
            }
            PaySettingsManager paySettings = Vault.getPaySettingsManager();
            if (sub.equals("cancel")) {
                if (paySettings != null && paySettings.cancelPendingConfirmation(player.getUniqueId())) {
                    sender.sendMessage(parent.getMsg("commands.pay.confirm-cancelled",
                            "&e&l[VaultX] &ePending payment cancelled."));
                } else {
                    sender.sendMessage(parent.getMsg("commands.pay.confirm-none",
                            "&cYou have no pending payment confirmation."));
                }
                return true;
            }
            if (sub.equals("confirm")) {
                if (paySettings == null) {
                    sender.sendMessage(parent.getMsg("commands.pay.confirm-none",
                            "&cYou have no pending payment confirmation."));
                    return true;
                }
                PaySettingsManager.PendingPayment pending = paySettings.consumePendingConfirmation(player.getUniqueId());
                if (pending == null) {
                    sender.sendMessage(parent.getMsg("commands.pay.confirm-none",
                            "&cYou have no pending payment confirmation."));
                    return true;
                }
                OfflinePlayer pendingTarget = Bukkit.getOfflinePlayer(pending.targetUuid());
                if (pendingTarget == null) {
                    pendingTarget = parent.resolvePlayerFast(pending.targetName());
                }
                if (pendingTarget == null) {
                    sender.sendMessage(parent.getMsg("general.player-not-found", "§cPlayer not found."));
                    return true;
                }
                return executePayment(player, label, econ, pendingTarget, pending.targetName(),
                        pending.amount(), pending.currency(), true);
            }
        }

        if (args.length < 3) {
            sender.sendMessage(parent.getMsg("commands.pay.usage", "&cUsage: /vaultx pay <player> <amount> [currency]"));
            return true;
        }

        OfflinePlayer target = parent.resolvePlayerFast(args[1]);
        if (target == null || (!net.milkbowl.vault.util.UUIDCache.hasPlayedBeforeFast(target) && !target.isOnline())) {
            sender.sendMessage(parent.getMsg("general.player-not-found", "§cPlayer not found."));
            return true;
        }

        if (player.getUniqueId().equals(target.getUniqueId())) {
            sender.sendMessage(parent.getMsg("commands.pay.self-pay", "&cYou cannot send money to yourself."));
            return true;
        }

        double amount;
        try {
            amount = parent.parsePositiveDouble(args[2]);
        } catch (NumberFormatException e) {
            sender.sendMessage(parent.getMsg("general.invalid-amount", "&cInvalid amount. It must be a positive number."));
            return true;
        }

        String currency = args.length >= 4 ? args[3] : "default";
        String targetName = target.getName() != null ? target.getName() : args[1];
        return executePayment(player, label, econ, target, targetName, amount, currency, false);
    }

    private boolean executePayment(Player player, String label, Economy econ, OfflinePlayer target,
                                   String targetName, double amount, String currency, boolean confirmed) {
        PaySettingsManager paySettings = Vault.getPaySettingsManager();

        if (paySettings != null) {
            if (paySettings.isPayDisabled(target.getUniqueId())
                    && !player.hasPermission("vault.pay.bypass-toggle")) {
                player.sendMessage(parent.getMsg("commands.pay.target-disabled",
                        "&c&l✖ &cPlayer &e%player% &chas disabled incoming payments.")
                        .replace("%player%", targetName));
                return true;
            }

            if (!player.hasPermission("vault.pay.bypass-cooldown")) {
                long remaining = paySettings.getRemainingCooldownSeconds(player.getUniqueId());
                if (remaining > 0) {
                    player.sendMessage(parent.getMsg("commands.pay.cooldown",
                            "&cPlease wait &e%seconds%s &cbefore sending another payment.")
                            .replace("%seconds%", String.valueOf(remaining)));
                    return true;
                }
            }

            double minAmount = paySettings.getMinAmount();
            if (minAmount > 0 && MoneyMath.compare(amount, minAmount) < 0) {
                player.sendMessage(parent.getMsg("commands.pay.below-min",
                        "&cMinimum payment amount is &e%min%&c.")
                        .replace("%min%", formatCurrencyValue(econ, minAmount, currency)));
                return true;
            }

            double maxAmount = paySettings.getMaxAmount();
            if (maxAmount > 0 && MoneyMath.compare(amount, maxAmount) > 0) {
                player.sendMessage(parent.getMsg("commands.pay.above-max",
                        "&cMaximum payment amount is &e%max%&c.")
                        .replace("%max%", formatCurrencyValue(econ, maxAmount, currency)));
                return true;
            }
        }

        double senderBalance;
        if (currency.equalsIgnoreCase("default")) {
            senderBalance = econ.getBalance(player);
        } else if (econ instanceof MultiCurrencyEconomy mcEcon) {
            senderBalance = mcEcon.getCurrencyBalance(player, currency);
        } else {
            player.sendMessage(parent.getMsg("general.economy-not-found", "§cNo economy provider is registered!"));
            return true;
        }

        double minBalance = 0.0;
        if (econ instanceof OptimizedEconomy optEcon) {
            minBalance = optEcon.getLimitsConfig().getMinBalance(currency);
        }
        if (MoneyMath.compare(MoneyMath.subtract(senderBalance, amount), minBalance) < 0) {
            player.sendMessage(parent.getMsg("commands.pay.insufficient-funds", "&cYou do not have enough funds."));
            return true;
        }

        if (!confirmed && paySettings != null) {
            double threshold = paySettings.getConfirmThreshold();
            if (threshold > 0 && MoneyMath.compare(amount, threshold) >= 0) {
                paySettings.createPendingConfirmation(player.getUniqueId(), target.getUniqueId(),
                        targetName, amount, currency);
                String formattedPromptAmt = formatCurrencyValue(econ, amount, currency);
                String confirmPrefix = (label.equalsIgnoreCase("vx") || label.equalsIgnoreCase("vaultx"))
                        ? label + " pay"
                        : label;
                player.sendMessage(parent.getMsg("commands.pay.confirm-prompt",
                        "&e&l⚠ &eYou are about to send &f%amount% &eto &f%receiver%&e. Type &a/%label% confirm &eto confirm or &c/%label% cancel &ewithin &f%seconds%s&e.")
                        .replace("%amount%", formattedPromptAmt)
                        .replace("%receiver%", targetName)
                        .replace("%label%", confirmPrefix)
                        .replace("%seconds%", String.valueOf(paySettings.getConfirmTimeoutSeconds())));
                return true;
            }
        }

        double tax = 0;
        double depositAmount = amount;
        net.milkbowl.vault.economy.CentralBankManager cb = Vault.getCentralBankManager();
        if (cb != null && cb.isTaxesEnabled()) {
            double taxPct = cb.getPayTaxPercent();
            if (taxPct > 0) {
                tax = amount * (taxPct / 100.0);
                depositAmount = amount - tax;
            }
        }

        EconomyResponse withdrawRes;
        boolean targetOnline = target.isOnline() && target.getPlayer() != null;

        if (currency.equalsIgnoreCase("default")) {
            withdrawRes = econ.withdrawPlayer(player, amount);
            if (withdrawRes.transactionSuccess()) {
                if (targetOnline || Vault.getMailboxManager() == null) {
                    EconomyResponse depositRes = econ.depositPlayer(target, depositAmount);
                    if (!depositRes.transactionSuccess()) {
                        econ.depositPlayer(player, amount);
                        player.sendMessage(parent.getMsg("commands.pay.deposit-failed",
                                "§cFailed to deposit funds into recipient's account."));
                        return true;
                    }
                } else {
                    Vault.getMailboxManager().sendOfflineMail(target.getUniqueId(), player.getName(),
                            "Payment received from " + player.getName(), depositAmount, "default");
                }

                if (tax > 0 && cb != null) {
                    econ.bankDeposit(cb.getTreasuryAccount(), tax);
                }

                if (Vault.getFirewall() != null) {
                    Vault.getFirewall().recordTransfer(player, target, amount);
                }
                var fm = Vault.getFailoverManager();
                if (fm != null) {
                    final double transferred = depositAmount;
                    net.milkbowl.vault.util.FoliaScheduler.runAsync(parent.getPlugin(), () ->
                            fm.savePlayerTransfer(player.getUniqueId(), target.getUniqueId(), "default", transferred, "PAY"));
                }
            } else {
                player.sendMessage(parent.getMsg("commands.pay.tx-failed", "&cTransaction failed: %error%")
                        .replace("%error%", withdrawRes.errorMessage));
                return true;
            }
        } else if (econ instanceof MultiCurrencyEconomy mcEcon) {
            withdrawRes = mcEcon.withdrawCurrencyPlayer(player, currency, amount);
            if (withdrawRes.transactionSuccess()) {
                if (targetOnline || Vault.getMailboxManager() == null) {
                    EconomyResponse depositRes = mcEcon.depositCurrencyPlayer(target, currency, depositAmount);
                    if (!depositRes.transactionSuccess()) {
                        mcEcon.depositCurrencyPlayer(player, currency, amount);
                        player.sendMessage(parent.getMsg("commands.pay.deposit-failed",
                                "§cFailed to deposit funds into recipient's account."));
                        return true;
                    }
                } else {
                    Vault.getMailboxManager().sendOfflineMail(target.getUniqueId(), player.getName(),
                            "Payment received from " + player.getName(), depositAmount, currency);
                }

                if (tax > 0 && cb != null) {
                    double rate = Vault.getExchangeRateManager() != null
                            ? Vault.getExchangeRateManager().getRate(currency) : 1.0;
                    double taxInDefault = tax * rate;
                    econ.bankDeposit(cb.getTreasuryAccount(), taxInDefault);
                }

                if (Vault.getFirewall() != null) {
                    double rate = Vault.getExchangeRateManager() != null
                            ? Vault.getExchangeRateManager().getRate(currency) : 1.0;
                    double amountInDefault = amount * rate;
                    Vault.getFirewall().recordTransfer(player, target, amountInDefault);
                }
                var fm = Vault.getFailoverManager();
                if (fm != null) {
                    final double transferred = depositAmount;
                    final String currName = currency;
                    net.milkbowl.vault.util.FoliaScheduler.runAsync(parent.getPlugin(), () ->
                            fm.savePlayerTransfer(player.getUniqueId(), target.getUniqueId(), currName, transferred, "PAY"));
                }
            } else {
                player.sendMessage(parent.getMsg("commands.pay.tx-failed", "&cTransaction failed: %error%")
                        .replace("%error%", withdrawRes.errorMessage));
                return true;
            }
        } else {
            player.sendMessage(parent.getMsg("general.economy-not-found", "§cNo economy provider is registered!"));
            return true;
        }

        if (paySettings != null) {
            paySettings.recordPaymentNow(player.getUniqueId());
        }

        String formattedAmount = formatCurrencyValue(econ, amount, currency);
        String formattedTax = String.format("%.2f %s", tax, parent.getCurrencyDisplayName(currency));

        if (tax > 0) {
            String msg = parent.getMsg("commands.pay.success-sender",
                    "&a&l✔ &aYou sent &e%amount% &ato &e%receiver%&a.")
                    .replace("%amount%", formattedAmount)
                    .replace("%receiver%", target.getName() != null ? target.getName() : targetName);
            String taxMsg = parent.getMsg("commands.pay.fee-applied", " &7(including &e%fee% &7tax)")
                    .replace("%fee%", formattedTax);
            player.sendMessage(msg + taxMsg);
        } else {
            player.sendMessage(parent.getMsg("commands.pay.success-sender", "&a&l✔ &aYou sent &e%amount% &ato &e%receiver%&a.")
                    .replace("%amount%", formattedAmount)
                    .replace("%receiver%", target.getName() != null ? target.getName() : targetName));
        }

        if (targetOnline && target.getPlayer() != null) {
            String formattedDep = formatCurrencyValue(econ, depositAmount, currency);
            target.getPlayer().sendMessage(parent.getMsg("commands.pay.success-receiver",
                    "&a&l✔ &aYou received &e%amount% &afrom &e%sender%&a.")
                    .replace("%amount%", formattedDep)
                    .replace("%sender%", player.getName()));
        }
        return true;
    }

    private String formatCurrencyValue(Economy econ, double amount, String currency) {
        return currency.equalsIgnoreCase("default")
                ? econ.format(amount)
                : String.format("%.2f %s", amount, parent.getCurrencyDisplayName(currency));
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String label, String[] args) {
        Economy econ = parent.getEconomy();
        if (args.length == 2) {
            List<String> options = new ArrayList<>();
            for (Player online : Bukkit.getOnlinePlayers()) {
                options.add(online.getName());
            }
            options.add("confirm");
            options.add("cancel");
            options.add("toggle");
            String prefix = args[1].toLowerCase();
            return options.stream()
                    .filter(name -> name.toLowerCase().startsWith(prefix))
                    .collect(Collectors.toList());
        } else if (args.length == 3) {
            String prefix = args[2].toLowerCase();
            return Arrays.asList("100", "1k", "10k", "100k").stream()
                    .filter(s -> s.toLowerCase().startsWith(prefix))
                    .collect(Collectors.toList());
        } else if (args.length == 4 && econ != null) {
            return parent.getCurrencies(econ).stream()
                    .filter(s -> s.toLowerCase().startsWith(args[3].toLowerCase()))
                    .collect(Collectors.toList());
        }
        return Collections.emptyList();
    }
}
