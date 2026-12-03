package net.milkbowl.vault.util;

import net.milkbowl.vault.economy.MultiCurrencyEconomy;
import net.milkbowl.vault.economy.VaultAsyncEconomy;
import net.milkbowl.vault.economy.VaultFormatAPI;

/**
 * @deprecated Use {@link fr.skynex.vaultx.util.VaultXTestKit} instead.
 */
@Deprecated
public final class VaultXTestKit {

    private VaultXTestKit() {}

    public static MultiCurrencyEconomy createMockEconomy(double defaultStartingBalance) {
        return fr.skynex.vaultx.util.VaultXTestKit.createMockEconomy(defaultStartingBalance);
    }

    public static VaultAsyncEconomy createMockAsyncEconomy(double defaultStartingBalance) {
        return fr.skynex.vaultx.util.VaultXTestKit.createMockAsyncEconomy(defaultStartingBalance);
    }

    public static VaultAsyncEconomy createMockAsyncEconomy(MultiCurrencyEconomy economy) {
        return fr.skynex.vaultx.util.VaultXTestKit.createMockAsyncEconomy(economy);
    }

    public static VaultFormatAPI createMockFormatAPI() {
        return fr.skynex.vaultx.util.VaultXTestKit.createMockFormatAPI();
    }
}
