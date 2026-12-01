package net.milkbowl.vault.command.subcommands.admin;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.command.VaultXCommand;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;

import java.util.List;

public class AdminSecurityHandler {

    private final VaultXCommand parent;

    public AdminSecurityHandler(VaultXCommand parent) {
        this.parent = parent;
    }

    public boolean handleTax(CommandSender sender, String[] args) {
        if (args.length < 5 || !args[2].equalsIgnoreCase("set")) {
            sender.sendMessage(parent.getMsg("commands.admin.tax.usage",
                    "&cUsage: /vaultx admin tax set <payday/pay/exchange> <percent>"));
            return true;
        }
        String taxType = args[3].toLowerCase();
        if (!taxType.equals("payday") && !taxType.equals("pay") && !taxType.equals("exchange")) {
            sender.sendMessage(parent.getMsg("commands.admin.tax.invalid-type",
                    "&cInvalid tax type. Choices: payday, pay, exchange"));
            return true;
        }
        double percent;
        try {
            percent = parent.parseNonNegativeDouble(args[4]);
            if (percent > 100) throw new NumberFormatException();
        } catch (NumberFormatException e) {
            sender.sendMessage(parent.getMsg("commands.admin.tax.invalid-percent",
                    "&cInvalid percentage. It must be a number between 0 and 100."));
            return true;
        }
        Vault.setDynamicTaxPercent(taxType, percent);
        sender.sendMessage(parent.getMsg("commands.admin.tax.success", "&a&l✔ &aTax for &e%type% &ahas been set to &e%percent%%&a.")
                .replace("%type%", taxType)
                .replace("%percent%", String.valueOf(percent)));
        return true;
    }

    public void handleAudit(CommandSender sender, String[] args) {
        if (args.length < 3) {
            sender.sendMessage(parent.getMsg("commands.admin.audit-usage", "§cUsage: /vaultx admin audit [player/all] [page]"));
            return;
        }

        String targetStr = args[2];
        int pageVal = 1;
        if (args.length >= 4) {
            try {
                pageVal = Integer.parseInt(args[3]);
                if (pageVal < 1) pageVal = 1;
            } catch (NumberFormatException e) {
                sender.sendMessage(parent.getMsg("commands.admin.audit-invalid-page", "§cInvalid page number. Using page 1."));
            }
        }

        final int page = pageVal;
        net.milkbowl.vault.redis.LocalFailoverManager fm = Vault.getFailoverManager();
        if (fm == null) {
            sender.sendMessage(parent.getMsg("general.database-error", "&cThe database manager is not initialized."));
            return;
        }

        sender.sendMessage(parent.getMsg("commands.admin.audit-fetching", "§eFetching security audits... Please wait."));

        parent.runAsync(() -> {
            int pageSize = 6;
            List<net.milkbowl.vault.redis.LocalFailoverManager.AuditRecord> records;

            if (targetStr.equalsIgnoreCase("all")) {
                records = fm.getSecurityAuditsAll(page, pageSize);
            } else {
                OfflinePlayer target = parent.resolvePlayerFast(targetStr);
                if (target == null) {
                    parent.runSync(() -> sender.sendMessage(parent.getMsg("general.player-not-found", "§cPlayer not found.")));
                    return;
                }
                records = fm.getSecurityAudits(target.getUniqueId(), page, pageSize);
            }

            parent.runSync(() -> {
                if (records.isEmpty()) {
                    sender.sendMessage(parent.getMsg("commands.admin.audit-empty",
                            "§e§l[VaultX Audit] §cNo audit logs found for '%target%' on page %page%.")
                            .replace("%target%", targetStr)
                            .replace("%page%", String.valueOf(page)));
                    return;
                }

                sender.sendMessage(parent.getMsg("commands.admin.audit-header", "§b§l=== VaultX Security Audits (Page %page%) ===")
                        .replace("%page%", String.valueOf(page)));
                java.text.SimpleDateFormat sdf = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
                for (net.milkbowl.vault.redis.LocalFailoverManager.AuditRecord r : records) {
                    String time = sdf.format(new java.util.Date(r.timestamp));
                    String actionColor = r.action.startsWith("BLOCKED") || r.action.equals("FREEZE")
                            || r.action.contains("SPIKE") ? "§c" : "§a";
                    String amountStr = r.amount > 0 ? " | Amount: §e"
                            + (parent.getEconomy() != null ? parent.getEconomy().format(r.amount) : String.format("%.2f", r.amount))
                            : "";
                    sender.sendMessage(parent.getMsg("commands.admin.audit-entry",
                            "§7[%time%] %color%%action% §f%player%%amount% §7- %details%")
                            .replace("%time%", time)
                            .replace("%color%", actionColor)
                            .replace("%action%", r.action)
                            .replace("%player%", r.name)
                            .replace("%amount%", amountStr)
                            .replace("%details%", r.details));
                }
                sender.sendMessage(parent.getMsg("commands.admin.audit-footer", "§b§l======================================="));
            });
        });
    }

    /**
     * /vx admin export <transactions|audits> [player|all] [csv|json]
     */
    public void handleExport(CommandSender sender, String[] args) {
        if (args.length < 3) {
            sender.sendMessage(parent.getMsg("commands.admin.export.usage",
                    "&cUsage: /vaultx admin export <transactions|audits> [player|all] [csv|json]"));
            return;
        }
        String dataType = args[2].toLowerCase();
        if (!dataType.equals("transactions") && !dataType.equals("audits")) {
            sender.sendMessage(parent.getMsg("commands.admin.export.usage",
                    "&cUsage: /vaultx admin export <transactions|audits> [player|all] [csv|json]"));
            return;
        }

        String targetStr = args.length >= 4 ? args[3] : "all";
        String format = (args.length >= 5 ? args[4] : "csv").toLowerCase();
        if (!format.equals("csv") && !format.equals("json")) {
            format = "csv";
        }

        net.milkbowl.vault.redis.LocalFailoverManager fm = Vault.getFailoverManager();
        if (fm == null) {
            sender.sendMessage(parent.getMsg("general.database-error", "&cThe database manager is not initialized."));
            return;
        }

        final String finalFormat = format;
        sender.sendMessage(parent.getMsg("commands.admin.export.started", "&e&l[VaultX Export] &eExporting data..."));

        parent.runAsync(() -> {
            try {
                java.io.File exportsDir = new java.io.File(parent.getPlugin().getDataFolder(), "exports");
                if (!exportsDir.exists()) {
                    exportsDir.mkdirs();
                }
                String safeTarget = targetStr.replaceAll("[^a-zA-Z0-9_-]", "_");
                String stamp = new java.text.SimpleDateFormat("yyyyMMdd_HHmmss").format(new java.util.Date());
                java.io.File outFile = new java.io.File(exportsDir, "vaultx_" + dataType + "_" + safeTarget + "_" + stamp + "." + finalFormat);

                int exportedCount;
                StringBuilder content = new StringBuilder();
                if ("audits".equals(dataType)) {
                    List<net.milkbowl.vault.redis.LocalFailoverManager.AuditRecord> records;
                    if ("all".equalsIgnoreCase(targetStr)) {
                        records = fm.getSecurityAuditsAll(1, 5000);
                    } else {
                        OfflinePlayer target = parent.resolvePlayerFast(targetStr);
                        if (target == null) {
                            parent.runSync(() -> sender.sendMessage(parent.getMsg("general.player-not-found", "&cPlayer not found.")));
                            return;
                        }
                        records = fm.getSecurityAudits(target.getUniqueId(), 1, 5000);
                    }
                    exportedCount = records.size();
                    if (exportedCount == 0) {
                        parent.runSync(() -> sender.sendMessage(parent.getMsg("commands.admin.export.empty", "&e&l[VaultX Export] &cNo data found to export.")));
                        return;
                    }
                    if ("json".equals(finalFormat)) {
                        content.append("[\n");
                        for (int i = 0; i < records.size(); i++) {
                            var r = records.get(i);
                            content.append("  {\"timestamp\":").append(r.timestamp)
                                    .append(",\"uuid\":\"").append(escapeJson(r.uuid))
                                    .append("\",\"name\":\"").append(escapeJson(r.name))
                                    .append("\",\"amount\":").append(r.amount)
                                    .append(",\"action\":\"").append(escapeJson(r.action))
                                    .append("\",\"details\":\"").append(escapeJson(r.details)).append("\"}");
                            if (i < records.size() - 1) content.append(',');
                            content.append('\n');
                        }
                        content.append("]\n");
                    } else {
                        content.append("timestamp,uuid,name,amount,action,details\n");
                        for (var r : records) {
                            content.append(r.timestamp).append(',')
                                    .append(escapeCsv(r.uuid)).append(',')
                                    .append(escapeCsv(r.name)).append(',')
                                    .append(r.amount).append(',')
                                    .append(escapeCsv(r.action)).append(',')
                                    .append(escapeCsv(r.details)).append('\n');
                        }
                    }
                } else {
                    List<net.milkbowl.vault.redis.LocalFailoverManager.PlayerTransactionRecord> records;
                    if ("all".equalsIgnoreCase(targetStr)) {
                        records = fm.getAllPlayerTransactions(5000);
                    } else {
                        OfflinePlayer target = parent.resolvePlayerFast(targetStr);
                        if (target == null) {
                            parent.runSync(() -> sender.sendMessage(parent.getMsg("general.player-not-found", "&cPlayer not found.")));
                            return;
                        }
                        records = fm.getPlayerTransactions(target.getUniqueId(), 1, 5000);
                    }
                    exportedCount = records.size();
                    if (exportedCount == 0) {
                        parent.runSync(() -> sender.sendMessage(parent.getMsg("commands.admin.export.empty", "&e&l[VaultX Export] &cNo data found to export.")));
                        return;
                    }
                    if ("json".equals(finalFormat)) {
                        content.append("[\n");
                        for (int i = 0; i < records.size(); i++) {
                            var r = records.get(i);
                            content.append("  {\"timestamp\":").append(r.timestamp)
                                    .append(",\"uuid\":\"").append(escapeJson(r.uuid))
                                    .append("\",\"type\":\"").append(escapeJson(r.type))
                                    .append("\",\"currency\":\"").append(escapeJson(r.currency))
                                    .append("\",\"amount\":").append(r.amount)
                                    .append(",\"otherParty\":\"").append(escapeJson(r.otherParty))
                                    .append("\",\"category\":\"").append(escapeJson(r.category)).append("\"}");
                            if (i < records.size() - 1) content.append(',');
                            content.append('\n');
                        }
                        content.append("]\n");
                    } else {
                        content.append("timestamp,uuid,type,currency,amount,other_party,category\n");
                        for (var r : records) {
                            content.append(r.timestamp).append(',')
                                    .append(escapeCsv(r.uuid)).append(',')
                                    .append(escapeCsv(r.type)).append(',')
                                    .append(escapeCsv(r.currency)).append(',')
                                    .append(r.amount).append(',')
                                    .append(escapeCsv(r.otherParty)).append(',')
                                    .append(escapeCsv(r.category)).append('\n');
                        }
                    }
                }

                java.nio.file.Files.writeString(outFile.toPath(), content.toString(), java.nio.charset.StandardCharsets.UTF_8);
                final int finalCount = exportedCount;
                final String relPath = "exports/" + outFile.getName();
                parent.runSync(() -> sender.sendMessage(parent.getMsg("commands.admin.export.success",
                        "&a&l✔ [VaultX Export] &aExported &e%count% &arecords to &f%file%")
                        .replace("%count%", String.valueOf(finalCount))
                        .replace("%file%", relPath)));
            } catch (Exception e) {
                final String err = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                parent.runSync(() -> sender.sendMessage(parent.getMsg("commands.admin.export.failed",
                        "&c&l❌ [VaultX Export] &cExport failed: %error%")
                        .replace("%error%", err)));
            }
        });
    }

    private static String escapeCsv(String val) {
        if (val == null) return "";
        String cleaned = val.replace("\"", "\"\"");
        if (cleaned.contains(",") || cleaned.contains("\"") || cleaned.contains("\n") || cleaned.contains("\r")) {
            return "\"" + cleaned + "\"";
        }
        return cleaned;
    }

    private static String escapeJson(String val) {
        if (val == null) return "";
        return val.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }
}
