package net.milkbowl.vault.command.subcommands;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.command.SubCommand;
import net.milkbowl.vault.command.VaultXCommand;
import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import net.milkbowl.vault.economy.MultiCurrencyEconomy;
import net.milkbowl.vault.util.FoliaScheduler;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ForkJoinPool;
import java.util.stream.Collectors;

public class AuctionSubCommand implements SubCommand {

    private final VaultXCommand parent;

    public AuctionSubCommand(VaultXCommand parent) {
        this.parent = parent;
    }

    @Override
    public String getName() {
        return "auction";
    }

    @Override
    public List<String> getAliases() {
        return Collections.emptyList();
    }

    @Override
    public String getPermission() {
        return "vault.command.auction";
    }

    @Override
    public boolean execute(CommandSender sender, String label, String[] args) {
        if (Vault.getAuctionManager() == null) {
            sender.sendMessage(parent.getMsg("commands.auction.disabled", "§cAuction feature is not initialized."));
            return true;
        }
        if (args.length < 2) {
            sender.sendMessage(parent.getMsg("commands.auction.usage", "§cUsage: /vaultx auction <create|bid|cancel|list> ..."));
            return true;
        }

        Economy econ = parent.getEconomy();
        String sub = args[1].toLowerCase();

        if (sub.equals("create")) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(parent.getMsg("general.only-players", "§cOnly players can execute this command."));
                return true;
            }
            if (args.length < 4) {
                sender.sendMessage(parent.getMsg("commands.auction.create-usage",
                        "§cUsage: /vaultx auction create <startingPrice> <durationMinutes> [currency]"));
                return true;
            }
            double price;
            long minutes;
            try {
                price = parent.parsePositiveDouble(args[2]);
                minutes = Long.parseLong(args[3]);
            } catch (NumberFormatException e) {
                sender.sendMessage(parent.getMsg("general.invalid-amount", "§cInvalid amount. It must be a positive number."));
                return true;
            }
            long maxMinutes = parent.getPlugin().getConfig().getLong("auctions.max-duration-minutes", 10080L);
            if (minutes <= 0L || minutes > maxMinutes) {
                sender.sendMessage(parent.getMsg("commands.auction.invalid-duration",
                        "§cDuration must be between 1 and %max% minutes.").replace("%max%", String.valueOf(maxMinutes)));
                return true;
            }
            String curr = args.length > 4 ? args[4] : "default";
            @SuppressWarnings("deprecation")
            ItemStack handItem = player.getInventory().getItemInHand();
            if (handItem == null || handItem.getType() == Material.AIR || handItem.getAmount() <= 0) {
                sender.sendMessage(parent.getMsg("commands.auction.hold-item", "§cHold an item in your main hand to list in auction."));
                return true;
            }

            // Atomically clone & remove item from hand BEFORE starting async creation to prevent hotbar/drop duplication
            final ItemStack itemSnapshot = handItem.clone();
            @SuppressWarnings("deprecation")
            ItemStack cleared = null;
            player.getInventory().setItemInHand(cleared);

            Vault.getAuctionManager().createAuctionAsync(player, itemSnapshot, curr, price, minutes, ForkJoinPool.commonPool())
                    .thenAccept(listing -> {
                        FoliaScheduler.runEntitySync(parent.getPlugin(), player, () -> {
                            if (listing != null) {
                                sender.sendMessage(parent.getMsg("commands.auction.created",
                                        "§aAuction created successfully! ID: §e%id%").replace("%id%", listing.auctionId()));
                            } else {
                                // Restore item if auction creation failed
                                if (player.isOnline()) {
                                    Map<Integer, ItemStack> leftover = player.getInventory().addItem(itemSnapshot);
                                    for (ItemStack rem : leftover.values()) {
                                        player.getWorld().dropItemNaturally(player.getLocation(), rem);
                                    }
                                }
                                sender.sendMessage(parent.getMsg("commands.auction.create-failed", "§cFailed to create auction."));
                            }
                        });
                    });
        } else if (sub.equals("bid")) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(parent.getMsg("general.only-players", "§cOnly players can execute this command."));
                return true;
            }
            if (args.length < 4) {
                sender.sendMessage(parent.getMsg("commands.auction.bid-usage", "§cUsage: /vaultx auction bid <auctionId> <amount>"));
                return true;
            }
            String auctionId = args[2];
            double amount;
            try {
                amount = parent.parsePositiveDouble(args[3]);
            } catch (NumberFormatException e) {
                sender.sendMessage(parent.getMsg("general.invalid-amount", "§cInvalid amount. It must be a positive number."));
                return true;
            }
            Vault.getAuctionManager().placeBidAsync(player, auctionId, amount,
                    (p, c) -> (econ instanceof MultiCurrencyEconomy m) ? m.getCurrencyBalance(p, c)
                            : (c.equalsIgnoreCase("default") && econ != null ? econ.getBalance(p) : 0.0),
                    (p, c, a) -> (econ instanceof MultiCurrencyEconomy m) ? m.withdrawCurrencyPlayer(p, c, a)
                            : (c.equalsIgnoreCase("default") && econ != null ? econ.withdrawPlayer(p, a)
                                    : new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Not supported")),
                    (p, c, a) -> (econ instanceof MultiCurrencyEconomy m) ? m.depositCurrencyPlayer(p, c, a)
                            : (c.equalsIgnoreCase("default") && econ != null ? econ.depositPlayer(p, a)
                                    : new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Not supported")),
                    ForkJoinPool.commonPool()).thenAccept(res -> {
                        parent.runSync(() -> sender.sendMessage(
                                res.transactionSuccess() ? "§a" + res.errorMessage : "§c" + res.errorMessage));
                    });
        } else if (sub.equals("cancel")) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(parent.getMsg("general.only-players", "§cOnly players can execute this command."));
                return true;
            }
            if (args.length < 3) {
                sender.sendMessage(parent.getMsg("commands.auction.cancel-usage", "§cUsage: /vaultx auction cancel <auctionId>"));
                return true;
            }
            String auctionId = args[2];
            Vault.getAuctionManager()
                    .cancelAuctionAsync(player, auctionId, ForkJoinPool.commonPool())
                    .thenAccept(res -> {
                        parent.runSync(() -> sender.sendMessage(res.transactionSuccess()
                                ? parent.getMsg("commands.auction.cancelled", "§aAuction cancelled and item returned!")
                                : "§c" + res.errorMessage));
                    });
        } else if (sub.equals("list")) {
            Vault.getAuctionManager().getActiveAuctionsAsync(ForkJoinPool.commonPool())
                    .thenAccept(auctions -> {
                        parent.runSync(() -> {
                            sender.sendMessage(parent.getMsg("commands.auction.list-header", "§e=== Active Auctions ==="));
                            if (auctions.isEmpty()) {
                                sender.sendMessage(parent.getMsg("commands.auction.list-empty", "§7No active auctions right now."));
                                return;
                            }
                            for (var a : auctions) {
                                sender.sendMessage(parent.getMsg("commands.auction.list-entry",
                                        "§7[%id%] §f%item% §8| Bid: §a%bid% %currency%")
                                        .replace("%id%", a.auctionId())
                                        .replace("%item%", a.item().getType().name())
                                        .replace("%bid%", String.format("%.2f", a.currentBid()))
                                        .replace("%currency%", a.currency()));
                            }
                        });
                    });
        } else {
            sender.sendMessage(parent.getMsg("commands.auction.usage", "§cUsage: /vaultx auction <create|bid|cancel|list> ..."));
        }
        return true;
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String label, String[] args) {
        if (args.length == 2) {
            return Arrays.asList("create", "bid", "cancel", "list").stream()
                    .filter(s -> s.startsWith(args[1].toLowerCase()))
                    .collect(Collectors.toList());
        }
        String sub = args[1].toLowerCase();
        if (sub.equals("create")) {
            if (args.length == 3) return Arrays.asList("100", "500", "1000");
            if (args.length == 4) return Arrays.asList("30", "60", "1440");
            if (args.length == 5 && parent.getEconomy() != null) {
                return parent.getCurrencies(parent.getEconomy()).stream()
                        .filter(c -> c.toLowerCase().startsWith(args[4].toLowerCase()))
                        .collect(Collectors.toList());
            }
        }
        return Collections.emptyList();
    }
}
