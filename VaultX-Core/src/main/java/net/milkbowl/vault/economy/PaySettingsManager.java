package net.milkbowl.vault.economy;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.util.FoliaScheduler;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.Plugin;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages player /pay preferences (paytoggle), anti-spam cooldowns,
 * min/max transfer limits, and large-amount confirmation prompts.
 */
public class PaySettingsManager {

    public record PendingPayment(
            UUID targetUuid,
            String targetName,
            double amount,
            String currency,
            long expiresAtMs
    ) {}

    private static final int MAX_COOLDOWN_ENTRIES = 1024;

    private final Plugin plugin;
    private final Set<UUID> payDisabled = ConcurrentHashMap.newKeySet();
    private final Map<UUID, PendingPayment> pendingConfirmations = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastPayTimes = new ConcurrentHashMap<>();

    private volatile double minAmount = 1.0;
    private volatile double maxAmount = 0.0;
    private volatile int cooldownSeconds = 3;
    private volatile double confirmThreshold = 50000.0;
    private volatile int confirmTimeoutSeconds = 30;

    public PaySettingsManager(Plugin plugin) {
        this.plugin = plugin;
        reloadConfig();
        loadPersistedToggles();
    }

    public final void reloadConfig() {
        FileConfiguration cfg = (plugin != null) ? plugin.getConfig() : null;
        if (cfg == null) {
            return;
        }
        this.minAmount = Math.max(0.0, cfg.getDouble("pay.min-amount", 1.0));
        this.maxAmount = Math.max(0.0, cfg.getDouble("pay.max-amount", 0.0));
        this.cooldownSeconds = Math.max(0, cfg.getInt("pay.cooldown-seconds", 3));
        this.confirmThreshold = Math.max(0.0, cfg.getDouble("pay.confirm-threshold", 50000.0));
        this.confirmTimeoutSeconds = Math.max(5, cfg.getInt("pay.confirm-timeout-seconds", 30));
    }

    private void loadPersistedToggles() {
        var fm = Vault.getFailoverManager();
        if (fm == null) {
            return;
        }
        Set<UUID> loaded = fm.loadPayToggleDisabled();
        if (loaded != null && !loaded.isEmpty()) {
            payDisabled.addAll(loaded);
        }
    }

    public double getMinAmount() {
        return minAmount;
    }

    public double getMaxAmount() {
        return maxAmount;
    }

    public int getCooldownSeconds() {
        return cooldownSeconds;
    }

    public double getConfirmThreshold() {
        return confirmThreshold;
    }

    public int getConfirmTimeoutSeconds() {
        return confirmTimeoutSeconds;
    }

    public boolean isPayDisabled(UUID uuid) {
        return uuid != null && payDisabled.contains(uuid);
    }

    /**
     * Toggles incoming payment blocking for the given player.
     *
     * @return {@code true} if incoming payments are now disabled, {@code false} if enabled
     */
    public boolean togglePay(UUID uuid) {
        if (uuid == null) {
            return false;
        }
        boolean nowDisabled;
        if (payDisabled.remove(uuid)) {
            nowDisabled = false;
        } else {
            payDisabled.add(uuid);
            nowDisabled = true;
        }
        persistToggleAsync(uuid, nowDisabled);
        return nowDisabled;
    }

    public void setPayDisabled(UUID uuid, boolean disabled) {
        if (uuid == null) {
            return;
        }
        if (disabled) {
            payDisabled.add(uuid);
        } else {
            payDisabled.remove(uuid);
        }
        persistToggleAsync(uuid, disabled);
    }

    private void persistToggleAsync(UUID uuid, boolean disabled) {
        var fm = Vault.getFailoverManager();
        if (fm == null) {
            return;
        }
        if (plugin != null && plugin.getServer() != null) {
            FoliaScheduler.runAsync(plugin, () -> fm.savePayToggle(uuid, disabled));
        } else {
            fm.savePayToggle(uuid, disabled);
        }
    }

    public long getRemainingCooldownSeconds(UUID uuid) {
        if (uuid == null || cooldownSeconds <= 0) {
            return 0L;
        }
        Long lastPay = lastPayTimes.get(uuid);
        if (lastPay == null) {
            return 0L;
        }
        long elapsedMs = System.currentTimeMillis() - lastPay;
        long cooldownMs = cooldownSeconds * 1000L;
        if (elapsedMs >= cooldownMs) {
            return 0L;
        }
        long remainingMs = cooldownMs - elapsedMs;
        return (remainingMs + 999L) / 1000L;
    }

    public void recordPaymentNow(UUID uuid) {
        if (uuid == null || cooldownSeconds <= 0) {
            return;
        }
        long now = System.currentTimeMillis();
        if (lastPayTimes.size() > MAX_COOLDOWN_ENTRIES) {
            long expiryMs = cooldownSeconds * 1000L;
            lastPayTimes.entrySet().removeIf(e -> (now - e.getValue()) >= expiryMs);
        }
        lastPayTimes.put(uuid, now);
    }

    public PendingPayment createPendingConfirmation(UUID senderUuid, UUID targetUuid, String targetName, double amount, String currency) {
        if (senderUuid == null || targetUuid == null) {
            return null;
        }
        long expiresAt = System.currentTimeMillis() + (confirmTimeoutSeconds * 1000L);
        PendingPayment pending = new PendingPayment(
                targetUuid,
                targetName != null ? targetName : "Unknown",
                amount,
                currency != null ? currency : "default",
                expiresAt
        );
        pendingConfirmations.put(senderUuid, pending);
        return pending;
    }

    public PendingPayment consumePendingConfirmation(UUID senderUuid) {
        if (senderUuid == null) {
            return null;
        }
        PendingPayment pending = pendingConfirmations.remove(senderUuid);
        if (pending == null || System.currentTimeMillis() > pending.expiresAtMs()) {
            return null;
        }
        return pending;
    }

    public boolean cancelPendingConfirmation(UUID senderUuid) {
        if (senderUuid == null) {
            return false;
        }
        return pendingConfirmations.remove(senderUuid) != null;
    }

    /**
     * Cleans up transient confirmation state on quit while preserving active anti-spam cooldowns.
     */
    public void cleanupPlayer(UUID uuid) {
        if (uuid != null) {
            pendingConfirmations.remove(uuid);
        }
    }

    public void clear() {
        payDisabled.clear();
        pendingConfirmations.clear();
        lastPayTimes.clear();
    }
}
