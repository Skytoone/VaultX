package net.milkbowl.vault.command.subcommands;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.command.SubCommand;
import net.milkbowl.vault.command.VaultXCommand;
import net.milkbowl.vault.economy.CurrencyOrderBookManager;
import net.milkbowl.vault.economy.EconomyResponse;
import net.milkbowl.vault.economy.MultiCurrencyEconomy;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class OrderBookSubCommand implements SubCommand {

    private final VaultXCommand root;

    public OrderBookSubCommand(VaultXCommand root) {
        this.root = root;
    }

    @Override
    public String getName() {
        return "orderbook";
    }

    @Override
    public List<String> getAliases() {
        return Arrays.asList("p2pexchange", "exchangemarket");
    }

    @Override
    public String getPermission() {
        return "vault.command.exchange";
    }

    @Override
    public boolean execute(CommandSender sender, String label, String[] args) {
        CurrencyOrderBookManager manager = Vault.getServiceRegistry() != null
                ? Vault.getServiceRegistry().getCurrencyOrderBookManager()
                : null;
        MultiCurrencyEconomy econ = Vault.getPrimaryEconomy();
        if (manager == null || econ == null) {
            sender.sendMessage(Vault.getMessage("commands.orderbook.unavailable", "§cOrder book service is currently unavailable."));
            return true;
        }

        String sub = args.length >= 2 ? args[1].toLowerCase() : "list";
        if ("list".equals(sub)) {
            var orders = manager.getActiveOrders();
            if (orders.isEmpty()) {
                sender.sendMessage(Vault.getMessage("commands.orderbook.empty", "§7No active P2P currency orders."));
                return true;
            }
            sender.sendMessage(Vault.getMessage("commands.orderbook.header", "§6§lP2P Currency Order Book:"));
            for (var o : orders) {
                sender.sendMessage(Vault.getMessage("commands.orderbook.entry",
                                "§e#%id% §f%seller% §7sells §a%sellAmount% %sellCurrency% §7for §e%buyAmount% %buyCurrency% §8[/orderbook fill %id%]")
                        .replace("%id%", o.orderId())
                        .replace("%seller%", o.sellerName())
                        .replace("%sellAmount%", String.format("%.2f", o.sellAmount()))
                        .replace("%sellCurrency%", o.sellCurrency())
                        .replace("%buyAmount%", String.format("%.2f", o.buyAmount()))
                        .replace("%buyCurrency%", o.buyCurrency()));
            }
            return true;
        }

        if (!(sender instanceof Player player)) {
            sender.sendMessage(Vault.getMessage("commands.orderbook.only-players", "§cOnly players can trade on the order book."));
            return true;
        }

        if ("sell".equals(sub) && args.length >= 6) {
            try {
                double sellAmt = root.parsePositiveDouble(args[2]);
                String sellCurr = args[3];
                double buyAmt = root.parsePositiveDouble(args[4]);
                String buyCurr = args[5];
                var order = manager.createOrder(player, sellCurr, sellAmt, buyCurr, buyAmt, econ);
                if (order != null) {
                    player.sendMessage(Vault.getMessage("commands.orderbook.create-success",
                                    "§a[VaultX OrderBook] Created order #%id%!")
                            .replace("%id%", order.orderId()));
                } else {
                    player.sendMessage(Vault.getMessage("commands.orderbook.create-failed",
                            "§c[VaultX OrderBook] Could not create order (check balance and currencies)."));
                }
            } catch (NumberFormatException e) {
                player.sendMessage(Vault.getMessage("commands.orderbook.invalid-amounts", "§cInvalid amounts."));
            }
            return true;
        }

        if ("fill".equals(sub) && args.length >= 3) {
            EconomyResponse res = manager.fillOrder(player, args[2], econ);
            if (res.transactionSuccess()) {
                player.sendMessage("§a[VaultX OrderBook] " + res.errorMessage);
            } else {
                player.sendMessage("§c[VaultX OrderBook] " + res.errorMessage);
            }
            return true;
        }

        if ("cancel".equals(sub) && args.length >= 3) {
            EconomyResponse res = manager.cancelOrder(player, args[2], econ);
            if (res.transactionSuccess()) {
                player.sendMessage(Vault.getMessage("commands.orderbook.cancel-success",
                        "§e[VaultX OrderBook] Order cancelled and funds refunded."));
            } else {
                player.sendMessage("§c[VaultX OrderBook] " + res.errorMessage);
            }
            return true;
        }

        sender.sendMessage(Vault.getMessage("commands.orderbook.usage",
                "§eUsage: /orderbook list | sell <amt> <curr> <forAmt> <forCurr> | fill <id> | cancel <id>"));
        return true;
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String label, String[] args) {
        if (args.length == 2) {
            return Arrays.asList("list", "sell", "fill", "cancel");
        }
        return Collections.emptyList();
    }
}
