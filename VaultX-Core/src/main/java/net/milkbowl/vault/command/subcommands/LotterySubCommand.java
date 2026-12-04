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
            sender.sendMessage("§cLottery service is currently unavailable.");
            return true;
        }

        String sub = args.length >= 2 ? args[1].toLowerCase() : "info";
        if ("info".equals(sub)) {
            int myTickets = (sender instanceof Player p) ? manager.getPlayerTickets(p.getUniqueId()) : 0;
            sender.sendMessage("§6§lVaultX Lottery");
            sender.sendMessage(String.format("§7Current Pot: §e%.2f %s §7| Total Tickets: §f%d",
                    manager.getCurrentPot(), manager.getCurrency(), manager.getTotalTickets()));
            sender.sendMessage(String.format("§7Ticket Price: §a%.2f %s §7| Your Tickets: §b%d/%d",
                    manager.getTicketPrice(), manager.getCurrency(), myTickets, manager.getMaxTicketsPerPlayer()));
            sender.sendMessage("§7Use §e/lottery buy <count> §7to enter!");
            return true;
        }

        if ("buy".equals(sub)) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage("§cOnly players can buy lottery tickets.");
                return true;
            }
            int count = 1;
            if (args.length >= 3) {
                try {
                    count = Integer.parseInt(args[2]);
                } catch (NumberFormatException e) {
                    player.sendMessage("§cInvalid ticket count.");
                    return true;
                }
            }
            EconomyResponse res = manager.buyTickets(player, count, econ);
            if (res.transactionSuccess()) {
                player.sendMessage("§a[VaultX Lottery] Purchased §e" + count + " §aticket(s) for §e" + String.format("%.2f %s", res.amount, manager.getCurrency()) + "§a!");
            } else {
                player.sendMessage("§c[VaultX Lottery] " + res.errorMessage);
            }
            return true;
        }

        if ("draw".equals(sub)) {
            if (!sender.hasPermission("vault.admin")) {
                sender.sendMessage("§cMissing permission: vault.admin");
                return true;
            }
            LotteryManager.DrawResult result = manager.drawWinner(econ);
            if (!result.drawn()) {
                sender.sendMessage("§e[VaultX Lottery] " + result.message());
            }
            return true;
        }

        sender.sendMessage("§eUsage: /lottery [info|buy <count>|draw]");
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
