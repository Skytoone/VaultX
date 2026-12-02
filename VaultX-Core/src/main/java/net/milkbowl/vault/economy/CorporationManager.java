package net.milkbowl.vault.economy;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.persistence.DatabaseConnectionManager;
import net.milkbowl.vault.redis.LocalFailoverManager;
import net.milkbowl.vault.util.FoliaScheduler;
import net.milkbowl.vault.util.MoneyMath;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Manages player-owned Corporations / Companies with employees, automatic payrolls,
 * corporate treasury, taxes, and rankings.
 */
public class CorporationManager implements VaultCorporationAPI {

    private static final class CorpState {
        final String corpId;
        final String name;
        UUID ceoUuid;
        double treasuryBalance;
        final String currency;
        double taxRatePercent;
        final long createdAt;
        final Map<UUID, CorporationMember> members = new ConcurrentHashMap<>();

        CorpState(String corpId, String name, UUID ceoUuid, double treasuryBalance, String currency, double taxRatePercent, long createdAt) {
            this.corpId = corpId;
            this.name = name;
            this.ceoUuid = ceoUuid;
            this.treasuryBalance = treasuryBalance;
            this.currency = currency;
            this.taxRatePercent = taxRatePercent;
            this.createdAt = createdAt;
        }

        CorporationInfo toInfo() {
            return new CorporationInfo(corpId, name, ceoUuid, treasuryBalance, currency, taxRatePercent, createdAt, members.size());
        }
    }

    private final Plugin plugin;
    private final ExecutorService asyncExecutor;
    private final Supplier<LocalFailoverManager> failoverSupplier;
    private final Supplier<Economy> economySupplier;
    private final Function<UUID, OfflinePlayer> offlinePlayerResolver;

    private final Map<String, CorpState> corporations = new ConcurrentHashMap<>();
    private final Map<UUID, String> playerToCorp = new ConcurrentHashMap<>();
    private final ReentrantLock lock = new ReentrantLock();
    private BukkitTask payrollTask;

    public CorporationManager(Plugin plugin, ExecutorService asyncExecutor) {
        this(plugin, asyncExecutor, Vault::getFailoverManager, Vault::getPrimaryEconomy, Bukkit::getOfflinePlayer);
    }

    public CorporationManager(
            Plugin plugin,
            ExecutorService asyncExecutor,
            Supplier<LocalFailoverManager> failoverSupplier,
            Supplier<Economy> economySupplier,
            Function<UUID, OfflinePlayer> offlinePlayerResolver) {
        this.plugin = plugin;
        this.asyncExecutor = asyncExecutor;
        this.failoverSupplier = failoverSupplier;
        this.economySupplier = economySupplier;
        this.offlinePlayerResolver = offlinePlayerResolver;

        if (plugin != null) {
            FoliaScheduler.runAsync(plugin, this::loadFromDb);
            long intervalMin = Math.max(1L, plugin.getConfig().getLong("corporations.payroll-interval-minutes", 60L));
            long ticks = intervalMin * 60L * 20L;
            this.payrollTask = FoliaScheduler.runTimerAsync(plugin, this::processPayrollsSync, ticks, ticks);
        } else {
            loadFromDb();
        }
    }

    public void close() {
        if (payrollTask != null) {
            try {
                payrollTask.cancel();
            } catch (Exception ignored) {}
            payrollTask = null;
        }
        corporations.clear();
        playerToCorp.clear();
    }

    private DatabaseConnectionManager getDb() {
        LocalFailoverManager fm = failoverSupplier.get();
        return fm != null ? fm.getDbManager() : null;
    }

    private void loadFromDb() {
        DatabaseConnectionManager db = getDb();
        if (db == null) return;
        lock.lock();
        try {
            db.executeDatabaseOperation(conn -> {
                try (PreparedStatement ps = conn.prepareStatement("SELECT corp_id, name, ceo_uuid, treasury_balance, currency, tax_rate_percent, created_at FROM player_corporations");
                     ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String id = rs.getString("corp_id");
                        CorpState state = new CorpState(
                                id,
                                rs.getString("name"),
                                UUID.fromString(rs.getString("ceo_uuid")),
                                rs.getDouble("treasury_balance"),
                                rs.getString("currency"),
                                rs.getDouble("tax_rate_percent"),
                                rs.getLong("created_at")
                        );
                        corporations.put(id, state);
                    }
                }
                try (PreparedStatement ps = conn.prepareStatement("SELECT corp_id, player_uuid, role, salary, joined_at FROM corporation_members");
                     ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String corpId = rs.getString("corp_id");
                        CorpState state = corporations.get(corpId);
                        if (state == null) continue;
                        UUID pUuid = UUID.fromString(rs.getString("player_uuid"));
                        CorpRole role = CorpRole.valueOf(rs.getString("role"));
                        CorporationMember member = new CorporationMember(corpId, pUuid, role, rs.getDouble("salary"), rs.getLong("joined_at"));
                        state.members.put(pUuid, member);
                        playerToCorp.put(pUuid, corpId);
                    }
                }
            }, "Failed to load corporations");
        } finally {
            lock.unlock();
        }
    }

    private void saveCorp(CorpState c) {
        DatabaseConnectionManager db = getDb();
        if (db == null) return;
        String sql = db.isMySQL()
                ? "INSERT INTO player_corporations (corp_id, name, ceo_uuid, treasury_balance, currency, tax_rate_percent, created_at) VALUES (?, ?, ?, ?, ?, ?, ?) ON DUPLICATE KEY UPDATE name=VALUES(name), ceo_uuid=VALUES(ceo_uuid), treasury_balance=VALUES(treasury_balance), tax_rate_percent=VALUES(tax_rate_percent)"
                : "INSERT INTO player_corporations (corp_id, name, ceo_uuid, treasury_balance, currency, tax_rate_percent, created_at) VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (corp_id) DO UPDATE SET name=EXCLUDED.name, ceo_uuid=EXCLUDED.ceo_uuid, treasury_balance=EXCLUDED.treasury_balance, tax_rate_percent=EXCLUDED.tax_rate_percent";
        db.executeDatabaseOperation(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, c.corpId);
                ps.setString(2, c.name);
                ps.setString(3, c.ceoUuid.toString());
                ps.setDouble(4, c.treasuryBalance);
                ps.setString(5, c.currency);
                ps.setDouble(6, c.taxRatePercent);
                ps.setLong(7, c.createdAt);
                ps.executeUpdate();
            }
        }, "Failed to save corporation");
    }

    private void saveMember(CorporationMember m) {
        DatabaseConnectionManager db = getDb();
        if (db == null) return;
        String sql = db.isMySQL()
                ? "INSERT INTO corporation_members (corp_id, player_uuid, role, salary, joined_at) VALUES (?, ?, ?, ?, ?) ON DUPLICATE KEY UPDATE role=VALUES(role), salary=VALUES(salary)"
                : "INSERT INTO corporation_members (corp_id, player_uuid, role, salary, joined_at) VALUES (?, ?, ?, ?, ?) ON CONFLICT (corp_id, player_uuid) DO UPDATE SET role=EXCLUDED.role, salary=EXCLUDED.salary";
        db.executeDatabaseOperation(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, m.corpId());
                ps.setString(2, m.playerUuid().toString());
                ps.setString(3, m.role().name());
                ps.setDouble(4, m.salary());
                ps.setLong(5, m.joinedAt());
                ps.executeUpdate();
            }
        }, "Failed to save corporation member");
    }

    private CorpState findCorp(String idOrName) {
        if (idOrName == null) return null;
        CorpState byId = corporations.get(idOrName.toLowerCase(Locale.ROOT));
        if (byId != null) return byId;
        for (CorpState c : corporations.values()) {
            if (c.name.equalsIgnoreCase(idOrName)) return c;
        }
        return null;
    }

    @Override
    public CompletableFuture<CorpActionResult> createCorporationAsync(UUID ceoUuid, String name, String currency) {
        return CompletableFuture.supplyAsync(() -> {
            if (ceoUuid == null || name == null || name.trim().isEmpty()) {
                return new CorpActionResult(false, "Invalid corporation name.", null);
            }
            String cleanName = name.trim();
            if (cleanName.length() > 32) {
                return new CorpActionResult(false, "Corporation name too long (max 32 chars).", null);
            }
            Economy econ = economySupplier.get();
            if (econ == null) {
                return new CorpActionResult(false, "Economy unavailable.", null);
            }
            double creationCost = plugin != null ? plugin.getConfig().getDouble("corporations.creation-cost", 10000.0) : 0.0;
            double defaultTax = plugin != null ? plugin.getConfig().getDouble("corporations.default-tax-percent", 5.0) : 5.0;
            String curr = (currency == null || currency.isEmpty()) ? "default" : currency.toLowerCase(Locale.ROOT);

            lock.lock();
            try {
                if (playerToCorp.containsKey(ceoUuid)) {
                    return new CorpActionResult(false, "You already belong to a corporation.", null);
                }
                if (findCorp(cleanName) != null) {
                    return new CorpActionResult(false, "A corporation with that name already exists.", null);
                }
                if (creationCost > 0) {
                    OfflinePlayer ceoPlayer = offlinePlayerResolver.apply(ceoUuid);
                    if (ceoPlayer == null || !econ.has(ceoPlayer, creationCost)) {
                        return new CorpActionResult(false, "Insufficient funds to found a corporation (cost: " + creationCost + ").", null);
                    }
                    EconomyResponse w = econ.withdrawPlayer(ceoPlayer, creationCost);
                    if (w == null || !w.transactionSuccess()) {
                        return new CorpActionResult(false, "Failed to charge corporation creation fee.", null);
                    }
                }
                String corpId = "corp_" + UUID.randomUUID().toString().substring(0, 8);
                long now = System.currentTimeMillis();
                CorpState state = new CorpState(corpId, cleanName, ceoUuid, 0.0, curr, defaultTax, now);
                CorporationMember ceoMember = new CorporationMember(corpId, ceoUuid, CorpRole.CEO, 0.0, now);
                state.members.put(ceoUuid, ceoMember);
                corporations.put(corpId, state);
                playerToCorp.put(ceoUuid, corpId);
                saveCorp(state);
                saveMember(ceoMember);
                return new CorpActionResult(true, "Corporation '" + cleanName + "' founded!", corpId);
            } finally {
                lock.unlock();
            }
        }, asyncExecutor);
    }

    @Override
    public CompletableFuture<CorpActionResult> disbandCorporationAsync(String corpId, UUID requesterUuid) {
        return CompletableFuture.supplyAsync(() -> {
            lock.lock();
            try {
                CorpState c = findCorp(corpId);
                if (c == null) return new CorpActionResult(false, "Corporation not found.", corpId);
                if (!c.ceoUuid.equals(requesterUuid)) {
                    return new CorpActionResult(false, "Only the CEO can disband the corporation.", c.corpId);
                }
                if (c.treasuryBalance > 0) {
                    Economy econ = economySupplier.get();
                    OfflinePlayer ceo = offlinePlayerResolver.apply(c.ceoUuid);
                    if (econ != null && ceo != null) {
                        deposit(econ, ceo, c.currency, c.treasuryBalance);
                    }
                }
                for (UUID mUuid : c.members.keySet()) {
                    playerToCorp.remove(mUuid);
                }
                corporations.remove(c.corpId);
                DatabaseConnectionManager db = getDb();
                if (db != null) {
                    db.executeDatabaseOperation(conn -> {
                        try (PreparedStatement ps1 = conn.prepareStatement("DELETE FROM corporation_members WHERE corp_id = ?");
                             PreparedStatement ps2 = conn.prepareStatement("DELETE FROM player_corporations WHERE corp_id = ?")) {
                            ps1.setString(1, c.corpId);
                            ps1.executeUpdate();
                            ps2.setString(1, c.corpId);
                            ps2.executeUpdate();
                        }
                    }, "Failed to delete corporation");
                }
                return new CorpActionResult(true, "Corporation '" + c.name + "' disbanded.", c.corpId);
            } finally {
                lock.unlock();
            }
        }, asyncExecutor);
    }

    @Override
    public CompletableFuture<CorpActionResult> hireEmployeeAsync(String corpId, UUID actorUuid, UUID targetUuid, double salary) {
        return CompletableFuture.supplyAsync(() -> {
            if (targetUuid == null || salary < 0 || Double.isNaN(salary) || Double.isInfinite(salary)) {
                return new CorpActionResult(false, "Invalid hire parameters.", corpId);
            }
            int maxMembers = plugin != null ? plugin.getConfig().getInt("corporations.max-members", 25) : 25;
            lock.lock();
            try {
                CorpState c = findCorp(corpId);
                if (c == null) return new CorpActionResult(false, "Corporation not found.", corpId);
                CorporationMember actor = c.members.get(actorUuid);
                if (actor == null || (actor.role() != CorpRole.CEO && actor.role() != CorpRole.MANAGER)) {
                    return new CorpActionResult(false, "Only CEO or Managers can hire employees.", c.corpId);
                }
                if (playerToCorp.containsKey(targetUuid)) {
                    return new CorpActionResult(false, "Target player is already in a corporation.", c.corpId);
                }
                if (c.members.size() >= maxMembers) {
                    return new CorpActionResult(false, "Corporation member limit reached (" + maxMembers + ").", c.corpId);
                }
                CorporationMember member = new CorporationMember(c.corpId, targetUuid, CorpRole.EMPLOYEE, MoneyMath.round(salary), System.currentTimeMillis());
                c.members.put(targetUuid, member);
                playerToCorp.put(targetUuid, c.corpId);
                saveMember(member);
                return new CorpActionResult(true, "Employee hired with salary " + member.salary() + " " + c.currency + ".", c.corpId);
            } finally {
                lock.unlock();
            }
        }, asyncExecutor);
    }

    @Override
    public CompletableFuture<CorpActionResult> fireEmployeeAsync(String corpId, UUID actorUuid, UUID targetUuid) {
        return CompletableFuture.supplyAsync(() -> {
            lock.lock();
            try {
                CorpState c = findCorp(corpId);
                if (c == null) return new CorpActionResult(false, "Corporation not found.", corpId);
                CorporationMember actor = c.members.get(actorUuid);
                if (actor == null || (actor.role() != CorpRole.CEO && actor.role() != CorpRole.MANAGER)) {
                    return new CorpActionResult(false, "Insufficient permissions.", c.corpId);
                }
                if (c.ceoUuid.equals(targetUuid)) {
                    return new CorpActionResult(false, "Cannot fire the CEO.", c.corpId);
                }
                if (c.members.remove(targetUuid) == null) {
                    return new CorpActionResult(false, "Player is not in this corporation.", c.corpId);
                }
                playerToCorp.remove(targetUuid);
                DatabaseConnectionManager db = getDb();
                if (db != null) {
                    db.executeDatabaseOperation(conn -> {
                        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM corporation_members WHERE corp_id = ? AND player_uuid = ?")) {
                            ps.setString(1, c.corpId);
                            ps.setString(2, targetUuid.toString());
                            ps.executeUpdate();
                        }
                    }, "Failed to remove corporation member");
                }
                return new CorpActionResult(true, "Employee removed from corporation.", c.corpId);
            } finally {
                lock.unlock();
            }
        }, asyncExecutor);
    }

    @Override
    public CompletableFuture<CorpActionResult> setSalaryAsync(String corpId, UUID actorUuid, UUID targetUuid, double newSalary) {
        return CompletableFuture.supplyAsync(() -> {
            if (newSalary < 0 || Double.isNaN(newSalary) || Double.isInfinite(newSalary)) {
                return new CorpActionResult(false, "Invalid salary amount.", corpId);
            }
            lock.lock();
            try {
                CorpState c = findCorp(corpId);
                if (c == null) return new CorpActionResult(false, "Corporation not found.", corpId);
                if (!c.ceoUuid.equals(actorUuid)) {
                    return new CorpActionResult(false, "Only the CEO can adjust salaries.", c.corpId);
                }
                CorporationMember existing = c.members.get(targetUuid);
                if (existing == null) return new CorpActionResult(false, "Member not found.", c.corpId);
                CorporationMember updated = new CorporationMember(existing.corpId(), existing.playerUuid(), existing.role(), MoneyMath.round(newSalary), existing.joinedAt());
                c.members.put(targetUuid, updated);
                saveMember(updated);
                return new CorpActionResult(true, "Salary updated to " + updated.salary() + " " + c.currency + ".", c.corpId);
            } finally {
                lock.unlock();
            }
        }, asyncExecutor);
    }

    @Override
    public CompletableFuture<CorpActionResult> depositTreasuryAsync(String corpId, UUID actorUuid, double amount) {
        return CompletableFuture.supplyAsync(() -> {
            if (!MoneyMath.isValidPositive(amount)) {
                return new CorpActionResult(false, "Amount must be positive.", corpId);
            }
            Economy econ = economySupplier.get();
            OfflinePlayer actor = offlinePlayerResolver.apply(actorUuid);
            if (econ == null || actor == null) return new CorpActionResult(false, "Economy unavailable.", corpId);

            lock.lock();
            try {
                CorpState c = findCorp(corpId);
                if (c == null) return new CorpActionResult(false, "Corporation not found.", corpId);
                EconomyResponse w = withdraw(econ, actor, c.currency, amount);
                if (w == null || !w.transactionSuccess()) {
                    return new CorpActionResult(false, "Insufficient funds.", c.corpId);
                }
                c.treasuryBalance = MoneyMath.add(c.treasuryBalance, amount);
                saveCorp(c);
                return new CorpActionResult(true, "Deposited " + amount + " " + c.currency + " into treasury.", c.corpId);
            } finally {
                lock.unlock();
            }
        }, asyncExecutor);
    }

    @Override
    public CompletableFuture<CorpActionResult> withdrawTreasuryAsync(String corpId, UUID actorUuid, double amount) {
        return CompletableFuture.supplyAsync(() -> {
            if (!MoneyMath.isValidPositive(amount)) {
                return new CorpActionResult(false, "Amount must be positive.", corpId);
            }
            Economy econ = economySupplier.get();
            OfflinePlayer actor = offlinePlayerResolver.apply(actorUuid);
            if (econ == null || actor == null) return new CorpActionResult(false, "Economy unavailable.", corpId);

            lock.lock();
            try {
                CorpState c = findCorp(corpId);
                if (c == null) return new CorpActionResult(false, "Corporation not found.", corpId);
                if (!c.ceoUuid.equals(actorUuid)) {
                    return new CorpActionResult(false, "Only the CEO can withdraw from corporate treasury.", c.corpId);
                }
                if (MoneyMath.compare(c.treasuryBalance, amount) < 0) {
                    return new CorpActionResult(false, "Insufficient corporate treasury funds.", c.corpId);
                }
                EconomyResponse d = deposit(econ, actor, c.currency, amount);
                if (d == null || !d.transactionSuccess()) {
                    return new CorpActionResult(false, "Failed to deposit funds to CEO.", c.corpId);
                }
                c.treasuryBalance = MoneyMath.subtractNonNegative(c.treasuryBalance, amount);
                saveCorp(c);
                return new CorpActionResult(true, "Withdrew " + amount + " " + c.currency + " from treasury.", c.corpId);
            } finally {
                lock.unlock();
            }
        }, asyncExecutor);
    }

    @Override
    public CompletableFuture<Integer> processPayrollsAsync() {
        return CompletableFuture.supplyAsync(this::processPayrollsSync, asyncExecutor);
    }

    private int processPayrollsSync() {
        Economy econ = economySupplier.get();
        if (econ == null) return 0;
        int paidCount = 0;

        lock.lock();
        try {
            for (CorpState c : corporations.values()) {
                boolean changed = false;
                for (CorporationMember m : c.members.values()) {
                    if (m.salary() <= 0) continue;
                    if (MoneyMath.compare(c.treasuryBalance, m.salary()) < 0) {
                        break; // Treasury cannot cover this salary
                    }
                    OfflinePlayer emp = offlinePlayerResolver.apply(m.playerUuid());
                    if (emp == null) continue;
                    double tax = c.taxRatePercent > 0 ? MoneyMath.round(m.salary() * (c.taxRatePercent / 100.0)) : 0.0;
                    double netPay = MoneyMath.subtractNonNegative(m.salary(), tax);
                    EconomyResponse d = deposit(econ, emp, c.currency, netPay);
                    if (d != null && d.transactionSuccess()) {
                        c.treasuryBalance = MoneyMath.subtractNonNegative(c.treasuryBalance, m.salary());
                        changed = true;
                        paidCount++;
                    }
                }
                if (changed) {
                    saveCorp(c);
                }
            }
        } finally {
            lock.unlock();
        }
        return paidCount;
    }

    @Override
    public CompletableFuture<CorporationInfo> getCorporationAsync(String corpIdOrName) {
        return CompletableFuture.supplyAsync(() -> {
            CorpState c = findCorp(corpIdOrName);
            return c != null ? c.toInfo() : null;
        }, asyncExecutor);
    }

    @Override
    public CompletableFuture<List<CorporationMember>> getMembersAsync(String corpId) {
        return CompletableFuture.supplyAsync(() -> {
            CorpState c = findCorp(corpId);
            if (c == null) return Collections.emptyList();
            return new ArrayList<>(c.members.values());
        }, asyncExecutor);
    }

    @Override
    public CompletableFuture<List<CorporationInfo>> getTopCorporationsAsync(int limit) {
        return CompletableFuture.supplyAsync(() -> {
            int max = Math.max(1, limit);
            List<CorporationInfo> list = new ArrayList<>(corporations.size());
            for (CorpState c : corporations.values()) {
                list.add(c.toInfo());
            }
            list.sort((a, b) -> Double.compare(b.treasuryBalance(), a.treasuryBalance()));
            return list.size() > max ? list.subList(0, max) : list;
        }, asyncExecutor);
    }

    @Override
    public CompletableFuture<CorporationInfo> getPlayerCorporationAsync(UUID playerUuid) {
        return CompletableFuture.supplyAsync(() -> {
            if (playerUuid == null) return null;
            String corpId = playerToCorp.get(playerUuid);
            CorpState c = corpId != null ? corporations.get(corpId) : null;
            return c != null ? c.toInfo() : null;
        }, asyncExecutor);
    }

    private static EconomyResponse withdraw(Economy econ, OfflinePlayer player, String currency, double amount) {
        if ("default".equalsIgnoreCase(currency) || !(econ instanceof MultiCurrencyEconomy mc)) {
            return econ.withdrawPlayer(player, amount);
        }
        return mc.withdrawCurrencyPlayer(player, currency, amount);
    }

    private static EconomyResponse deposit(Economy econ, OfflinePlayer player, String currency, double amount) {
        if ("default".equalsIgnoreCase(currency) || !(econ instanceof MultiCurrencyEconomy mc)) {
            return econ.depositPlayer(player, amount);
        }
        return mc.depositCurrencyPlayer(player, currency, amount);
    }
}
