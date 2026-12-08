package net.milkbowl.vault.command;

import org.bukkit.command.CommandSender;

public class CommandHelpRenderer {

    private final VaultXCommand command;

    public CommandHelpRenderer(VaultXCommand command) {
        this.command = command;
    }

    public void sendHelp(CommandSender sender, String label) {
        sender.sendMessage(
                command.getMsg("commands.help.header", "§b§l=== VaultX Command Help ===").replace("%label%", label));
        if (net.milkbowl.vault.Vault.isModuleEnabled("gui")) {
            sender.sendMessage(
                    command.getMsg("commands.help.menu", "§e/%label% menu §7- Open the interactive dashboard (GUI)")
                            .replace("%label%", label));
        }
        if (net.milkbowl.vault.Vault.isModuleEnabled("balance")) {
            sender.sendMessage(command.getMsg("commands.help.balance", "§e/%label% balance [player] [currency] §7- View balance")
                    .replace("%label%", label));
        }
        if (net.milkbowl.vault.Vault.isModuleEnabled("pay")) {
            sender.sendMessage(
                    command.getMsg("commands.help.pay", "§e/%label% pay <player> <amount> [currency] §7- Make a payment")
                            .replace("%label%", label));
        }
        if (net.milkbowl.vault.Vault.isModuleEnabled("paytoggle")) {
            sender.sendMessage(
                    command.getMsg("commands.help.paytoggle", "§e/%label% paytoggle §7- Toggle receiving /pay transfers")
                            .replace("%label%", label));
        }
        if (net.milkbowl.vault.Vault.isModuleEnabled("exchange")) {
            sender.sendMessage(command.getMsg("commands.help.exchange",
                    "§e/%label% exchange <from> <to> <amount> §7- Convert currency").replace("%label%", label));
        }
        if (net.milkbowl.vault.Vault.isModuleEnabled("mailbox")) {
            sender.sendMessage(
                    command.getMsg("commands.help.mailbox", "§e/%label% mailbox [claim/list] §7- Manage your mailbox")
                            .replace("%label%", label));
        }
        if (net.milkbowl.vault.Vault.isModuleEnabled("banks")) {
            sender.sendMessage(command.getMsg("commands.help.bank", "§e/%label% bank §7- Manage your shared bank accounts")
                    .replace("%label%", label));
        }
        if (net.milkbowl.vault.Vault.isModuleEnabled("baltop")) {
            sender.sendMessage(
                    command.getMsg("commands.help.top", "§e/%label% top [currency] [page] §7- View wealth leaderboard")
                            .replace("%label%", label));
        }
        if (net.milkbowl.vault.Vault.isModuleEnabled("transactions")) {
            sender.sendMessage(
                    command.getMsg("commands.help.transactions", "§e/%label% transactions [page] §7- View your transaction history")
                            .replace("%label%", label));
        }
        if (net.milkbowl.vault.Vault.isModuleEnabled("escrow")) {
            sender.sendMessage(command.getMsg("commands.help.escrow",
                    "§e/%label% escrow [start/release/refund/list] §7- Secure transactions (Escrow)")
                    .replace("%label%", label));
        }
        if (net.milkbowl.vault.Vault.isModuleEnabled("invoices")) {
            sender.sendMessage(command.getMsg("commands.help.invoice",
                    "§e/%label% invoice <player> <amount> [currency] §7- Send or pay invoices").replace("%label%", label));
        }
        if (net.milkbowl.vault.Vault.isModuleEnabled("lottery")) {
            sender.sendMessage(command.getMsg("commands.help.lottery",
                    "§e/%label% lottery [info|buy <count>] §7- Server anti-inflation lottery").replace("%label%", label));
        }
        if (net.milkbowl.vault.Vault.isModuleEnabled("orderbook")) {
            sender.sendMessage(command.getMsg("commands.help.orderbook",
                    "§e/%label% orderbook [list|sell|fill|cancel] §7- P2P currency order book").replace("%label%", label));
        }
        if (net.milkbowl.vault.Vault.isModuleEnabled("gifts")) {
            sender.sendMessage(command.getMsg("commands.help.gift",
                    "§e/%label% gift <amount> [currency] [player] §7- Create a physical gift packet").replace("%label%", label));
        }
        if (sender.hasPermission("vault.admin")) {
            sender.sendMessage(
                    command.getMsg("commands.help.admin-header", "§d-- Admin Commands --").replace("%label%", label));
            sender.sendMessage(command.getMsg("commands.help.admin-give",
                    "§d/%label% admin give <player> <amount> [currency] §7- Give money")
                    .replace("%label%", label));
            sender.sendMessage(command.getMsg("commands.help.admin-take",
                    "§d/%label% admin take <player> <amount> [currency] §7- Take money")
                    .replace("%label%", label));
            sender.sendMessage(command.getMsg("commands.help.admin-set",
                    "§d/%label% admin set <player> <amount> [currency] §7- Set balance").replace("%label%", label));
            sender.sendMessage(command.getMsg("commands.help.admin-giveall",
                    "§d/%label% admin giveall <amount> [currency] §7- Give money to all online").replace("%label%", label));
            sender.sendMessage(command.getMsg("commands.help.admin-takeall",
                    "§d/%label% admin takeall <amount> [currency] §7- Take money from all online").replace("%label%", label));
            sender.sendMessage(command.getMsg("commands.help.admin-reset",
                    "§d/%label% admin reset <player|*> [currency] §7- Reset balance(s)").replace("%label%", label));
            sender.sendMessage(command.getMsg("commands.help.admin-freeze",
                    "§d/%label% admin freeze <player> [reason] §7- Freeze transactions").replace("%label%", label));
            sender.sendMessage(command.getMsg("commands.help.admin-unfreeze",
                    "§d/%label% admin unfreeze <player> §7- Unfreeze transactions").replace("%label%", label));
            if (net.milkbowl.vault.Vault.isModuleEnabled("banks")) {
                sender.sendMessage(command.getMsg("commands.help.admin-bank",
                        "§d/%label% admin bank [delete/addmember/removemember] §7- Force manage banks")
                        .replace("%label%", label));
            }
            if (net.milkbowl.vault.Vault.isModuleEnabled("audit")) {
                sender.sendMessage(command.getMsg("commands.help.admin-audit",
                        "§d/%label% admin audit [player/all] [page] §7- View security audits")
                        .replace("%label%", label));
            }
            if (net.milkbowl.vault.Vault.isModuleEnabled("stats")) {
                sender.sendMessage(
                        command.getMsg("commands.help.admin-stats", "§d/%label% admin stats §7- Telemetry and performance")
                                .replace("%label%", label));
            }
            if (net.milkbowl.vault.Vault.isModuleEnabled("report")) {
                sender.sendMessage(command.getMsg("commands.help.admin-report",
                        "§d/%label% admin report [days] §7- Inflation analysis report").replace("%label%", label));
            }
            if (net.milkbowl.vault.Vault.isModuleEnabled("rollback")) {
                sender.sendMessage(command.getMsg("commands.help.admin-rollback",
                        "§d/%label% rollback <player> <duration> [currency] [--dry-run] [--chain] §7- Anti-dupe rollback").replace("%label%", label));
            }
            if (net.milkbowl.vault.Vault.isModuleEnabled("trace")) {
                sender.sendMessage(command.getMsg("commands.help.admin-trace",
                        "§d/%label% trace <player> [duration] [depth] [--freeze] §7- Trace outgoing money flows").replace("%label%", label));
            }
            sender.sendMessage(command.getMsg("commands.help.admin-reload",
                    "§d/%label% reload §7- Reload configuration, languages, and GUI").replace("%label%", label));
        }
        sender.sendMessage(
                command.getMsg("commands.help.footer", "§b§l================================").replace("%label%", label));
    }
}
