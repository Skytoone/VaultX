package net.milkbowl.vault.command.subcommands;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.command.SubCommand;
import net.milkbowl.vault.command.VaultXCommand;
import net.milkbowl.vault.economy.CryptoManager;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ForkJoinPool;
import java.util.stream.Collectors;

public class CryptoSubCommand implements SubCommand {

    private final VaultXCommand parent;

    public CryptoSubCommand(VaultXCommand parent) {
        this.parent = parent;
    }

    @Override
    public String getName() {
        return "crypto";
    }

    @Override
    public List<String> getAliases() {
        return Collections.emptyList();
    }

    @Override
    public String getPermission() {
        return "vault.command.crypto";
    }

    @Override
    public boolean execute(CommandSender sender, String label, String[] args) {
        CryptoManager cryptoManager = Vault.getCryptoManager();
        if (cryptoManager == null) {
            sender.sendMessage(parent.getMsg("commands.crypto.disabled", "§cCrypto feature is not initialized."));
            return true;
        }
        if (args.length < 2) {
            sender.sendMessage(parent.getMsg("commands.crypto.usage", "§cUsage: /vaultx crypto <wallet|mine|transfer> ..."));
            return true;
        }
        String sub = args[1].toLowerCase();
        if (sub.equals("wallet")) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(parent.getMsg("general.only-players", "§cOnly players can execute this command."));
                return true;
            }
            String crypto = (args.length > 2 ? args[2] : "BTC").toUpperCase();
            cryptoManager.getWalletAsync(player, crypto, ForkJoinPool.commonPool())
                    .thenAccept(wallet -> {
                        parent.runSync(() -> sender.sendMessage(parent.getMsg("commands.crypto.wallet",
                                "§aWallet Address: §f%address% §7| Balance: §e%balance% %crypto%")
                                .replace("%address%", wallet.walletAddress())
                                .replace("%balance%", String.format("%.4f", wallet.balance()))
                                .replace("%crypto%", wallet.cryptoName())));
                    });
        } else if (sub.equals("mine")) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(parent.getMsg("general.only-players", "§cOnly players can execute this command."));
                return true;
            }
            boolean isAdmin = sender.hasPermission("vault.admin");
            if (!isAdmin) {
                long remaining = cryptoManager.getRemainingMineCooldownSeconds(player.getUniqueId());
                if (remaining > 0L) {
                    sender.sendMessage(parent.getMsg("commands.crypto.mine-cooldown",
                            "§cYou must wait %seconds%s before mining again.")
                            .replace("%seconds%", String.valueOf(remaining)));
                    return true;
                }
            }
            String crypto = (args.length > 2 ? args[2] : "BTC").toUpperCase();
            double defaultMine = parent.getPlugin().getConfig().getDouble("crypto.max-mine-per-command", 1.0);
            double amount = defaultMine;
            if (args.length > 3) {
                if (!isAdmin) {
                    sender.sendMessage(parent.getMsg("commands.crypto.mine-amount-admin-only",
                            "§cOnly administrators can specify a custom mining amount."));
                    return true;
                }
                try {
                    amount = parent.parsePositiveDouble(args[3]);
                } catch (NumberFormatException e) {
                    sender.sendMessage(parent.getMsg("general.invalid-amount", "§cInvalid amount. It must be a positive number."));
                    return true;
                }
            }
            cryptoManager.mineTokensAsync(player, crypto, amount, ForkJoinPool.commonPool())
                    .thenAccept(res -> {
                        parent.runSync(() -> sender.sendMessage(
                                res.transactionSuccess() ? "§a" + res.errorMessage : "§c" + res.errorMessage));
                    });
        } else if (sub.equals("transfer")) {
            boolean isAdmin = sender.hasPermission("vault.admin");
            String from;
            String to;
            String crypto;
            String amountStr;

            // Support player shorthand: /vx crypto transfer <to> <crypto> <amount> (5 args)
            // or explicit form: /vx crypto transfer <from> <to> <crypto> <amount> (6 args)
            if (args.length == 5 && sender instanceof Player player) {
                from = player.getUniqueId().toString();
                to = args[2];
                crypto = args[3].toUpperCase();
                amountStr = args[4];
            } else if (args.length >= 6) {
                from = args[2];
                to = args[3];
                crypto = args[4].toUpperCase();
                amountStr = args[5];
                if (!isAdmin) {
                    if (!(sender instanceof Player player)) {
                        sender.sendMessage(parent.getMsg("general.no-permission", "§cYou do not have permission to execute this command!"));
                        return true;
                    }
                    UUID resolvedFrom = cryptoManager.resolveWalletOwner(from);
                    if (resolvedFrom == null || !resolvedFrom.equals(player.getUniqueId())) {
                        sender.sendMessage(parent.getMsg("commands.crypto.transfer-not-owner",
                                "§cYou can only transfer crypto from your own wallet!"));
                        return true;
                    }
                }
            } else {
                sender.sendMessage(parent.getMsg("commands.crypto.transfer-usage",
                        "§cUsage: /vaultx crypto transfer <to> <crypto> <amount>"));
                return true;
            }

            double amount;
            try {
                amount = parent.parsePositiveDouble(amountStr);
            } catch (NumberFormatException e) {
                sender.sendMessage(parent.getMsg("general.invalid-amount", "§cInvalid amount. It must be a positive number."));
                return true;
            }

            cryptoManager.transferCryptoAsync(from, to, crypto, amount, ForkJoinPool.commonPool())
                    .thenAccept(success -> {
                        parent.runSync(() -> sender.sendMessage(success
                                ? parent.getMsg("commands.crypto.transfer-success", "§aCrypto transfer successful!")
                                : parent.getMsg("commands.crypto.transfer-failed", "§cCrypto transfer failed. Check address or balance.")));
                    });
        } else {
            sender.sendMessage(parent.getMsg("commands.crypto.usage", "§cUsage: /vaultx crypto <wallet|mine|transfer> ..."));
        }
        return true;
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String label, String[] args) {
        if (args.length == 2) {
            return Arrays.asList("wallet", "mine", "transfer").stream()
                    .filter(s -> s.startsWith(args[1].toLowerCase()))
                    .collect(Collectors.toList());
        }
        String sub = args[1].toLowerCase();
        if (args.length == 3) {
            if (sub.equals("wallet") || sub.equals("mine")) {
                return Arrays.asList("BTC", "ETH", "SOL", "VX").stream()
                        .filter(s -> s.toLowerCase().startsWith(args[2].toLowerCase()))
                        .collect(Collectors.toList());
            } else if (sub.equals("transfer")) {
                return Bukkit.getOnlinePlayers().stream()
                        .map(Player::getName)
                        .filter(n -> n.toLowerCase().startsWith(args[2].toLowerCase()))
                        .collect(Collectors.toList());
            }
        } else if (args.length == 4 && sub.equals("transfer")) {
            return Arrays.asList("BTC", "ETH", "SOL", "VX").stream()
                    .filter(s -> s.toLowerCase().startsWith(args[3].toLowerCase()))
                    .collect(Collectors.toList());
        }
        return Collections.emptyList();
    }
}
