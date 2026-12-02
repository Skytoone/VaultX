package net.milkbowl.vault.economy;

import net.milkbowl.vault.economy.VaultCorporationAPI.CorpActionResult;
import net.milkbowl.vault.economy.VaultCorporationAPI.CorporationInfo;
import net.milkbowl.vault.redis.LocalFailoverManager;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CorporationsAndVault2Test {

    @TempDir
    Path tempDir;

    private Plugin plugin;
    private LocalFailoverManager failoverManager;
    private ExecutorService executor;
    private Map<UUID, Double> balances;
    private Economy mockEcon;
    private CorporationManager corpManager;

    @BeforeEach
    void setUp() {
        org.bukkit.Server server = mock(org.bukkit.Server.class);
        when(server.getLogger()).thenReturn(Logger.getLogger("CorporationsAndVault2Test"));
        when(server.getOfflinePlayer(any(UUID.class))).thenAnswer(inv -> {
            OfflinePlayer op = mock(OfflinePlayer.class);
            when(op.getUniqueId()).thenReturn(inv.getArgument(0));
            return op;
        });
        try {
            org.bukkit.Bukkit.setServer(server);
        } catch (UnsupportedOperationException ignored) {}

        plugin = mock(Plugin.class);
        YamlConfiguration config = new YamlConfiguration();
        config.set("storage.type", "sqlite");
        config.set("corporations.creation-cost", 500.0);
        config.set("corporations.default-tax-percent", 10.0);
        config.set("corporations.max-members", 10);
        config.set("corporations.payroll-interval-minutes", 60);
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getLogger("CorporationsAndVault2Test"));

        failoverManager = new LocalFailoverManager(plugin);
        executor = Executors.newVirtualThreadPerTaskExecutor();
        balances = new ConcurrentHashMap<>();

        mockEcon = mock(Economy.class);
        when(mockEcon.has(any(OfflinePlayer.class), anyDouble())).thenAnswer(inv -> {
            OfflinePlayer op = inv.getArgument(0);
            double amt = inv.getArgument(1);
            return balances.getOrDefault(op.getUniqueId(), 0.0) >= amt;
        });
        when(mockEcon.getBalance(any(OfflinePlayer.class))).thenAnswer(inv -> {
            OfflinePlayer op = inv.getArgument(0);
            return balances.getOrDefault(op.getUniqueId(), 0.0);
        });
        when(mockEcon.withdrawPlayer(any(OfflinePlayer.class), anyDouble())).thenAnswer(inv -> {
            OfflinePlayer op = inv.getArgument(0);
            double amt = inv.getArgument(1);
            double cur = balances.getOrDefault(op.getUniqueId(), 0.0);
            if (cur < amt) return new EconomyResponse(0, cur, EconomyResponse.ResponseType.FAILURE, "Insufficient");
            double next = cur - amt;
            balances.put(op.getUniqueId(), next);
            return new EconomyResponse(amt, next, EconomyResponse.ResponseType.SUCCESS, "");
        });
        when(mockEcon.depositPlayer(any(OfflinePlayer.class), anyDouble())).thenAnswer(inv -> {
            OfflinePlayer op = inv.getArgument(0);
            double amt = inv.getArgument(1);
            double cur = balances.getOrDefault(op.getUniqueId(), 0.0);
            double next = cur + amt;
            balances.put(op.getUniqueId(), next);
            return new EconomyResponse(amt, next, EconomyResponse.ResponseType.SUCCESS, "");
        });

        corpManager = new CorporationManager(
                null, // skip Bukkit scheduler in unit test
                executor,
                () -> failoverManager,
                () -> mockEcon,
                uuid -> {
                    OfflinePlayer op = mock(OfflinePlayer.class);
                    when(op.getUniqueId()).thenReturn(uuid);
                    when(op.getName()).thenReturn("User_" + uuid.toString().substring(0, 6));
                    return op;
                }
        );
    }

    @AfterEach
    void tearDown() {
        if (corpManager != null) corpManager.close();
        if (failoverManager != null) failoverManager.close();
        if (executor != null) executor.shutdownNow();
    }

    @Test
    void testCorporationLifecycleAndPayroll() {
        UUID ceo = UUID.randomUUID();
        UUID emp = UUID.randomUUID();
        balances.put(ceo, 5000.0);
        balances.put(emp, 0.0);

        CorpActionResult createRes = corpManager.createCorporationAsync(ceo, "SkyCorp", "default").join();
        assertTrue(createRes.success());
        String corpId = createRes.corpId();
        assertNotNull(corpId);

        CorpActionResult hireRes = corpManager.hireEmployeeAsync(corpId, ceo, emp, 1000.0).join();
        assertTrue(hireRes.success());

        CorpActionResult depRes = corpManager.depositTreasuryAsync(corpId, ceo, 2000.0).join();
        assertTrue(depRes.success());

        int paid = corpManager.processPayrollsAsync().join();
        assertEquals(1, paid);
        assertEquals(950.0, balances.get(emp), 0.01); // 1000 - 5% default payroll tax
    }

    @Test
    void testVaultUnlockedAdapterBigDecimalDelegation() {
        OptimizedEconomy opt = mock(OptimizedEconomy.class);
        when(opt.isEnabled()).thenReturn(true);
        when(opt.getName()).thenReturn("VaultX");
        when(opt.hasBankSupport()).thenReturn(true);
        when(opt.getSupportedCurrencies()).thenReturn(List.of("default", "gems"));
        when(opt.getCurrencyBalance(any(OfflinePlayer.class), eq("gems"))).thenReturn(42.5);
        when(opt.depositCurrencyPlayer(any(OfflinePlayer.class), eq("gems"), eq(10.25)))
                .thenReturn(new EconomyResponse(10.25, 52.75, EconomyResponse.ResponseType.SUCCESS, ""));

        VaultUnlockedEconomyAdapter adapter = new VaultUnlockedEconomyAdapter(opt);
        assertTrue(adapter.isEnabled());
        assertTrue(adapter.hasMultiCurrencySupport());
        assertEquals(0, BigDecimal.valueOf(42.5).compareTo(adapter.getBalance("TestPlugin", UUID.randomUUID(), "world", "gems")));

        net.milkbowl.vault2.economy.EconomyResponse v2Res =
                adapter.deposit("TestPlugin", UUID.randomUUID(), "world", "gems", BigDecimal.valueOf(10.25));
        assertTrue(v2Res.transactionSuccess());
        assertEquals(0, BigDecimal.valueOf(52.75).compareTo(v2Res.balance));
    }
}
