package net.milkbowl.vault.command.subcommands;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.command.SubCommand;
import net.milkbowl.vault.command.VaultXCommand;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ForkJoinPool;
import java.util.stream.Collectors;

public class CreditSubCommand implements SubCommand {

    private final VaultXCommand parent;

    public CreditSubCommand(VaultXCommand parent) {
        this.parent = parent;
    }

    @Override
    public String getName() {
        return "credit";
    }

    @Override
    public List<String> getAliases() {
        return Collections.emptyList();
    }

    @Override
    public String getPermission() {
        return "vault.command.credit";
    }

    @Override
    public boolean execute(CommandSender sender, String label, String[] args) {
        if (Vault.getCreditManager() == null) {
            sender.sendMessage(parent.getMsg("commands.credit.disabled", "§cCredit feature is not initialized."));
            return true;
        }
        if (args.length < 2) {
            sender.sendMessage(parent.getMsg("commands.credit.usage", "§cUsage: /vaultx credit <score|limit> ..."));
            return true;
        }
        String sub = args[1].toLowerCase();
        if (sub.equals("score")) {
            OfflinePlayer target = (args.length > 2) ? parent.resolvePlayerFast(args[2])
                    : (sender instanceof Player ? (Player) sender : null);
            if (target == null) {
                sender.sendMessage(parent.getMsg("general.player-not-found", "§cPlayer not found."));
                return true;
            }
            String targetName = target.getName() != null ? target.getName() : (args.length > 2 ? args[2] : "Unknown");
            Vault.getCreditManager().updateCreditScoreAsync(target, p -> {
                Economy econ = parent.getEconomy();
                return econ != null ? econ.getBalance(p) : 0.0;
            }, ForkJoinPool.commonPool()).thenAccept(score -> {
                parent.runSync(() -> sender.sendMessage(parent.getMsg("commands.credit.score",
                        "§aCredit Score for §f%player%§a: §e%score%")
                        .replace("%player%", targetName)
                        .replace("%score%", String.valueOf(score))));
            });
        } else if (sub.equals("limit")) {
            if (!sender.hasPermission("vault.admin")) {
                sender.sendMessage(parent.getMsg("general.no-permission", "§cYou do not have permission to execute this command!"));
                return true;
            }
            if (args.length < 5) {
                sender.sendMessage(parent.getMsg("commands.credit.limit-usage",
                        "§cUsage: /vaultx credit limit <player> <currency> <limit>"));
                return true;
            }
            OfflinePlayer target = parent.resolvePlayerFast(args[2]);
            if (target == null) {
                sender.sendMessage(parent.getMsg("general.player-not-found", "§cPlayer not found."));
                return true;
            }
            String curr = args[3];
            double limit;
            try {
                limit = parent.parseNonNegativeDouble(args[4]);
            } catch (NumberFormatException e) {
                sender.sendMessage(parent.getMsg("general.invalid-amount", "§cInvalid amount. It must be a positive number."));
                return true;
            }
            Vault.getCreditManager()
                    .setOverdraftLimitAsync(target, curr, limit, ForkJoinPool.commonPool())
                    .thenAccept(res -> {
                        parent.runSync(() -> sender.sendMessage(
                                res.transactionSuccess() ? "§a" + res.errorMessage : "§c" + res.errorMessage));
                    });
        } else {
            sender.sendMessage(parent.getMsg("commands.credit.usage", "§cUsage: /vaultx credit <score|limit> ..."));
        }
        return true;
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String label, String[] args) {
        if (args.length == 2) {
            List<String> subs = sender.hasPermission("vault.admin")
                    ? Arrays.asList("score", "limit")
                    : Collections.singletonList("score");
            return subs.stream().filter(s -> s.startsWith(args[1].toLowerCase())).collect(Collectors.toList());
        }
        if (args.length == 3) {
            return Bukkit.getOnlinePlayers().stream()
                    .map(Player::getName)
                    .filter(n -> n.toLowerCase().startsWith(args[2].toLowerCase()))
                    .collect(Collectors.toList());
        }
        if (args.length == 4 && args[1].equalsIgnoreCase("limit") && parent.getEconomy() != null) {
            return parent.getCurrencies(parent.getEconomy()).stream()
                    .filter(c -> c.toLowerCase().startsWith(args[3].toLowerCase()))
                    .collect(Collectors.toList());
        }
        return Collections.emptyList();
    }
}
