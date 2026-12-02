package net.milkbowl.vault.command.subcommands;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.command.SubCommand;
import net.milkbowl.vault.command.VaultXCommand;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

public class PayOfflineSubCommand implements SubCommand {

    private final VaultXCommand parent;

    public PayOfflineSubCommand(VaultXCommand parent) {
        this.parent = parent;
    }

    @Override
    public String getName() {
        return "payoffline";
    }

    @Override
    public List<String> getAliases() {
        return Collections.singletonList("payout");
    }

    @Override
    public String getPermission() {
        return "vault.admin.payoffline";
    }

    @Override
    public boolean execute(CommandSender sender, String label, String[] args) {
        if (!sender.hasPermission("vault.admin.payoffline")) {
            sender.sendMessage(parent.getMsg("general.no-permission", "§cYou do not have permission to execute this command!"));
            return true;
        }
        if (Vault.getMailboxAPI() == null) {
            sender.sendMessage(parent.getMsg("commands.payoffline.disabled", "§cMailbox module is disabled."));
            return true;
        }
        if (args.length < 4) {
            sender.sendMessage(parent.getMsg("commands.payoffline.usage",
                    "§cUsage: /vaultx payoffline <player> <currency> <amount> [reason]"));
            return true;
        }
        OfflinePlayer target = parent.resolvePlayerFast(args[1]);
        if (target == null || (target.getName() == null && !target.hasPlayedBefore())) {
            sender.sendMessage(parent.getMsg("general.player-not-found", "§cPlayer not found."));
            return true;
        }
        String currency = args[2];
        double amount;
        try {
            amount = parent.parsePositiveDouble(args[3]);
        } catch (Exception e) {
            sender.sendMessage(parent.getMsg("general.invalid-amount", "§cInvalid amount. It must be a positive number."));
            return true;
        }
        String reason = args.length > 4 ? String.join(" ", Arrays.copyOfRange(args, 4, args.length))
                : "Admin Payout";

        Vault.getMailboxAPI().sendOfflinePaymentAsync(target, currency, amount, reason).thenAccept(success -> {
            parent.runSync(() -> {
                if (success) {
                    sender.sendMessage(parent.getMsg("commands.payoffline.success",
                            "§aSuccessfully sent offline payment of §e%amount% %currency% §ato §e%player%§a!")
                            .replace("%amount%", String.format("%.2f", amount))
                            .replace("%currency%", currency)
                            .replace("%player%", target.getName() != null ? target.getName() : args[1]));
                } else {
                    sender.sendMessage(parent.getMsg("commands.payoffline.failed", "§cFailed to send offline payment."));
                }
            });
        });
        return true;
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String label, String[] args) {
        if (args.length == 2) {
            return Bukkit.getOnlinePlayers().stream()
                    .map(Player::getName)
                    .filter(n -> n.toLowerCase().startsWith(args[1].toLowerCase()))
                    .collect(Collectors.toList());
        } else if (args.length == 3 && parent.getEconomy() != null) {
            return parent.getCurrencies(parent.getEconomy()).stream()
                    .filter(c -> c.toLowerCase().startsWith(args[2].toLowerCase()))
                    .collect(Collectors.toList());
        } else if (args.length == 4) {
            return Arrays.asList("100", "500", "1000");
        }
        return Collections.emptyList();
    }
}
