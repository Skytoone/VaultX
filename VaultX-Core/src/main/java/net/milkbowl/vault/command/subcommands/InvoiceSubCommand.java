package net.milkbowl.vault.command.subcommands;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.command.SubCommand;
import net.milkbowl.vault.command.VaultXCommand;
import net.milkbowl.vault.economy.EconomyResponse;
import net.milkbowl.vault.economy.InvoiceManager;
import net.milkbowl.vault.economy.MultiCurrencyEconomy;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

public class InvoiceSubCommand implements SubCommand {

    private final VaultXCommand root;

    public InvoiceSubCommand(VaultXCommand root) {
        this.root = root;
    }

    @Override
    public String getName() {
        return "invoice";
    }

    @Override
    public List<String> getAliases() {
        return Arrays.asList("request", "bill");
    }

    @Override
    public String getPermission() {
        return "vault.command.invoice";
    }

    @Override
    public boolean execute(CommandSender sender, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(Vault.getMessage("commands.invoice.only-players", "§cOnly players can use invoices."));
            return true;
        }
        InvoiceManager manager = Vault.getServiceRegistry() != null ? Vault.getServiceRegistry().getInvoiceManager() : null;
        MultiCurrencyEconomy econ = Vault.getPrimaryEconomy();
        if (manager == null || econ == null) {
            player.sendMessage(Vault.getMessage("commands.invoice.unavailable", "§cInvoice service is currently unavailable."));
            return true;
        }

        if (args.length < 2) {
            player.sendMessage(Vault.getMessage("commands.invoice.usage", "§eUsage: /invoice <player> <amount> [currency] [reason]"));
            player.sendMessage(Vault.getMessage("commands.invoice.usage-sub", "§e       /invoice list | pay <id> | decline <id>"));
            return true;
        }

        String sub = args[1].toLowerCase();
        if ("list".equals(sub)) {
            var list = manager.getPendingInvoices(player.getUniqueId());
            if (list.isEmpty()) {
                player.sendMessage(Vault.getMessage("commands.invoice.none-pending", "§7You have no pending invoices."));
                return true;
            }
            player.sendMessage(Vault.getMessage("commands.invoice.header", "§6§lPending Invoices:"));
            for (var inv : list) {
                player.sendMessage(Vault.getMessage("commands.invoice.entry",
                                "§e#%id% §7from §f%sender% §7- §a%amount% %currency% §7(%reason%) §8[/vx invoice pay %id%]")
                        .replace("%id%", inv.id())
                        .replace("%sender%", inv.senderName())
                        .replace("%amount%", String.format("%.2f", inv.amount()))
                        .replace("%currency%", inv.currency())
                        .replace("%reason%", inv.reason()));
            }
            return true;
        }

        if ("pay".equals(sub) && args.length >= 3) {
            EconomyResponse res = manager.payInvoice(player, args[2], econ);
            if (res.transactionSuccess()) {
                player.sendMessage(Vault.getMessage("commands.invoice.paid", "§a[VaultX Invoice] Paid §e%amount%§a!")
                        .replace("%amount%", String.format("%.2f", res.amount)));
            } else {
                player.sendMessage("§c[VaultX Invoice] " + res.errorMessage);
            }
            return true;
        }

        if ("decline".equals(sub) && args.length >= 3) {
            if (manager.declineInvoice(player, args[2])) {
                player.sendMessage(Vault.getMessage("commands.invoice.declined", "§e[VaultX Invoice] Invoice declined."));
            } else {
                player.sendMessage(Vault.getMessage("commands.invoice.not-found", "§c[VaultX Invoice] Invoice not found."));
            }
            return true;
        }

        if (args.length < 3) {
            player.sendMessage(Vault.getMessage("commands.invoice.usage", "§eUsage: /invoice <player> <amount> [currency] [reason]"));
            return true;
        }

        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null || !target.isOnline()) {
            player.sendMessage(Vault.getMessage("commands.invoice.target-offline", "§cPlayer must be online to receive an invoice."));
            return true;
        }
        double amount;
        try {
            amount = root.parsePositiveDouble(args[2]);
        } catch (NumberFormatException e) {
            player.sendMessage(Vault.getMessage("commands.invoice.invalid-amount", "§cInvalid amount."));
            return true;
        }
        String currency = args.length >= 4 ? args[3] : "default";
        String reason = args.length >= 5 ? String.join(" ", Arrays.copyOfRange(args, 4, args.length)) : "Payment request";

        var inv = manager.createInvoice(player, target, amount, currency, reason);
        if (inv != null) {
            player.sendMessage(Vault.getMessage("commands.invoice.sent", "§a[VaultX Invoice] Sent invoice #%id% to §e%player%§a.")
                    .replace("%id%", inv.id())
                    .replace("%player%", target.getName()));
        } else {
            player.sendMessage(Vault.getMessage("commands.invoice.create-failed", "§cCould not create invoice."));
        }
        return true;
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String label, String[] args) {
        if (args.length == 2) {
            List<String> opts = new java.util.ArrayList<>(Arrays.asList("list", "pay", "decline"));
            Bukkit.getOnlinePlayers().forEach(p -> opts.add(p.getName()));
            return opts.stream().filter(s -> s.toLowerCase().startsWith(args[1].toLowerCase())).collect(Collectors.toList());
        }
        return Collections.emptyList();
    }
}
