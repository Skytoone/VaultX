package net.milkbowl.vault.command.subcommands;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.command.SubCommand;
import net.milkbowl.vault.command.VaultXCommand;
import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import net.milkbowl.vault.economy.MultiCurrencyEconomy;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ForkJoinPool;
import java.util.stream.Collectors;

public class StakingSubCommand implements SubCommand {

    private final VaultXCommand parent;

    public StakingSubCommand(VaultXCommand parent) {
        this.parent = parent;
    }

    @Override
    public String getName() {
        return "staking";
    }

    @Override
    public List<String> getAliases() {
        return Collections.emptyList();
    }

    @Override
    public String getPermission() {
        return "vault.command.staking";
    }

    @Override
    public boolean execute(CommandSender sender, String label, String[] args) {
        if (Vault.getStakingManager() == null) {
            sender.sendMessage(parent.getMsg("commands.staking.disabled", "§cStaking feature is not initialized."));
            return true;
        }
        if (args.length < 2) {
            sender.sendMessage(parent.getMsg("commands.staking.usage", "§cUsage: /vaultx staking <create|claim|list> ..."));
            return true;
        }
        Economy econ = parent.getEconomy();
        String sub = args[1].toLowerCase();

        if (sub.equals("create")) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(parent.getMsg("general.only-players", "§cOnly players can execute this command."));
                return true;
            }
            if (args.length < 5) {
                sender.sendMessage(parent.getMsg("commands.staking.create-usage",
                        "§cUsage: /vaultx staking create <currency> <amount> <durationDays>"));
                return true;
            }
            String curr = args[2];
            double amount;
            int days;
            try {
                amount = parent.parsePositiveDouble(args[3]);
                days = Integer.parseInt(args[4]);
            } catch (NumberFormatException e) {
                sender.sendMessage(parent.getMsg("general.invalid-amount", "§cInvalid amount. It must be a positive number."));
                return true;
            }
            int maxDays = parent.getPlugin().getConfig().getInt("staking.max-duration-days", 365);
            if (days <= 0 || days > maxDays) {
                sender.sendMessage(parent.getMsg("commands.staking.invalid-duration",
                        "§cDuration must be between 1 and %max% days.").replace("%max%", String.valueOf(maxDays)));
                return true;
            }
            Vault.getStakingManager().createStakeAsync(player, curr, amount, days,
                    (p, c) -> (econ instanceof MultiCurrencyEconomy m) ? m.getCurrencyBalance(p, c)
                            : (c.equalsIgnoreCase("default") && econ != null ? econ.getBalance(p) : 0.0),
                    (p, c, a) -> (econ instanceof MultiCurrencyEconomy m) ? m.withdrawCurrencyPlayer(p, c, a)
                            : (c.equalsIgnoreCase("default") && econ != null ? econ.withdrawPlayer(p, a)
                                    : new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Not supported")),
                    ForkJoinPool.commonPool()).thenAccept(res -> {
                        parent.runSync(() -> sender.sendMessage(
                                res.transactionSuccess() ? "§a" + res.errorMessage : "§c" + res.errorMessage));
                    });
        } else if (sub.equals("claim")) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(parent.getMsg("general.only-players", "§cOnly players can execute this command."));
                return true;
            }
            if (args.length < 3) {
                sender.sendMessage(parent.getMsg("commands.staking.claim-usage",
                        "§cUsage: /vaultx staking claim <depositId>"));
                return true;
            }
            String depositId = args[2];
            Vault.getStakingManager().claimStakeAsync(player, depositId,
                    (p, c, a) -> (econ instanceof MultiCurrencyEconomy m) ? m.depositCurrencyPlayer(p, c, a)
                            : (c.equalsIgnoreCase("default") && econ != null ? econ.depositPlayer(p, a)
                                    : new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Not supported")),
                    ForkJoinPool.commonPool()).thenAccept(res -> {
                        parent.runSync(() -> sender.sendMessage(res.transactionSuccess()
                                ? parent.getMsg("commands.staking.claim-success", "§aStake claimed!")
                                : "§c" + res.errorMessage));
                    });
        } else if (sub.equals("list")) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(parent.getMsg("general.only-players", "§cOnly players can execute this command."));
                return true;
            }
            Vault.getStakingManager().getActiveStakesAsync(player, ForkJoinPool.commonPool())
                    .thenAccept(stakes -> {
                        parent.runSync(() -> {
                            sender.sendMessage(parent.getMsg("commands.staking.list-header", "§e=== Your Active Stakes ==="));
                            if (stakes.isEmpty()) {
                                sender.sendMessage(parent.getMsg("commands.staking.list-empty", "§7You have no active stakes."));
                                return;
                            }
                            for (var s : stakes) {
                                sender.sendMessage(parent.getMsg("commands.staking.list-entry",
                                        "§7%id% §8| §a%amount% %currency% §8| Rate: §e%rate%%")
                                        .replace("%id%", s.depositId())
                                        .replace("%amount%", String.format("%.2f", s.principal()))
                                        .replace("%currency%", s.currency())
                                        .replace("%rate%", String.format("%.2f", s.interestRate() * 100.0)));
                            }
                        });
                    });
        } else {
            sender.sendMessage(parent.getMsg("commands.staking.usage", "§cUsage: /vaultx staking <create|claim|list> ..."));
        }
        return true;
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String label, String[] args) {
        if (args.length == 2) {
            return Arrays.asList("create", "claim", "list").stream()
                    .filter(s -> s.startsWith(args[1].toLowerCase()))
                    .collect(Collectors.toList());
        }
        String sub = args[1].toLowerCase();
        if (sub.equals("create")) {
            if (args.length == 3 && parent.getEconomy() != null) {
                return parent.getCurrencies(parent.getEconomy()).stream()
                        .filter(c -> c.toLowerCase().startsWith(args[2].toLowerCase()))
                        .collect(Collectors.toList());
            } else if (args.length == 4) {
                return Arrays.asList("100", "1000", "10000");
            } else if (args.length == 5) {
                return Arrays.asList("7", "30", "90");
            }
        }
        return Collections.emptyList();
    }
}
