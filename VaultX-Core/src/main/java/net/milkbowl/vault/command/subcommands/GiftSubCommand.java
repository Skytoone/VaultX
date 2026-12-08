package net.milkbowl.vault.command.subcommands;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.command.SubCommand;
import net.milkbowl.vault.command.VaultXCommand;
import net.milkbowl.vault.economy.GiftManager;
import net.milkbowl.vault.economy.MultiCurrencyEconomy;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

public class GiftSubCommand implements SubCommand {

    private final VaultXCommand root;

    public GiftSubCommand(VaultXCommand root) {
        this.root = root;
    }

    @Override
    public String getName() {
        return "gift";
    }

    @Override
    public List<String> getAliases() {
        return Collections.singletonList("cadeau");
    }

    @Override
    public String getPermission() {
        return "vault.command.gift";
    }

    @Override
    public boolean execute(CommandSender sender, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(Vault.getMessage("commands.gift.only-players", "§cOnly players can create physical gift packets."));
            return true;
        }
        GiftManager manager = Vault.getServiceRegistry() != null ? Vault.getServiceRegistry().getGiftManager() : null;
        MultiCurrencyEconomy econ = Vault.getPrimaryEconomy();
        if (manager == null || econ == null) {
            player.sendMessage(Vault.getMessage("commands.gift.unavailable", "§cGift service is currently unavailable."));
            return true;
        }

        if (args.length < 2) {
            player.sendMessage(Vault.getMessage("commands.gift.usage", "§eUsage: /gift <amount> [currency] [recipientPlayer] [note...]"));
            return true;
        }

        double amount;
        try {
            amount = root.parsePositiveDouble(args[1]);
        } catch (NumberFormatException e) {
            player.sendMessage(Vault.getMessage("commands.gift.invalid-amount", "§cInvalid gift amount."));
            return true;
        }

        String currency = args.length >= 3 ? args[2] : "default";
        OfflinePlayer recipient = null;
        int noteStart = 3;
        if (args.length >= 4 && !"-".equals(args[3])) {
            Player online = Bukkit.getPlayerExact(args[3]);
            recipient = online != null ? online : root.resolvePlayerFast(args[3]);
            if (recipient == null || (!net.milkbowl.vault.util.UUIDCache.hasPlayedBeforeFast(recipient) && !recipient.isOnline())) {
                player.sendMessage(Vault.getMessage("general.player-not-found", "§cPlayer not found."));
                return true;
            }
            noteStart = 4;
        } else if (args.length >= 4) {
            noteStart = 4;
        }
        String note = args.length > noteStart
                ? String.join(" ", Arrays.copyOfRange(args, noteStart, args.length))
                : "Enjoy your gift!";

        GiftManager.GiftRecord record = manager.createGiftRecord(player, recipient, currency, amount, note, econ);
        if (record == null) {
            player.sendMessage(Vault.getMessage("commands.gift.create-failed", "§c[VaultX Gift] Insufficient funds or invalid parameters."));
            return true;
        }

        ItemStack giftItem = manager.buildGiftItem(record);
        var leftover = player.getInventory().addItem(giftItem);
        if (!leftover.isEmpty()) {
            leftover.values().forEach(item -> player.getWorld().dropItemNaturally(player.getLocation(), item));
        }
        if (recipient != null && recipient.getName() != null) {
            player.sendMessage(Vault.getMessage("commands.gift.created-exclusive",
                            "§d[VaultX Gift] §aCreated gift packet #%id% §7(Exclusive for §b%player%§7)§a!")
                    .replace("%id%", record.giftId())
                    .replace("%player%", recipient.getName()));
        } else {
            player.sendMessage(Vault.getMessage("commands.gift.created",
                            "§d[VaultX Gift] §aCreated gift packet #%id%!")
                    .replace("%id%", record.giftId()));
        }
        return true;
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String label, String[] args) {
        if (args.length == 4) {
            return Bukkit.getOnlinePlayers().stream()
                    .map(Player::getName)
                    .filter(n -> n.toLowerCase().startsWith(args[3].toLowerCase()))
                    .collect(Collectors.toList());
        }
        return Collections.emptyList();
    }
}
