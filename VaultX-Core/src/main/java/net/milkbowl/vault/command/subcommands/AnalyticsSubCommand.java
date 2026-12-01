package net.milkbowl.vault.command.subcommands;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.command.SubCommand;
import net.milkbowl.vault.command.VaultXCommand;
import org.bukkit.command.CommandSender;

import java.util.Collections;
import java.util.List;

public class AnalyticsSubCommand implements SubCommand {

    private final VaultXCommand parent;

    public AnalyticsSubCommand(VaultXCommand parent) {
        this.parent = parent;
    }

    @Override
    public String getName() {
        return "analytics";
    }

    @Override
    public List<String> getAliases() {
        return Collections.emptyList();
    }

    @Override
    public String getPermission() {
        return "vault.admin.analytics";
    }

    @Override
    public boolean execute(CommandSender sender, String label, String[] args) {
        if (!sender.hasPermission("vault.admin.analytics")) {
            sender.sendMessage(parent.getMsg("general.no-permission", "§cYou do not have permission to execute this command!"));
            return true;
        }
        if (Vault.getAnalyticsAPI() == null) {
            sender.sendMessage(parent.getMsg("commands.analytics.disabled", "§cAnalytics module is unavailable."));
            return true;
        }
        String currency = args.length > 1 ? args[1] : "default";
        Vault.getAnalyticsAPI().getTotalSupplyAsync(currency).thenAccept(total -> {
            Vault.getAnalyticsAPI().getAverageBalanceAsync(currency).thenAccept(avg -> {
                Vault.getAnalyticsAPI().getVolume24hAsync(currency).thenAccept(vol -> {
                    parent.runSync(() -> {
                        sender.sendMessage("§8§m--------------------------------------------------");
                        sender.sendMessage(parent.getMsg("commands.analytics.header", "§e§lVaultX Analytics §7(%currency%)")
                                .replace("%currency%", currency.toUpperCase()));
                        sender.sendMessage(parent.getMsg("commands.analytics.total-supply", "§7• Total Supply: §a%amount%")
                                .replace("%amount%", String.format("%.2f", total)));
                        sender.sendMessage(parent.getMsg("commands.analytics.avg-balance", "§7• Avg Balance: §a%amount%")
                                .replace("%amount%", String.format("%.2f", avg)));
                        sender.sendMessage(parent.getMsg("commands.analytics.volume-24h", "§7• 24h Volume: §a%amount%")
                                .replace("%amount%", String.format("%.2f", vol)));
                        sender.sendMessage("§8§m--------------------------------------------------");
                    });
                });
            });
        });
        return true;
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String label, String[] args) {
        if (args.length == 2 && parent.getEconomy() != null) {
            return parent.getCurrencies(parent.getEconomy()).stream()
                    .filter(c -> c.toLowerCase().startsWith(args[1].toLowerCase()))
                    .collect(java.util.stream.Collectors.toList());
        }
        return Collections.emptyList();
    }
}
