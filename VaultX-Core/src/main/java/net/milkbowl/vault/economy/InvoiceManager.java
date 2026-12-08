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
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    private static final long PURGE_INTERVAL_MS = 30_000L;
    private final Plugin plugin;
    private final Map<String, InvoiceRecord> invoices = new ConcurrentHashMap<>();
    private final Map<UUID, Set<String>> invoicesByTarget = new ConcurrentHashMap<>();
    private volatile long lastPurgeMs = 0L;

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
        invoicesByTarget.computeIfAbsent(target.getUniqueId(), k -> ConcurrentHashMap.newKeySet()).add(id);

        if (target instanceof Player onlineTarget && onlineTarget.isOnline()) {
            sendClickableInvoice(onlineTarget, record);
        }
        return record;
    }

    @SuppressWarnings("deprecation")
    private void sendClickableInvoice(Player target, InvoiceRecord inv) {
        String header = Vault.getMessage("commands.invoice.receive-header",
                        "§6[VaultX Invoice] §e%sender% §7requests §a%amount% %currency% §7for: §f%reason%")
                .replace("%sender%", inv.senderName())
                .replace("%amount%", String.format("%.2f", inv.amount()))
                .replace("%currency%", inv.currency())
                .replace("%reason%", inv.reason());
        try {
            TextComponent msg = new TextComponent(header + " ");

            TextComponent payBtn = new TextComponent(Vault.getMessage("commands.invoice.receive-pay-btn", "§a§l[PAY]"));
            payBtn.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/vx invoice pay " + inv.id()));
            payBtn.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                    new ComponentBuilder(Vault.getMessage("commands.invoice.receive-pay-hover", "§aClick to pay %amount% %currency%")
                            .replace("%amount%", String.format("%.2f", inv.amount()))
                            .replace("%currency%", inv.currency())).create()));

            TextComponent space = new TextComponent(" ");

            TextComponent declineBtn = new TextComponent(Vault.getMessage("commands.invoice.receive-decline-btn", "§c§l[DECLINE]"));
            declineBtn.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/vx invoice decline " + inv.id()));
            declineBtn.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                    new ComponentBuilder(Vault.getMessage("commands.invoice.receive-decline-hover", "§cClick to decline this invoice")).create()));

            msg.addExtra(payBtn);
            msg.addExtra(space);
            msg.addExtra(declineBtn);
            target.spigot().sendMessage(msg);
        } catch (Throwable ignored) {
            target.sendMessage(header);
            target.sendMessage(Vault.getMessage("commands.invoice.receive-fallback",
                            "§7Use §e/vx invoice pay %id% §7or §c/vx invoice decline %id%")
                    .replace("%id%", inv.id()));
        }
    }

    public EconomyResponse payInvoice(OfflinePlayer payer, String invoiceId, MultiCurrencyEconomy economy) {
        if (payer == null || invoiceId == null || economy == null) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Invalid parameters");
        }
        InvoiceRecord inv = invoices.get(invoiceId);
        if (inv == null || inv.isExpired()) {
            removeFromIndex(invoiceId, inv != null ? inv.targetUuid() : null);
            invoices.remove(invoiceId);
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE,
                    Vault.getMessage("commands.invoice.expired", "Invoice not found or expired"));
        }
        if (!inv.targetUuid().equals(payer.getUniqueId())) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE,
                    Vault.getMessage("commands.invoice.not-addressed", "This invoice is not addressed to you"));
        }
        if (!invoices.remove(invoiceId, inv)) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE,
                    Vault.getMessage("commands.invoice.already-processed", "Invoice already processed"));
        }
        removeFromIndex(invoiceId, inv.targetUuid());

        OfflinePlayer sender = resolvePlayer(inv.senderUuid());
        EconomyResponse res = economy.transferCurrency(payer, sender, inv.currency(), inv.amount(), "Invoice #" + inv.id() + ": " + inv.reason());
        if (!res.transactionSuccess()) {
            invoices.putIfAbsent(invoiceId, inv);
            invoicesByTarget.computeIfAbsent(inv.targetUuid(), k -> ConcurrentHashMap.newKeySet()).add(invoiceId);
            return res;
        }
        if (sender instanceof Player onlineSender && onlineSender.isOnline()) {
            onlineSender.sendMessage(Vault.getMessage("commands.invoice.paid-notify",
                            "§a[VaultX Invoice] §e%player% §7paid your invoice of §a%amount% %currency%§7!")
                    .replace("%player%", inv.targetName())
                    .replace("%amount%", String.format("%.2f", inv.amount()))
                    .replace("%currency%", inv.currency()));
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
            removeFromIndex(invoiceId, inv.targetUuid());
            OfflinePlayer sender = resolvePlayer(inv.senderUuid());
            if (sender instanceof Player onlineSender && onlineSender.isOnline()) {
                onlineSender.sendMessage(Vault.getMessage("commands.invoice.declined-notify",
                                "§c[VaultX Invoice] §e%player% §7declined your invoice (#%id%).")
                        .replace("%player%", inv.targetName())
                        .replace("%id%", inv.id()));
            }
            return true;
        }
        return false;
    }

    public List<InvoiceRecord> getPendingInvoices(UUID targetUuid) {
        if (targetUuid == null) return Collections.emptyList();
        Set<String> targetIds = invoicesByTarget.get(targetUuid);
        if (targetIds == null || targetIds.isEmpty()) {
            return Collections.emptyList();
        }
        List<InvoiceRecord> list = new ArrayList<>(targetIds.size());
        for (String id : targetIds) {
            InvoiceRecord inv = invoices.get(id);
            if (inv == null || inv.isExpired()) {
                if (inv != null) {
                    invoices.remove(id, inv);
                }
                targetIds.remove(id);
            } else {
                list.add(inv);
            }
        }
        if (targetIds.isEmpty()) {
            invoicesByTarget.remove(targetUuid, targetIds);
        }
        return list;
    }

    private void removeFromIndex(String invoiceId, UUID targetUuid) {
        if (invoiceId == null || targetUuid == null) return;
        Set<String> ids = invoicesByTarget.get(targetUuid);
        if (ids != null) {
            ids.remove(invoiceId);
            if (ids.isEmpty()) {
                invoicesByTarget.remove(targetUuid, ids);
            }
        }
    }

    private void purgeExpired() {
        long now = System.currentTimeMillis();
        if (now - lastPurgeMs < PURGE_INTERVAL_MS) {
            return;
        }
        lastPurgeMs = now;
        invoices.entrySet().removeIf(e -> {
            InvoiceRecord inv = e.getValue();
            if (now > inv.expiresAtMs()) {
                removeFromIndex(e.getKey(), inv.targetUuid());
                return true;
            }
            return false;
        });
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

    public void clear() {
        invoices.clear();
        invoicesByTarget.clear();
    }
}
