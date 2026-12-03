package fr.skynex.vaultx.util;

import net.milkbowl.vault.economy.EconomyResponse;
import net.milkbowl.vault.economy.MultiCurrencyEconomy;
import net.milkbowl.vault.economy.VaultAsyncEconomy;
import net.milkbowl.vault.economy.VaultFormatAPI;
import org.bukkit.OfflinePlayer;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lightweight mock test kit for external plugin developers to write unit tests without requiring a running Spigot server.
 */
public final class VaultXTestKit {

    private VaultXTestKit() {}

    /**
     * Creates an in-memory mock MultiCurrencyEconomy instance pre-populated with starting balances.
     * Supports player balances (OfflinePlayer &amp; String), multi-currency, transfers, and in-memory banks.
     *
     * @param defaultStartingBalance Starting balance for default currency
     * @return MultiCurrencyEconomy mock instance
     */
    public static MultiCurrencyEconomy createMockEconomy(double defaultStartingBalance) {
        return new MockMultiCurrencyEconomy(defaultStartingBalance);
    }

    /**
     * Creates an in-memory mock VaultAsyncEconomy backed by a mock MultiCurrencyEconomy.
     *
     * @param defaultStartingBalance Starting balance for default currency
     * @return VaultAsyncEconomy mock instance
     */
    public static VaultAsyncEconomy createMockAsyncEconomy(double defaultStartingBalance) {
        return createMockAsyncEconomy(createMockEconomy(defaultStartingBalance));
    }

    /**
     * Wraps any MultiCurrencyEconomy (e.g. from {@link #createMockEconomy(double)}) in a mock VaultAsyncEconomy.
     *
     * @param economy Backing MultiCurrencyEconomy instance
     * @return VaultAsyncEconomy mock instance
     */
    public static VaultAsyncEconomy createMockAsyncEconomy(MultiCurrencyEconomy economy) {
        return new MockAsyncEconomy(economy);
    }

    /**
     * Creates a lightweight mock {@link VaultFormatAPI} for formatting tests without a running server.
     */
    public static VaultFormatAPI createMockFormatAPI() {
        return new VaultFormatAPI() {
            @Override
            public String formatCurrency(String currency, double amount) {
                return formatCurrency(currency, amount, Locale.US);
            }

            @Override
            public String formatCurrency(String currency, double amount, Locale locale) {
                String sym = getCurrencySymbol(currency);
                String num = String.format(locale != null ? locale : Locale.US, "%,.2f", amount);
                return "$".equals(sym) ? sym + num : num + " " + sym;
            }

            @Override
            public String getCurrencySymbol(String currency) {
                if (currency == null || currency.equalsIgnoreCase("default")) return "$";
                return switch (currency.toLowerCase(Locale.ROOT)) {
                    case "gems" -> "💎";
                    case "tokens", "coins" -> "🪙";
                    default -> currency.toUpperCase(Locale.ROOT);
                };
            }
        };
    }

    private static class MockBank {
        final String owner;
        final Set<String> members = ConcurrentHashMap.newKeySet();
        double balance;

        MockBank(String owner, double balance) {
            this.owner = owner;
            this.balance = balance;
        }
    }

    private static class MockMultiCurrencyEconomy implements MultiCurrencyEconomy {

        private final Map<UUID, Map<String, Double>> balances = new ConcurrentHashMap<>();
        private final Map<String, MockBank> banks = new ConcurrentHashMap<>();
        private final double startingBalance;

        public MockMultiCurrencyEconomy(double startingBalance) {
            this.startingBalance = startingBalance;
        }

        private UUID keyFor(String playerName) {
            String normalized = playerName == null ? "" : playerName.toLowerCase(Locale.ROOT);
            return UUID.nameUUIDFromBytes(("OfflinePlayer:" + normalized).getBytes(StandardCharsets.UTF_8));
        }

        private UUID keyFor(OfflinePlayer player) {
            return player.getUniqueId();
        }

        private double getBal(UUID uuid, String currency) {
            String curr = currency == null ? "default" : currency.toLowerCase(Locale.ROOT);
            return balances.computeIfAbsent(uuid, k -> new ConcurrentHashMap<>()).getOrDefault(curr, startingBalance);
        }

        private void setBal(UUID uuid, String currency, double val) {
            String curr = currency == null ? "default" : currency.toLowerCase(Locale.ROOT);
            balances.computeIfAbsent(uuid, k -> new ConcurrentHashMap<>()).put(curr, val);
        }

        @Override public boolean isEnabled() { return true; }
        @Override public String getName() { return "VaultX-MockTestKit"; }
        @Override public boolean hasBankSupport() { return true; }
        @Override public int fractionalDigits() { return 2; }
        @Override public String format(double amount) { return String.format(Locale.US, "%.2f", amount); }
        @Override public String currencyNamePlural() { return "Dollars"; }
        @Override public String currencyNameSingular() { return "Dollar"; }

        @Override public boolean hasAccount(String playerName) { return playerName != null; }
        @Override public boolean hasAccount(OfflinePlayer player) { return player != null; }
        @Override public boolean hasAccount(String playerName, String worldName) { return hasAccount(playerName); }
        @Override public boolean hasAccount(OfflinePlayer player, String worldName) { return hasAccount(player); }

        @Override public double getBalance(String playerName) { return playerName != null ? getBal(keyFor(playerName), "default") : startingBalance; }
        @Override public double getBalance(OfflinePlayer player) { return player != null ? getBal(keyFor(player), "default") : startingBalance; }
        @Override public double getBalance(String playerName, String world) { return getBalance(playerName); }
        @Override public double getBalance(OfflinePlayer player, String world) { return getBalance(player); }

        @Override public boolean has(String playerName, double amount) { return getBalance(playerName) >= amount; }
        @Override public boolean has(OfflinePlayer player, double amount) { return getBalance(player) >= amount; }
        @Override public boolean has(String playerName, String worldName, double amount) { return has(playerName, amount); }
        @Override public boolean has(OfflinePlayer player, String worldName, double amount) { return has(player, amount); }

        @Override
        public EconomyResponse withdrawPlayer(OfflinePlayer player, double amount) {
            if (player == null) return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Player null");
            return withdrawByUuid(keyFor(player), "default", amount);
        }

        @Override
        public EconomyResponse withdrawPlayer(String playerName, double amount) {
            if (playerName == null) return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Player name null");
            return withdrawByUuid(keyFor(playerName), "default", amount);
        }

        @Override public EconomyResponse withdrawPlayer(String playerName, String worldName, double amount) { return withdrawPlayer(playerName, amount); }
        @Override public EconomyResponse withdrawPlayer(OfflinePlayer player, String worldName, double amount) { return withdrawPlayer(player, amount); }

        @Override
        public EconomyResponse depositPlayer(OfflinePlayer player, double amount) {
            if (player == null) return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Player null");
            return depositByUuid(keyFor(player), "default", amount);
        }

        @Override
        public EconomyResponse depositPlayer(String playerName, double amount) {
            if (playerName == null) return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Player name null");
            return depositByUuid(keyFor(playerName), "default", amount);
        }

        @Override public EconomyResponse depositPlayer(String playerName, String worldName, double amount) { return depositPlayer(playerName, amount); }
        @Override public EconomyResponse depositPlayer(OfflinePlayer player, String worldName, double amount) { return depositPlayer(player, amount); }

        private EconomyResponse withdrawByUuid(UUID uuid, String currency, double amount) {
            if (Double.isNaN(amount) || Double.isInfinite(amount) || amount < 0) {
                return new EconomyResponse(0, getBal(uuid, currency), EconomyResponse.ResponseType.FAILURE, "Invalid amount");
            }
            double current = getBal(uuid, currency);
            if (current >= amount) {
                double newBal = current - amount;
                setBal(uuid, currency, newBal);
                return new EconomyResponse(amount, newBal, EconomyResponse.ResponseType.SUCCESS, "");
            }
            return new EconomyResponse(0, current, EconomyResponse.ResponseType.FAILURE, "Insufficient funds");
        }

        private EconomyResponse depositByUuid(UUID uuid, String currency, double amount) {
            if (Double.isNaN(amount) || Double.isInfinite(amount) || amount < 0) {
                return new EconomyResponse(0, getBal(uuid, currency), EconomyResponse.ResponseType.FAILURE, "Invalid amount");
            }
            double newBal = getBal(uuid, currency) + amount;
            setBal(uuid, currency, newBal);
            return new EconomyResponse(amount, newBal, EconomyResponse.ResponseType.SUCCESS, "");
        }

        @Override
        public EconomyResponse createBank(String name, String player) {
            if (name == null || name.isBlank()) return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Invalid bank name");
            if (banks.putIfAbsent(name.toLowerCase(Locale.ROOT), new MockBank(player, 0.0)) != null) {
                return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Bank already exists");
            }
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.SUCCESS, "");
        }

        @Override public EconomyResponse createBank(String name, OfflinePlayer player) { return createBank(name, player != null ? player.getUniqueId().toString() : ""); }

        @Override
        public EconomyResponse deleteBank(String name) {
            if (name == null || banks.remove(name.toLowerCase(Locale.ROOT)) == null) {
                return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Bank not found");
            }
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.SUCCESS, "");
        }

        @Override
        public EconomyResponse bankBalance(String name) {
            MockBank bank = name == null ? null : banks.get(name.toLowerCase(Locale.ROOT));
            if (bank == null) return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Bank not found");
            return new EconomyResponse(0, bank.balance, EconomyResponse.ResponseType.SUCCESS, "");
        }

        @Override
        public EconomyResponse bankHas(String name, double amount) {
            MockBank bank = name == null ? null : banks.get(name.toLowerCase(Locale.ROOT));
            if (bank == null) return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Bank not found");
            if (bank.balance >= amount) return new EconomyResponse(amount, bank.balance, EconomyResponse.ResponseType.SUCCESS, "");
            return new EconomyResponse(0, bank.balance, EconomyResponse.ResponseType.FAILURE, "Insufficient bank funds");
        }

        @Override
        public EconomyResponse bankWithdraw(String name, double amount) {
            MockBank bank = name == null ? null : banks.get(name.toLowerCase(Locale.ROOT));
            if (bank == null) return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Bank not found");
            synchronized (bank) {
                if (amount < 0 || bank.balance < amount) {
                    return new EconomyResponse(0, bank.balance, EconomyResponse.ResponseType.FAILURE, "Insufficient bank funds");
                }
                bank.balance -= amount;
                return new EconomyResponse(amount, bank.balance, EconomyResponse.ResponseType.SUCCESS, "");
            }
        }

        @Override
        public EconomyResponse bankDeposit(String name, double amount) {
            MockBank bank = name == null ? null : banks.get(name.toLowerCase(Locale.ROOT));
            if (bank == null) return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Bank not found");
            synchronized (bank) {
                if (amount < 0) return new EconomyResponse(0, bank.balance, EconomyResponse.ResponseType.FAILURE, "Invalid amount");
                bank.balance += amount;
                return new EconomyResponse(amount, bank.balance, EconomyResponse.ResponseType.SUCCESS, "");
            }
        }

        @Override
        public EconomyResponse isBankOwner(String name, String playerName) {
            MockBank bank = name == null ? null : banks.get(name.toLowerCase(Locale.ROOT));
            if (bank == null) return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Bank not found");
            boolean owner = Objects.equals(bank.owner, playerName);
            return new EconomyResponse(0, bank.balance, owner ? EconomyResponse.ResponseType.SUCCESS : EconomyResponse.ResponseType.FAILURE, "");
        }

        @Override public EconomyResponse isBankOwner(String name, OfflinePlayer player) { return isBankOwner(name, player != null ? player.getUniqueId().toString() : ""); }

        @Override
        public EconomyResponse isBankMember(String name, String playerName) {
            MockBank bank = name == null ? null : banks.get(name.toLowerCase(Locale.ROOT));
            if (bank == null) return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Bank not found");
            boolean member = Objects.equals(bank.owner, playerName) || (playerName != null && bank.members.contains(playerName));
            return new EconomyResponse(0, bank.balance, member ? EconomyResponse.ResponseType.SUCCESS : EconomyResponse.ResponseType.FAILURE, "");
        }

        @Override public EconomyResponse isBankMember(String name, OfflinePlayer player) { return isBankMember(name, player != null ? player.getUniqueId().toString() : ""); }
        @Override public List<String> getBanks() { return new ArrayList<>(banks.keySet()); }
        @Override public boolean createPlayerAccount(String playerName) { return true; }
        @Override public boolean createPlayerAccount(OfflinePlayer player) { return true; }
        @Override public boolean createPlayerAccount(String playerName, String worldName) { return true; }
        @Override public boolean createPlayerAccount(OfflinePlayer player, String worldName) { return true; }

        @Override public List<String> getSupportedCurrencies() { return List.of("default", "gems", "tokens"); }
        @Override public double getCurrencyBalance(OfflinePlayer player, String currency) { return player != null ? getBal(keyFor(player), currency) : startingBalance; }
        @Override public double getCurrencyBalance(String playerName, String currency) { return playerName != null ? getBal(keyFor(playerName), currency) : startingBalance; }

        @Override
        public EconomyResponse withdrawCurrencyPlayer(OfflinePlayer player, String currency, double amount) {
            if (player == null) return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Player null");
            return withdrawByUuid(keyFor(player), currency, amount);
        }

        @Override
        public EconomyResponse withdrawCurrencyPlayer(String playerName, String currency, double amount) {
            if (playerName == null) return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Player name null");
            return withdrawByUuid(keyFor(playerName), currency, amount);
        }

        @Override
        public EconomyResponse depositCurrencyPlayer(OfflinePlayer player, String currency, double amount) {
            if (player == null) return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Player null");
            return depositByUuid(keyFor(player), currency, amount);
        }

        @Override
        public EconomyResponse depositCurrencyPlayer(String playerName, String currency, double amount) {
            if (playerName == null) return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Player name null");
            return depositByUuid(keyFor(playerName), currency, amount);
        }

        @Override public boolean hasCurrencyAccount(OfflinePlayer player, String currency) { return player != null; }
        @Override public boolean hasCurrency(OfflinePlayer player, String currency, double amount) { return getCurrencyBalance(player, currency) >= amount; }

        @Override
        public EconomyResponse setCurrencyBalance(OfflinePlayer player, String currency, double targetBalance) {
            if (player == null || Double.isNaN(targetBalance) || Double.isInfinite(targetBalance) || targetBalance < 0) {
                return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Invalid player or target balance");
            }
            setBal(keyFor(player), currency, targetBalance);
            return new EconomyResponse(targetBalance, targetBalance, EconomyResponse.ResponseType.SUCCESS, "");
        }
    }

    private static class MockAsyncEconomy implements VaultAsyncEconomy {
        private final MultiCurrencyEconomy economy;

        MockAsyncEconomy(MultiCurrencyEconomy economy) {
            this.economy = economy;
        }

        @Override public CompletableFuture<Double> getBalanceAsync(OfflinePlayer player) { return CompletableFuture.completedFuture(economy.getBalance(player)); }
        @Override public CompletableFuture<Double> getBalanceAsync(String playerName) { return CompletableFuture.completedFuture(economy.getBalance(playerName)); }
        @Override public CompletableFuture<EconomyResponse> withdrawPlayerAsync(OfflinePlayer player, double amount) { return CompletableFuture.completedFuture(economy.withdrawPlayer(player, amount)); }
        @Override public CompletableFuture<EconomyResponse> withdrawPlayerAsync(String playerName, double amount) { return CompletableFuture.completedFuture(economy.withdrawPlayer(playerName, amount)); }
        @Override public CompletableFuture<EconomyResponse> depositPlayerAsync(OfflinePlayer player, double amount) { return CompletableFuture.completedFuture(economy.depositPlayer(player, amount)); }
        @Override public CompletableFuture<EconomyResponse> depositPlayerAsync(String playerName, double amount) { return CompletableFuture.completedFuture(economy.depositPlayer(playerName, amount)); }
        @Override public CompletableFuture<EconomyResponse> bankBalanceAsync(String name) { return CompletableFuture.completedFuture(economy.bankBalance(name)); }
        @Override public CompletableFuture<EconomyResponse> bankDepositAsync(String name, double amount) { return CompletableFuture.completedFuture(economy.bankDeposit(name, amount)); }
        @Override public CompletableFuture<EconomyResponse> bankWithdrawAsync(String name, double amount) { return CompletableFuture.completedFuture(economy.bankWithdraw(name, amount)); }
        @Override public CompletableFuture<List<String>> getBanksAsync() { return CompletableFuture.completedFuture(economy.getBanks()); }
        @Override public CompletableFuture<Double> getCurrencyBalanceAsync(OfflinePlayer player, String currency) { return CompletableFuture.completedFuture(economy.getCurrencyBalance(player, currency)); }
        @Override public CompletableFuture<Double> getCurrencyBalanceAsync(String playerName, String currency) { return CompletableFuture.completedFuture(economy.getCurrencyBalance(playerName, currency)); }
        @Override public CompletableFuture<EconomyResponse> withdrawCurrencyPlayerAsync(OfflinePlayer player, String currency, double amount) { return CompletableFuture.completedFuture(economy.withdrawCurrencyPlayer(player, currency, amount)); }
        @Override public CompletableFuture<EconomyResponse> withdrawCurrencyPlayerAsync(String playerName, String currency, double amount) { return CompletableFuture.completedFuture(economy.withdrawCurrencyPlayer(playerName, currency, amount)); }
        @Override public CompletableFuture<EconomyResponse> depositCurrencyPlayerAsync(OfflinePlayer player, String currency, double amount) { return CompletableFuture.completedFuture(economy.depositCurrencyPlayer(player, currency, amount)); }
        @Override public CompletableFuture<EconomyResponse> depositCurrencyPlayerAsync(String playerName, String currency, double amount) { return CompletableFuture.completedFuture(economy.depositCurrencyPlayer(playerName, currency, amount)); }
    }
}
