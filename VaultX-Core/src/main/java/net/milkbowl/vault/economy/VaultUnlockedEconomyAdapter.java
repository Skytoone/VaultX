package net.milkbowl.vault.economy;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.util.UUIDCache;
import net.milkbowl.vault2.economy.AccountPermission;
import net.milkbowl.vault2.economy.EconomyResponse;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;

import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * VaultUnlocked (Vault2) BigDecimal &amp; UUID-first adapter backed by {@link OptimizedEconomy}.
 */
public class VaultUnlockedEconomyAdapter implements net.milkbowl.vault2.economy.Economy {

    private final OptimizedEconomy vaultX;
    private final Map<UUID, Map<UUID, Set<AccountPermission>>> sharedAccountPermissions = new ConcurrentHashMap<>();

    public VaultUnlockedEconomyAdapter(OptimizedEconomy vaultX) {
        this.vaultX = vaultX;
    }

    private static EconomyResponse toV2(net.milkbowl.vault.economy.EconomyResponse res) {
        if (res == null) {
            return new EconomyResponse(BigDecimal.ZERO, BigDecimal.ZERO, EconomyResponse.ResponseType.FAILURE, "Null response");
        }
        EconomyResponse.ResponseType type = switch (res.type) {
            case SUCCESS -> EconomyResponse.ResponseType.SUCCESS;
            case NOT_IMPLEMENTED -> EconomyResponse.ResponseType.NOT_IMPLEMENTED;
            default -> EconomyResponse.ResponseType.FAILURE;
        };
        return new EconomyResponse(
                BigDecimal.valueOf(res.amount),
                BigDecimal.valueOf(res.balance),
                type,
                res.errorMessage != null ? res.errorMessage : ""
        );
    }

    private static OfflinePlayer player(UUID uuid) {
        return Bukkit.getOfflinePlayer(uuid);
    }

    private static boolean isDefaultCurrency(String currency) {
        return currency == null || currency.isEmpty() || "default".equalsIgnoreCase(currency);
    }

    @Override
    public boolean isEnabled() {
        return vaultX.isEnabled();
    }

    @Override
    public String getName() {
        return vaultX.getName();
    }

    @Override
    public boolean hasSharedAccountSupport() {
        return vaultX.hasBankSupport();
    }

    @Override
    public boolean hasMultiCurrencySupport() {
        return true;
    }

    @Override
    public int fractionalDigits(String pluginName) {
        return Math.max(0, vaultX.fractionalDigits());
    }

    @Override
    public String format(BigDecimal amount) {
        return vaultX.format(amount != null ? amount.doubleValue() : 0.0);
    }

    @Override
    public String format(String pluginName, BigDecimal amount) {
        return format(amount);
    }

    @Override
    public String format(BigDecimal amount, String currency) {
        double val = amount != null ? amount.doubleValue() : 0.0;
        if (isDefaultCurrency(currency) || vaultX.getCurrencyService() == null) {
            return vaultX.format(val);
        }
        return vaultX.getCurrencyService().formatCurrency(currency, val);
    }

    @Override
    public String format(String pluginName, BigDecimal amount, String currency) {
        return format(amount, currency);
    }

    @Override
    public boolean hasCurrency(String currency) {
        if (isDefaultCurrency(currency)) return true;
        for (String c : vaultX.getSupportedCurrencies()) {
            if (c != null && c.equalsIgnoreCase(currency)) return true;
        }
        return false;
    }

    @Override
    public String getDefaultCurrency(String pluginName) {
        return "default";
    }

    @Override
    public String defaultCurrencyNamePlural(String pluginName) {
        return vaultX.currencyNamePlural();
    }

    @Override
    public String defaultCurrencyNameSingular(String pluginName) {
        return vaultX.currencyNameSingular();
    }

    @Override
    public Collection<String> currencies() {
        return vaultX.getSupportedCurrencies();
    }

    @Override
    public boolean createAccount(UUID accountID, String name) {
        return vaultX.createPlayerAccount(player(accountID));
    }

    @Override
    public boolean createAccount(UUID accountID, String name, boolean playerAccount) {
        if (playerAccount) {
            return createAccount(accountID, name);
        }
        return vaultX.createBank(accountID.toString(), name).transactionSuccess();
    }

    @Override
    public boolean createAccount(UUID accountID, String name, String worldName) {
        return vaultX.createPlayerAccount(player(accountID), worldName);
    }

    @Override
    public boolean createAccount(UUID accountID, String name, String worldName, boolean playerAccount) {
        return createAccount(accountID, name, playerAccount);
    }

    @Override
    public Map<UUID, String> getUUIDNameMap() {
        Map<UUID, String> map = new HashMap<>();
        for (org.bukkit.entity.Player p : Bukkit.getOnlinePlayers()) {
            map.put(p.getUniqueId(), p.getName());
        }
        return map;
    }

    @Override
    public Optional<String> getAccountName(UUID accountID) {
        if (accountID == null) return Optional.empty();
        String cached = UUIDCache.getName(accountID);
        if (cached != null) return Optional.of(cached);
        OfflinePlayer op = player(accountID);
        return Optional.ofNullable(op.getName());
    }

    @Override
    public boolean hasAccount(UUID accountID) {
        return accountID != null && vaultX.hasAccount(player(accountID));
    }

    @Override
    public boolean hasAccount(UUID accountID, String worldName) {
        return accountID != null && vaultX.hasAccount(player(accountID), worldName);
    }

    @Override
    public boolean renameAccount(UUID accountID, String name) {
        return false;
    }

    @Override
    public boolean renameAccount(String pluginName, UUID accountID, String name) {
        return false;
    }

    @Override
    public boolean deleteAccount(String pluginName, UUID accountID) {
        if (accountID != null) {
            sharedAccountPermissions.remove(accountID);
        }
        return vaultX.deleteBank(accountID.toString()).transactionSuccess();
    }

    @Override
    public boolean accountSupportsCurrency(String pluginName, UUID accountID, String currency) {
        return hasCurrency(currency);
    }

    @Override
    public boolean accountSupportsCurrency(String pluginName, UUID accountID, String currency, String world) {
        return hasCurrency(currency);
    }

    @Override
    public BigDecimal getBalance(String pluginName, UUID accountID) {
        if (accountID == null) return BigDecimal.ZERO;
        return BigDecimal.valueOf(vaultX.getBalance(player(accountID)));
    }

    @Override
    public BigDecimal getBalance(String pluginName, UUID accountID, String world) {
        if (accountID == null) return BigDecimal.ZERO;
        return BigDecimal.valueOf(vaultX.getBalance(player(accountID), world));
    }

    @Override
    public BigDecimal getBalance(String pluginName, UUID accountID, String world, String currency) {
        if (accountID == null) return BigDecimal.ZERO;
        if (isDefaultCurrency(currency)) {
            return getBalance(pluginName, accountID, world);
        }
        return BigDecimal.valueOf(vaultX.getCurrencyBalance(player(accountID), currency));
    }

    @Override
    public boolean has(String pluginName, UUID accountID, BigDecimal amount) {
        if (accountID == null || amount == null) return false;
        return vaultX.has(player(accountID), amount.doubleValue());
    }

    @Override
    public boolean has(String pluginName, UUID accountID, String worldName, BigDecimal amount) {
        if (accountID == null || amount == null) return false;
        return vaultX.has(player(accountID), worldName, amount.doubleValue());
    }

    @Override
    public boolean has(String pluginName, UUID accountID, String worldName, String currency, BigDecimal amount) {
        if (accountID == null || amount == null) return false;
        if (isDefaultCurrency(currency)) {
            return has(pluginName, accountID, worldName, amount);
        }
        return vaultX.hasCurrency(player(accountID), currency, amount.doubleValue());
    }

    @Override
    public EconomyResponse withdraw(String pluginName, UUID accountID, BigDecimal amount) {
        if (accountID == null || amount == null) {
            return new EconomyResponse(BigDecimal.ZERO, BigDecimal.ZERO, EconomyResponse.ResponseType.FAILURE, "Invalid arguments");
        }
        return toV2(vaultX.withdrawPlayer(player(accountID), amount.doubleValue()));
    }

    @Override
    public EconomyResponse withdraw(String pluginName, UUID accountID, String worldName, BigDecimal amount) {
        if (accountID == null || amount == null) {
            return new EconomyResponse(BigDecimal.ZERO, BigDecimal.ZERO, EconomyResponse.ResponseType.FAILURE, "Invalid arguments");
        }
        return toV2(vaultX.withdrawPlayer(player(accountID), worldName, amount.doubleValue()));
    }

    @Override
    public EconomyResponse withdraw(String pluginName, UUID accountID, String worldName, String currency, BigDecimal amount) {
        if (accountID == null || amount == null) {
            return new EconomyResponse(BigDecimal.ZERO, BigDecimal.ZERO, EconomyResponse.ResponseType.FAILURE, "Invalid arguments");
        }
        if (isDefaultCurrency(currency)) {
            return withdraw(pluginName, accountID, worldName, amount);
        }
        return toV2(vaultX.withdrawCurrencyPlayer(player(accountID), currency, amount.doubleValue()));
    }

    @Override
    public EconomyResponse deposit(String pluginName, UUID accountID, BigDecimal amount) {
        if (accountID == null || amount == null) {
            return new EconomyResponse(BigDecimal.ZERO, BigDecimal.ZERO, EconomyResponse.ResponseType.FAILURE, "Invalid arguments");
        }
        return toV2(vaultX.depositPlayer(player(accountID), amount.doubleValue()));
    }

    @Override
    public EconomyResponse deposit(String pluginName, UUID accountID, String worldName, BigDecimal amount) {
        if (accountID == null || amount == null) {
            return new EconomyResponse(BigDecimal.ZERO, BigDecimal.ZERO, EconomyResponse.ResponseType.FAILURE, "Invalid arguments");
        }
        return toV2(vaultX.depositPlayer(player(accountID), worldName, amount.doubleValue()));
    }

    @Override
    public EconomyResponse deposit(String pluginName, UUID accountID, String worldName, String currency, BigDecimal amount) {
        if (accountID == null || amount == null) {
            return new EconomyResponse(BigDecimal.ZERO, BigDecimal.ZERO, EconomyResponse.ResponseType.FAILURE, "Invalid arguments");
        }
        if (isDefaultCurrency(currency)) {
            return deposit(pluginName, accountID, worldName, amount);
        }
        return toV2(vaultX.depositCurrencyPlayer(player(accountID), currency, amount.doubleValue()));
    }

    @Override
    public boolean createSharedAccount(String pluginName, UUID accountID, String name, UUID owner) {
        if (accountID == null || owner == null) return false;
        return vaultX.createBank(accountID.toString(), player(owner)).transactionSuccess();
    }

    @Override
    public boolean isAccountOwner(String pluginName, UUID accountID, UUID uuid) {
        if (accountID == null || uuid == null) return false;
        return vaultX.isBankOwner(accountID.toString(), player(uuid)).transactionSuccess();
    }

    @Override
    public boolean setOwner(String pluginName, UUID accountID, UUID uuid) {
        if (accountID == null || uuid == null) return false;
        var fm = Vault.getFailoverManager();
        if (fm == null) return false;
        fm.addBankMember(accountID.toString(), uuid, "OWNER");
        return true;
    }

    @Override
    public boolean isAccountMember(String pluginName, UUID accountID, UUID uuid) {
        if (accountID == null || uuid == null) return false;
        return vaultX.isBankMember(accountID.toString(), player(uuid)).transactionSuccess();
    }

    @Override
    public boolean addAccountMember(String pluginName, UUID accountID, UUID uuid) {
        if (accountID == null || uuid == null) return false;
        var fm = Vault.getFailoverManager();
        if (fm == null) return false;
        fm.addBankMember(accountID.toString(), uuid, "MEMBER");
        return true;
    }

    @Override
    public boolean addAccountMember(String pluginName, UUID accountID, UUID uuid, AccountPermission... initialPermissions) {
        boolean added = addAccountMember(pluginName, accountID, uuid);
        if (added && initialPermissions != null) {
            Set<AccountPermission> perms = sharedAccountPermissions
                    .computeIfAbsent(accountID, k -> new ConcurrentHashMap<>())
                    .computeIfAbsent(uuid, k -> ConcurrentHashMap.newKeySet());
            perms.addAll(Arrays.asList(initialPermissions));
        }
        return added;
    }

    @Override
    public boolean removeAccountMember(String pluginName, UUID accountID, UUID uuid) {
        if (accountID == null || uuid == null) return false;
        var fm = Vault.getFailoverManager();
        if (fm != null) {
            fm.removeBankMember(accountID.toString(), uuid);
        }
        sharedAccountPermissions.computeIfPresent(accountID, (id, acct) -> {
            acct.remove(uuid);
            return acct.isEmpty() ? null : acct;
        });
        return true;
    }

    @Override
    public boolean hasAccountPermission(String pluginName, UUID accountID, UUID uuid, AccountPermission permission) {
        if (isAccountOwner(pluginName, accountID, uuid)) return true;
        Map<UUID, Set<AccountPermission>> acct = sharedAccountPermissions.get(accountID);
        if (acct != null) {
            Set<AccountPermission> perms = acct.get(uuid);
            if (perms != null && perms.contains(permission)) return true;
        }
        return isAccountMember(pluginName, accountID, uuid)
                && (permission == AccountPermission.BALANCE || permission == AccountPermission.DEPOSIT);
    }

    @Override
    public boolean updateAccountPermission(String pluginName, UUID accountID, UUID uuid, AccountPermission permission, boolean value) {
        if (accountID == null || uuid == null || permission == null) return false;
        Set<AccountPermission> perms = sharedAccountPermissions
                .computeIfAbsent(accountID, k -> new ConcurrentHashMap<>())
                .computeIfAbsent(uuid, k -> ConcurrentHashMap.newKeySet());
        return value ? perms.add(permission) : perms.remove(permission);
    }
}
