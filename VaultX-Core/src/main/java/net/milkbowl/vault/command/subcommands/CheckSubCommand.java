package net.milkbowl.vault.command.subcommands;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.command.SubCommand;
import net.milkbowl.vault.command.VaultXCommand;
import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import net.milkbowl.vault.economy.MultiCurrencyEconomy;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;

public class CheckSubCommand implements SubCommand {

    private final VaultXCommand parent;

    public CheckSubCommand(VaultXCommand parent) {
        this.parent = parent;
    }

    @Override
    public String getName() {
        return "check";
    }

    @Override
    public List<String> getAliases() {
        return Arrays.asList("cheque");
    }

    @Override
    public String getPermission() {
        return "vault.command.check";
    }

    @Override
    public boolean execute(CommandSender sender, String label, String[] args) {
        Economy econ = parent.getEconomy();
        if (!parent.getPlugin().getConfig().getBoolean("checks.enabled", true)) {
            sender.sendMessage(parent.getMsg("commands.check.disabled", "§cPhysical checks are disabled on this server."));
            return true;
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage(parent.getMsg("commands.check.only-players", "§cOnly players can sign physical checks."));
            return true;
        }

        if (args.length < 3 || !args[1].equalsIgnoreCase("write")) {
            player.sendMessage(parent.getMsg("commands.check.usage", "§cUsage: /vaultx check write <amount> [currency]"));
            return true;
        }

        double amount;
        try {
            amount = parent.parsePositiveDouble(args[2]);
        } catch (NumberFormatException e) {
            player.sendMessage(parent.getMsg("commands.check.invalid-amount", "§cInvalid amount. It must be a positive number."));
            return true;
        }

        double minAmount = parent.getPlugin().getConfig().getDouble("checks.min-amount", 1.0);
        double maxAmount = parent.getPlugin().getConfig().getDouble("checks.max-amount", 10000000.0);
        double creationFee = parent.getPlugin().getConfig().getDouble("checks.creation-fee", 10.0);

        if (amount < minAmount) {
            player.sendMessage(parent.getMsg("commands.check.min-amount", "§cThe check amount must be at least %amount%!")
                    .replace("%amount%", econ != null ? econ.format(minAmount) : String.valueOf(minAmount)));
            return true;
        }
        if (maxAmount > 0 && amount > maxAmount) {
            player.sendMessage(parent.getMsg("commands.check.max-amount", "§cThe check amount cannot exceed %amount%!")
                    .replace("%amount%", econ != null ? econ.format(maxAmount) : String.valueOf(maxAmount)));
            return true;
        }

        String currency = args.length >= 4 ? args[3] : "default";

        if (econ == null) {
            player.sendMessage(parent.getMsg("general.economy-not-found", "§cNo economy provider is registered!"));
            return true;
        }
        net.milkbowl.vault.redis.LocalFailoverManager fm = Vault.getFailoverManager();
        if (fm == null) {
            player.sendMessage(parent.getMsg("commands.check.database-error", "§cDatabase communication error."));
            return true;
        }

        double totalRequired = amount + (currency.equalsIgnoreCase("default") ? creationFee : 0);
        double balance;
        if (currency.equalsIgnoreCase("default")) {
            balance = econ.getBalance(player);
        } else if (econ instanceof MultiCurrencyEconomy mcEcon) {
            boolean known = false;
            List<String> supported = mcEcon.getSupportedCurrencies();
            if (supported != null) {
                for (String c : supported) {
                    if (c != null && c.equalsIgnoreCase(currency)) {
                        known = true;
                        break;
                    }
                }
            }
            if (!known) {
                player.sendMessage(parent.getMsg("commands.check.unsupported-currency", "§cThis currency is not supported."));
                return true;
            }
            balance = mcEcon.getCurrencyBalance(player, currency);
        } else {
            player.sendMessage(parent.getMsg("commands.check.unsupported-currency", "§cThis currency is not supported."));
            return true;
        }

        if (balance < totalRequired) {
            player.sendMessage(parent.getMsg("commands.check.insufficient-funds",
                    "§cYou do not have enough funds to sign this check (including creation fees)."));
            return true;
        }

        EconomyResponse wRes;
        if (currency.equalsIgnoreCase("default")) {
            wRes = econ.withdrawPlayer(player, totalRequired);
        } else {
            wRes = ((MultiCurrencyEconomy) econ).withdrawCurrencyPlayer(player, currency, amount);
        }

        if (!wRes.transactionSuccess()) {
            player.sendMessage(parent.getMsg("commands.check.withdraw-failed", "§cFailed to withdraw funds for the check."));
            return true;
        }

        String checkId = UUID.randomUUID().toString();
        fm.saveCheck(checkId, amount, currency, player.getUniqueId());

        ItemStack item = new ItemStack(Material.PAPER, 1);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(Vault.getMessage("checks.item-title", "&6&lEconomic Check"));
            List<String> lore = new ArrayList<>();
            String displayVal = currency.equalsIgnoreCase("default")
                    ? (econ != null ? econ.format(amount) : String.valueOf(amount))
                    : String.format("%.2f %s", amount, parent.getCurrencyDisplayName(currency));
            lore.add(Vault.getMessage("checks.item-lore-value", "&7Value: &e%amount%").replace("%amount%", displayVal));
            lore.add(Vault.getMessage("checks.item-lore-signer", "&7Signed by: &f%signer%").replace("%signer%", player.getName()));
            lore.add(Vault.getMessage("checks.item-lore-network", "&7Network: &d&lVaultX Verified Check"));
            lore.add("§8ID: " + checkId);
            meta.setLore(lore);
            net.milkbowl.vault.economy.service.BankCheckService.writeCheckIdToPdc(parent.getPlugin(), meta, checkId);
            item.setItemMeta(meta);
        }

        HashMap<Integer, ItemStack> leftover = player.getInventory().addItem(item);
        if (leftover != null && !leftover.isEmpty()) {
            for (ItemStack leftoverItem : leftover.values()) {
                player.getWorld().dropItemNaturally(player.getLocation(), leftoverItem);
            }
        }
        String formatted = currency.equalsIgnoreCase("default")
                ? (econ != null ? econ.format(amount) : String.valueOf(amount))
                : String.format("%.2f %s", amount, parent.getCurrencyDisplayName(currency));
        player.sendMessage(parent.getMsg("commands.check.write-success", "§a§l✔ §aYou signed a check of §e%amount%§a!")
                .replace("%amount%", formatted));
        return true;
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String label, String[] args) {
        if (args.length == 2) {
            return Collections.singletonList("write").stream()
                    .filter(s -> s.startsWith(args[1].toLowerCase()))
                    .collect(java.util.stream.Collectors.toList());
        } else if (args.length == 3 && args[1].equalsIgnoreCase("write")) {
            return Arrays.asList("100", "500", "1000");
        } else if (args.length == 4 && args[1].equalsIgnoreCase("write") && parent.getEconomy() != null) {
            return parent.getCurrencies(parent.getEconomy()).stream()
                    .filter(c -> c.toLowerCase().startsWith(args[3].toLowerCase()))
                    .collect(java.util.stream.Collectors.toList());
        }
        return Collections.emptyList();
    }
}
