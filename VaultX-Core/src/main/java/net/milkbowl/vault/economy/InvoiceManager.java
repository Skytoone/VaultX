package net.milkbowl.vault.economy;

import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.ComponentBuilder;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;
import net.milkbowl.vault.Vault;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages clickable player-to-player payment invoices (/invoice).
 */
public class InvoiceManager {

    public record InvoiceRecord(
            String id,
            UUID senderUuid,
            String senderName,
            UUID targetUuid,
            String targetName,
            double amount,
            String currency,
            String reason,
            long createdAtMs,
            long expiresAtMs
    ) {
        public boolean isExpired() {
            return System.currentTimeMillis() > expiresAtMs;
        }
    }

    private static final long DEFAULT_TTL_MS = 5 * 60_000L;
    private final Plugin plugin;
    private final Map<String, InvoiceRecord> invoices = new ConcurrentHashMap<>();

    public InvoiceManager(Plugin plugin) {
        this.plugin = plugin;
    }

    public InvoiceRecord createInvoice(OfflinePlayer sender, OfflinePlayer target, double amount, String currency, String reason) {
        if (sender == null || target == null || Double.isNaN(amount) || Double.isInfinite(amount) || amount <= 0) {
            return null;
        }
        if (sender.getUniqueId().equals(target.getUniqueId())) {
            return null;
        }
        purgeExpired();
        String id = UUID.randomUUID().toString().substring(0, 8);
        String curr = (currency == null || currency.isBlank()) ? "default" : currency.toLowerCase();
        String cleanReason = (reason == null || reason.isBlank()) ? "Payment request" : reason.trim();
        long now = System.currentTimeMillis();
        InvoiceRecord record = new InvoiceRecord(
                id,
                sender.getUniqueId(),
                sender.getName() != null ? sender.getName() : sender.getUniqueId().toString().substring(0, 8),
                target.getUniqueId(),
                target.getName() != null ? target.getName() : target.getUniqueId().toString().substring(0, 8),
                amount,
                curr,
                cleanReason,
                now,
                now + DEFAULT_TTL_MS
        );
        invoices.put(id, record);

        if (target instanceof Player onlineTarget && onlineTarget.isOnline()) {
            sendClickableInvoice(onlineTarget, record);
        }
        return record;
    }

    @SuppressWarnings("deprecation")
    private void sendClickableInvoice(Player target, InvoiceRecord inv) {
        String header = String.format("§6[VaultX Invoice] §e%s §7requests §a%.2f %s §7for: §f%s",
                inv.senderName(), inv.amount(), inv.currency(), inv.reason());
        try {
            TextComponent msg = new TextComponent(header + " ");

            TextComponent payBtn = new TextComponent("§a§l[PAY]");
            payBtn.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/vx invoice pay " + inv.id()));
            payBtn.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                    new ComponentBuilder("§aClick to pay " + inv.amount() + " " + inv.currency()).create()));

            TextComponent space = new TextComponent(" ");

            TextComponent declineBtn = new TextComponent("§c§l[DECLINE]");
            declineBtn.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/vx invoice decline " + inv.id()));
            declineBtn.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                    new ComponentBuilder("§cClick to decline this invoice").create()));

            msg.addExtra(payBtn);
            msg.addExtra(space);
            msg.addExtra(declineBtn);
            target.spigot().sendMessage(msg);
        } catch (Throwable ignored) {
            target.sendMessage(header);
            target.sendMessage("§7Use §e/vx invoice pay " + inv.id() + " §7or §c/vx invoice decline " + inv.id());
        }
    }

    public EconomyResponse payInvoice(OfflinePlayer payer, String invoiceId, MultiCurrencyEconomy economy) {
        if (payer == null || invoiceId == null || economy == null) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Invalid parameters");
        }
        InvoiceRecord inv = invoices.get(invoiceId);
        if (inv == null || inv.isExpired()) {
            invoices.remove(invoiceId);
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Invoice not found or expired");
        }
        if (!inv.targetUuid().equals(payer.getUniqueId())) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "This invoice is not addressed to you");
        }
        if (!invoices.remove(invoiceId, inv)) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Invoice already processed");
        }

        OfflinePlayer sender = resolvePlayer(inv.senderUuid());
        EconomyResponse res = economy.transferCurrency(payer, sender, inv.currency(), inv.amount(), "Invoice #" + inv.id() + ": " + inv.reason());
        if (!res.transactionSuccess()) {
            invoices.putIfAbsent(invoiceId, inv);
            return res;
        }
        if (sender instanceof Player onlineSender && onlineSender.isOnline()) {
            onlineSender.sendMessage("§a[VaultX Invoice] §e" + inv.targetName() + " §7paid your invoice of §a"
                    + String.format("%.2f %s", inv.amount(), inv.currency()) + "§7!");
        }
        return res;
    }

    public boolean declineInvoice(OfflinePlayer target, String invoiceId) {
        if (target == null || invoiceId == null) return false;
        InvoiceRecord inv = invoices.get(invoiceId);
        if (inv == null || !inv.targetUuid().equals(target.getUniqueId())) {
            return false;
        }
        if (invoices.remove(invoiceId, inv)) {
            OfflinePlayer sender = resolvePlayer(inv.senderUuid());
            if (sender instanceof Player onlineSender && onlineSender.isOnline()) {
                onlineSender.sendMessage("§c[VaultX Invoice] §e" + inv.targetName() + " §7declined your invoice (#" + inv.id() + ").");
            }
            return true;
        }
        return false;
    }

    public List<InvoiceRecord> getPendingInvoices(UUID targetUuid) {
        purgeExpired();
        List<InvoiceRecord> list = new ArrayList<>();
        for (InvoiceRecord inv : invoices.values()) {
            if (inv.targetUuid().equals(targetUuid)) {
                list.add(inv);
            }
        }
        return list;
    }

    private void purgeExpired() {
        invoices.entrySet().removeIf(e -> e.getValue().isExpired());
    }

    private OfflinePlayer resolvePlayer(UUID uuid) {
        try {
            if (Bukkit.getServer() != null) {
                Player online = Bukkit.getPlayer(uuid);
                return online != null ? online : Bukkit.getOfflinePlayer(uuid);
            }
        } catch (Throwable ignored) {
        }
        return Vault.getPrimaryEconomy() != null ? Bukkit.getOfflinePlayer(uuid) : null;
    }
}
