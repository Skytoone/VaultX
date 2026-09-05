package net.milkbowl.vault.economy;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.when;

class CurrencyExchangeAPITest {

    @TempDir
    Path tempDir;

    private Plugin plugin;
    private ExchangeRateManager rateManager;

    @BeforeEach
    void setUp() {
        plugin = Mockito.mock(Plugin.class);
        when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getLogger("VaultXTest"));

        YamlConfiguration config = new YamlConfiguration();
        config.set("currency-exchange.dynamic-rates.enabled", false);
        config.set("currency-exchange.rates.gems", 2.0);
        config.set("currency-exchange.rates.tokens", 0.5);

        when(plugin.getConfig()).thenReturn(config);

        rateManager = new ExchangeRateManager(plugin);
    }

    @Test
    void testGetDefaultRateReturnsOne() {
        assertEquals(1.0, rateManager.getRate("default"), 0.0001);
    }

    @Test
    void testGetExchangeRateBetweenCurrencies() {
        // gems (2.0) vs default (1.0) -> 2.0 / 1.0 = 2.0
        double rate = rateManager.getExchangeRate("gems", "default");
        assertEquals(2.0, rate, 0.0001);

        // gems (2.0) vs tokens (0.5) -> 2.0 / 0.5 = 4.0
        double crossRate = rateManager.getExchangeRate("gems", "tokens");
        assertEquals(4.0, crossRate, 0.0001);
    }

    @Test
    void testConvertAmountCalculation() {
        // 10 gems -> default (rate 2.0) = 20.0
        double converted = rateManager.convert("gems", "default", 10.0);
        assertEquals(20.0, converted, 0.0001);

        // 10 gems -> tokens (rate 4.0) = 40.0
        double convertedTokens = rateManager.convert("gems", "tokens", 10.0);
        assertEquals(40.0, convertedTokens, 0.0001);
    }

    @Test
    void testUpdateRateFromNetwork() {
        rateManager.updateRateFromNetwork("crypto", 100.0);
        assertEquals(100.0, rateManager.getRate("crypto"), 0.0001);
        assertEquals(100.0, rateManager.convert("crypto", "default", 1.0), 0.0001);
    }
}
