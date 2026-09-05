package net.milkbowl.vault.security;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.io.File;
import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

class TransactionFirewallTest {

    @TempDir
    Path tempDir;

    private Plugin plugin;
    private TransactionFirewall firewall;
    private OfflinePlayer player;
    private final UUID playerUuid = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        org.bukkit.Server server = Mockito.mock(org.bukkit.Server.class);
        org.bukkit.scheduler.BukkitScheduler scheduler = Mockito.mock(org.bukkit.scheduler.BukkitScheduler.class);
        when(server.getScheduler()).thenReturn(scheduler);
        when(server.getLogger()).thenReturn(Logger.getLogger("VaultXTest"));
        try {
            Bukkit.setServer(server);
        } catch (UnsupportedOperationException ignored) {}

        plugin = Mockito.mock(Plugin.class);
        when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getLogger("VaultXTest"));

        YamlConfiguration config = new YamlConfiguration();
        config.set("security.firewall.enabled", true);
        config.set("security.firewall.max-single-transaction", 1000.0);
        config.set("security.firewall.auto-freeze", false);
        config.set("security.firewall.spike-detection.enabled", false);
        config.set("security.firewall.inflation-alert.enabled", false);

        when(plugin.getConfig()).thenReturn(config);

        firewall = new TransactionFirewall(plugin);

        player = Mockito.mock(OfflinePlayer.class);
        when(player.getUniqueId()).thenReturn(playerUuid);
        when(player.isOp()).thenReturn(false);
    }

    @Test
    void testCheckTransactionAllowsNormalAmount() {
        boolean allowed = firewall.checkTransaction(player, 500.0, "DEPOSIT", 1000.0);
        assertTrue(allowed, "Transaction within limits should be allowed");
    }

    @Test
    void testCheckTransactionBlocksExceedingMaxSingleTransaction() {
        boolean allowed = firewall.checkTransaction(player, 5000.0, "DEPOSIT", 1000.0);
        assertFalse(allowed, "Transaction exceeding max-single-transaction should be blocked");
    }

    @Test
    void testLocalFrozenPlayersSet() {
        firewall.getLocalFrozenPlayers();
        assertFalse(firewall.isFrozen(player));
    }
}
