package net.milkbowl.vault.economy;

import net.milkbowl.vault.economy.VaultRollbackAPI.CurrencyAdjustment;
import net.milkbowl.vault.economy.VaultRollbackAPI.RollbackResult;
import net.milkbowl.vault.economy.VaultRollbackAPI.TraceNode;
import net.milkbowl.vault.economy.VaultRollbackAPI.TraceResult;
import net.milkbowl.vault.economy.service.AntiDupeRollbackService;
import net.milkbowl.vault.redis.LocalFailoverManager;
import net.milkbowl.vault.security.TransactionFirewall;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class AntiDupeRollbackTest {

    @TempDir
    Path tempDir;

    private Plugin plugin;
    private LocalFailoverManager failoverManager;
    private ExecutorService executor;
    private Map<UUID, Double> balances;
    private Economy mockEcon;
    private TransactionFirewall mockFirewall;
    private Set<UUID> frozenSet;
    private AntiDupeRollbackService service;

    @BeforeEach
    void setUp() {
        plugin = mock(Plugin.class);
        YamlConfiguration config = new YamlConfiguration();
        config.set("storage.type", "sqlite");
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getLogger("AntiDupeRollbackTest"));

        failoverManager = new LocalFailoverManager(plugin);
        executor = Executors.newVirtualThreadPerTaskExecutor();
        balances = new ConcurrentHashMap<>();
        frozenSet = ConcurrentHashMap.newKeySet();

        mockEcon = mock(Economy.class);
        when(mockEcon.getBalance(any(OfflinePlayer.class))).thenAnswer(inv -> {
            OfflinePlayer op = inv.getArgument(0);
            return balances.getOrDefault(op.getUniqueId(), 0.0);
        });
        when(mockEcon.withdrawPlayer(any(OfflinePlayer.class), anyDouble())).thenAnswer(inv -> {
            OfflinePlayer op = inv.getArgument(0);
            double amt = inv.getArgument(1);
            double cur = balances.getOrDefault(op.getUniqueId(), 0.0);
            double next = Math.max(0.0, cur - amt);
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

        mockFirewall = mock(TransactionFirewall.class);
        when(mockFirewall.isFrozen(any(OfflinePlayer.class))).thenAnswer(inv -> {
            OfflinePlayer op = inv.getArgument(0);
            return frozenSet.contains(op.getUniqueId());
        });
        doAnswer(inv -> {
            OfflinePlayer op = inv.getArgument(0);
            frozenSet.add(op.getUniqueId());
            return null;
        }).when(mockFirewall).freezePlayer(any(OfflinePlayer.class), anyString());

        service = new AntiDupeRollbackService(
                () -> failoverManager,
                () -> mockEcon,
                () -> mockFirewall,
                uuid -> {
                    OfflinePlayer op = mock(OfflinePlayer.class);
                    when(op.getUniqueId()).thenReturn(uuid);
                    when(op.getName()).thenReturn("Player_" + uuid.toString().substring(0, 6));
                    return op;
                },
                executor
        );
    }

    @AfterEach
    void tearDown() {
        if (failoverManager != null) {
            failoverManager.close();
        }
        if (executor != null) {
            executor.shutdownNow();
        }
    }

    @Test
    void testDurationParser() {
        assertEquals(30_000L, AntiDupeRollbackService.parseDurationMillis("30s"));
        assertEquals(900_000L, AntiDupeRollbackService.parseDurationMillis("15m"));
        assertEquals(7_200_000L, AntiDupeRollbackService.parseDurationMillis("2h"));
        assertEquals(86_400_000L, AntiDupeRollbackService.parseDurationMillis("1d"));
        assertEquals(5_400_000L, AntiDupeRollbackService.parseDurationMillis("1h30m"));
        assertEquals(604_800_000L, AntiDupeRollbackService.parseDurationMillis("1w"));

        assertEquals(-1L, AntiDupeRollbackService.parseDurationMillis(""));
        assertEquals(-1L, AntiDupeRollbackService.parseDurationMillis("abc"));
        assertEquals(-1L, AntiDupeRollbackService.parseDurationMillis("-5m"));
        assertEquals(-1L, AntiDupeRollbackService.parseDurationMillis("0h"));
        assertEquals(-1L, AntiDupeRollbackService.parseDurationMillis("10x"));
    }

    @Test
    void testMultiHopTraceWithCycleAndFreeze() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        UUID d = UUID.randomUUID();

        // A -> B (5000), B -> C (3000), C -> A (1000 cycle!), B -> D (1500)
        failoverManager.savePlayerTransfer(a, b, "default", 5000.0, "PAY");
        failoverManager.savePlayerTransfer(b, c, "default", 3000.0, "CHECK");
        failoverManager.savePlayerTransfer(c, a, "default", 1000.0, "PAY");
        failoverManager.savePlayerTransfer(b, d, "default", 1500.0, "PAY");

        TraceResult res = service.traceMoneyFlowAsync(a, 3_600_000L, 4, true).join();
        assertNotNull(res);
        assertEquals(3, res.taintedNodes().size()); // B, C, D (origin A excluded)
        assertEquals(4, res.edges().size());
        assertEquals(9500.0, res.totalTaintedVolume(), 0.01);
        assertEquals(3, res.frozenCount());

        Map<UUID, Integer> depths = new HashMap<>();
        for (TraceNode node : res.taintedNodes()) {
            depths.put(node.playerUuid(), node.depth());
        }
        assertEquals(1, depths.get(b));
        assertEquals(2, depths.get(c));
        assertEquals(2, depths.get(d));
        assertTrue(frozenSet.containsAll(List.of(b, c, d)));
        assertFalse(frozenSet.contains(a));
    }

    @Test
    void testRollbackDryRunDoesNotMutateBalances() throws Exception {
        UUID suspect = UUID.randomUUID();
        balances.put(suspect, 10000.0);

        // Suspect duped 8000 (DEPOSIT) and spent 500 (WITHDRAW) -> net delta to revert = -7500
        failoverManager.savePlayerTransaction(suspect, "DEPOSIT", "default", 8000.0, "ShopPlugin");
        failoverManager.savePlayerTransaction(suspect, "WITHDRAW", "default", 500.0, "ShopPlugin");
        failoverManager.savePlayerTransaction(suspect, "CLAIMED_CHECK", "default", 2000.0, "OtherPlayer"); // ignored
        // Flush async batch writer by waiting briefly
        Thread.sleep(300);

        RollbackResult preview = service.rollbackPlayerAsync(suspect, 3_600_000L, null, true, false, "Admin").join();
        assertTrue(preview.dryRun());
        assertEquals(1, preview.adjustments().size());
        CurrencyAdjustment adj = preview.adjustments().get(0);
        assertEquals(-7500.0, adj.delta(), 0.01);
        assertEquals(2500.0, adj.projectedBalance(), 0.01);
        // Balance must remain untouched during dry-run
        assertEquals(10000.0, balances.get(suspect), 0.01);
    }

    @Test
    void testRollbackLiveWithChainClawbackAndZeroClamp() throws Exception {
        UUID suspect = UUID.randomUUID();
        UUID accomplice = UUID.randomUUID();
        balances.put(suspect, 5000.0);
        balances.put(accomplice, 2000.0);

        // Suspect received 6000 duped, transferred 3000 to accomplice (accomplice only has 2000 left -> clamped to 0)
        failoverManager.savePlayerTransaction(suspect, "DEPOSIT", "default", 6000.0, "DupeExploit");
        failoverManager.savePlayerTransfer(suspect, accomplice, "default", 3000.0, "PAY");
        Thread.sleep(300);

        RollbackResult result = service.rollbackPlayerAsync(suspect, 3_600_000L, "default", false, true, "Admin").join();
        assertFalse(result.dryRun());
        assertTrue(result.includeChain());
        assertEquals(2, result.playersAffected());
        assertEquals(0.0, balances.get(suspect), 0.01);     // 5000 - 6000 clamped to 0
        assertEquals(0.0, balances.get(accomplice), 0.01);  // 2000 - 3000 clamped to 0
    }
}
