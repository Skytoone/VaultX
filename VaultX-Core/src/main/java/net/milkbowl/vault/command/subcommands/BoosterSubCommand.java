package net.milkbowl.vault.command.subcommands;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.command.SubCommand;
import net.milkbowl.vault.command.VaultXCommand;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;

import java.util.Collections;
import java.util.List;

public class BoosterSubCommand implements SubCommand {

    private final VaultXCommand parent;

    public BoosterSubCommand(VaultXCommand parent) {
        this.parent = parent;
    }

    @Override
    public String getName() {
        return "booster";
    }

    @Override
    public List<String> getAliases() {
        return Collections.singletonList("boosters");
    }

    @Override
    public String getPermission() {
        return "vault.admin.booster";
    }

    @Override
    public boolean execute(CommandSender sender, String label, String[] args) {
        if (!sender.hasPermission("vault.admin.booster")) {
            sender.sendMessage(parent.getMsg("general.no-permission", "§cYou do not have permission to execute this command!"));
            return true;
        }
        if (Vault.getBoosterAPI() == null) {
            sender.sendMessage(parent.getMsg("commands.booster.disabled", "§cBooster module is unavailable."));
            return true;
        }
        if (args.length < 4) {
            sender.sendMessage(parent.getMsg("commands.booster.usage", "§cUsage: /vaultx booster <currency> <multiplier> <duration_ms|1h|30m>"));
            return true;
        }
        String currency = args[1];
        double mult;
        try {
            mult = parent.parsePositiveDouble(args[2]);
        } catch (Exception e) {
            sender.sendMessage(parent.getMsg("commands.booster.invalid-multiplier", "§cInvalid multiplier! Must be a positive number."));
            return true;
        }
        long durationMs = 3600000L;
        String durStr = args[3].toLowerCase();
        try {
            if (durStr.endsWith("m")) durationMs = Math.multiplyExact(Long.parseLong(durStr.replace("m", "")), 60000L);
            else if (durStr.endsWith("h")) durationMs = Math.multiplyExact(Long.parseLong(durStr.replace("h", "")), 3600000L);
            else if (durStr.endsWith("s")) durationMs = Math.multiplyExact(Long.parseLong(durStr.replace("s", "")), 1000L);
            else durationMs = Long.parseLong(durStr);
            if (durationMs <= 0) throw new NumberFormatException("Non-positive duration");
        } catch (Exception e) {
            sender.sendMessage(parent.getMsg("commands.booster.invalid-duration", "§cInvalid duration format! Use e.g. 1h, 30m, 60s, or milliseconds."));
            return true;
        }

        Vault.getBoosterAPI().registerGlobalBooster(currency, mult, durationMs);
        String broadcast = parent.getMsg("commands.booster.broadcast",
                "§a§l⚡ EVENT BOOSTER §f%multiplier%x multiplier activated for §e%currency%§f!")
                .replace("%multiplier%", String.valueOf(mult))
                .replace("%currency%", currency.toUpperCase());
        net.milkbowl.vault.util.FoliaScheduler.runSync(parent.getPlugin(), () -> Bukkit.broadcastMessage(broadcast));
        return true;
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String label, String[] args) {
        if (args.length == 2 && parent.getEconomy() != null) {
            return parent.getCurrencies(parent.getEconomy()).stream()
                    .filter(c -> c.toLowerCase().startsWith(args[1].toLowerCase()))
                    .collect(java.util.stream.Collectors.toList());
        } else if (args.length == 3) {
            return java.util.Arrays.asList("1.5", "2.0", "3.0");
        } else if (args.length == 4) {
            return java.util.Arrays.asList("15m", "30m", "1h", "2h");
        }
        return Collections.emptyList();
    }
}
