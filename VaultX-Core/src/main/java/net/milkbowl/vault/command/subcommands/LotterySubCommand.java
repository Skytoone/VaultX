package net.milkbowl.vault.command.subcommands;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.command.SubCommand;
import net.milkbowl.vault.command.VaultXCommand;
import net.milkbowl.vault.economy.EconomyResponse;
import net.milkbowl.vault.economy.LotteryManager;
import net.milkbowl.vault.economy.MultiCurrencyEconomy;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class LotterySubCommand implements SubCommand {

    private final VaultXCommand root;

    public LotterySubCommand(VaultXCommand root) {
        this.root = root;
    }

    @Override
    public String getName() {
        return "lottery";
    }

    @Override
    public List<String> getAliases() {
        return Collections.singletonList("jackpot");
    }

    @Override
    public String getPermission() {
        return "vault.command.lottery";
    }

    @Override
    public boolean execute(CommandSender sender, String label, String[] args) {
        LotteryManager manager = Vault.getServiceRegistry() != null ? Vault.getServiceRegistry().getLotteryManager() : null;
        MultiCurrencyEconomy econ = Vault.getPrimaryEconomy();
        if (manager == null || econ == null) {
            sender.sendMessage(Vault.getMessage("commands.lottery.unavailable", "§cLottery service is currently unavailable."));
            return true;
        }

        String sub = args.length >= 2 ? args[1].toLowerCase() : "info";
        if ("info".equals(sub)) {
            int myTickets = (sender instanceof Player p) ? manager.getPlayerTickets(p.getUniqueId()) : 0;
            sender.sendMessage(Vault.getMessage("commands.lottery.header", "§6§lVaultX Lottery"));
            sender.sendMessage(Vault.getMessage("commands.lottery.info-pot",
                            "§7Current Pot: §e%pot% %currency% §7| Total Tickets: §f%tickets%")
                    .replace("%pot%", String.format("%.2f", manager.getCurrentPot()))
                    .replace("%currency%", manager.getCurrency())
                    .replace("%tickets%", String.valueOf(manager.getTotalTickets())));
            sender.sendMessage(Vault.getMessage("commands.lottery.info-price",
                            "§7Ticket Price: §a%price% %currency% §7| Your Tickets: §b%owned%/%max%")
                    .replace("%price%", String.format("%.2f", manager.getTicketPrice()))
                    .replace("%currency%", manager.getCurrency())
                    .replace("%owned%", String.valueOf(myTickets))
                    .replace("%max%", String.valueOf(manager.getMaxTicketsPerPlayer())));
            sender.sendMessage(Vault.getMessage("commands.lottery.info-hint", "§7Use §e/lottery buy <count> §7to enter!"));
            return true;
        }

        if ("buy".equals(sub)) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(Vault.getMessage("commands.lottery.only-players", "§cOnly players can buy lottery tickets."));
                return true;
            }
            int count = 1;
            if (args.length >= 3) {
                try {
                    count = Integer.parseInt(args[2]);
                } catch (NumberFormatException e) {
                    player.sendMessage(Vault.getMessage("commands.lottery.invalid-count", "§cInvalid ticket count."));
                    return true;
                }
            }
            EconomyResponse res = manager.buyTickets(player, count, econ);
            if (res.transactionSuccess()) {
                player.sendMessage(Vault.getMessage("commands.lottery.purchased",
                                "§a[VaultX Lottery] Purchased §e%count% §aticket(s) for §e%amount% %currency%§a!")
                        .replace("%count%", String.valueOf(count))
                        .replace("%amount%", String.format("%.2f", res.amount))
                        .replace("%currency%", manager.getCurrency()));
            } else {
                player.sendMessage("§c[VaultX Lottery] " + res.errorMessage);
            }
            return true;
        }

        if ("draw".equals(sub)) {
            if (!sender.hasPermission("vault.admin")) {
                sender.sendMessage(Vault.getMessage("commands.lottery.no-permission", "§cMissing permission: vault.admin"));
                return true;
            }
            LotteryManager.DrawResult result = manager.drawWinner(econ);
            if (!result.drawn()) {
                sender.sendMessage("§e[VaultX Lottery] " + result.message());
            }
            return true;
        }

        sender.sendMessage(Vault.getMessage("commands.lottery.usage", "§eUsage: /lottery [info|buy <count>|draw]"));
        return true;
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String label, String[] args) {
        if (args.length == 2) {
            return Arrays.asList("info", "buy", "draw");
        }
        return Collections.emptyList();
    }
}
