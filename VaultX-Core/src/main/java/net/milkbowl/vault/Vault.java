package net.milkbowl.vault;

import java.util.Collection;
import java.util.UUID;
import java.io.File;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.ChatColor;

import net.milkbowl.vault.bootstrap.ServiceRegistry;
import net.milkbowl.vault.bootstrap.PluginBootstrap;
import net.milkbowl.vault.chat.Chat;
import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.MultiCurrencyEconomy;
import net.milkbowl.vault.economy.OptimizedEconomy;
import net.milkbowl.vault.permission.Permission;
import net.milkbowl.vault.permission.Permission_SuperPerms;

import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.ServiceRegisterEvent;

import org.bstats.bukkit.Metrics;
import org.bstats.charts.SimplePie;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.ServicesManager;
import org.bukkit.plugin.java.JavaPlugin;

public class Vault extends JavaPlugin {

    private static Vault instance;
    private static YamlConfiguration messages;
    private static YamlConfiguration fallbackMessages;
    private static YamlConfiguration gui;
    private Permission perms;
    private ServicesManager sm;
    private static final ServiceRegistry serviceRegistry = new ServiceRegistry();
    private PluginBootstrap bootstrap;

    public static boolean isModuleEnabled(String moduleName) {
        if (moduleName == null || instance == null || instance.getConfig() == null) {
            return true;
        }
        String key = moduleName.toLowerCase(java.util.Locale.ROOT);
        org.bukkit.configuration.file.FileConfiguration cfg = instance.getConfig();
        if (cfg.contains("features." + key + ".enabled")) {
            return cfg.getBoolean("features." + key + ".enabled", true);
        }
        if (cfg.isBoolean("features." + key)) {
            return cfg.getBoolean("features." + key, true);
        }
        return cfg.getBoolean("modules." + key, true);
    }

    public static ServiceRegistry getServiceRegistry() {
        return serviceRegistry;
    }

    public static net.milkbowl.vault.economy.BankBackupManager getBankBackupManager() {
        return serviceRegistry.getBankBackupManager();
    }

    public static net.milkbowl.vault.discord.DiscordManager getDiscordManager() {
        return serviceRegistry.getDiscordManager();
    }

    public static net.milkbowl.vault.integration.TownyLandsFactionsHook getTownyLandsFactionsHook() {
        return serviceRegistry.getTownyLandsFactionsHook();
    }

    public static net.milkbowl.vault.economy.BlackMarketManager getBlackMarketManager() {
        return serviceRegistry.getBlackMarketManager();
    }

    public static net.milkbowl.vault.economy.DynamicPricingManager getDynamicPricingManager() {
        return serviceRegistry.getDynamicPricingManager();
    }

    public static net.milkbowl.vault.economy.SubscriptionManager getSubscriptionManager() {
        return serviceRegistry.getSubscriptionManager();
    }

    public static net.milkbowl.vault.economy.PaydayManager getPaydayManager() {
        return serviceRegistry.getPaydayManager();
    }

    public static net.milkbowl.vault.security.TransactionFirewall getFirewall() {
        return serviceRegistry.getFirewall();
    }

    public static net.milkbowl.vault.redis.LocalFailoverManager getFailoverManager() {
        return serviceRegistry.getFailoverManager();
    }

    public static net.milkbowl.vault.redis.EscrowManager getEscrowManager() {
        return serviceRegistry.getEscrowManager();
    }

    public static net.milkbowl.vault.economy.CurrencyExchangeAPI getCurrencyExchangeAPI() {
        return serviceRegistry.getCurrencyExchangeAPI();
    }

    public static net.milkbowl.vault.economy.ExchangeRateManager getExchangeRateManager() {
        return serviceRegistry.getExchangeRateManager();
    }

    public static net.milkbowl.vault.economy.CentralBankManager getCentralBankManager() {
        return serviceRegistry.getCentralBankManager();
    }

    public static net.milkbowl.vault.economy.MailboxManager getMailboxManager() {
        return serviceRegistry.getMailboxManager();
    }

    public static net.milkbowl.vault.util.VaultXGUI getVaultXGUI() {
        return serviceRegistry.getVaultXGUI();
    }

    public static net.milkbowl.vault.economy.StockExchangeManager getStockExchangeManager() {
        return serviceRegistry.getStockExchangeManager();
    }

    public static net.milkbowl.vault.economy.LoanManager getLoanManager() {
        return serviceRegistry.getLoanManager();
    }

    public static net.milkbowl.vault.economy.PaySettingsManager getPaySettingsManager() {
        return serviceRegistry.getPaySettingsManager();
    }

    public static java.util.List<OptimizedEconomy> getWrappedEconomies() {
        return serviceRegistry.getWrappedEconomies();
    }

    public static net.milkbowl.vault.economy.VaultLeaderboardAPI getLeaderboardAPI() {
        return serviceRegistry.getLeaderboardService();
    }

    public static net.milkbowl.vault.economy.VaultBatchTransactionAPI getBatchTransactionAPI() {
        return serviceRegistry.getBatchTransactionService();
    }

    public static OptimizedEconomy getPrimaryEconomy() {
        try {
            if (Bukkit.getServer() != null && Bukkit.getServicesManager() != null) {
                RegisteredServiceProvider<Economy> rsp = Bukkit.getServicesManager().getRegistration(Economy.class);
                if (rsp != null && rsp.getProvider() instanceof OptimizedEconomy opt) {
                    return opt;
                }
            }
        } catch (Throwable ignored) {
        }
        java.util.List<OptimizedEconomy> economies = serviceRegistry.getWrappedEconomies();
        if (economies == null || economies.isEmpty()) {
            return null;
        }
        synchronized (economies) {
            for (int i = economies.size() - 1; i >= 0; i--) {
                OptimizedEconomy econ = economies.get(i);
                if (econ != null && econ.getDelegate() != null) {
                    return econ;
                }
            }
            return economies.get(0);
        }
    }

    public static net.milkbowl.vault.economy.VaultFormatAPI getFormatAPI() {
        OptimizedEconomy primary = getPrimaryEconomy();
        return primary != null ? primary.getCurrencyService() : null;
    }

    public static net.milkbowl.vault.economy.VaultMailboxAPI getMailboxAPI() {
        OptimizedEconomy primary = getPrimaryEconomy();
        return primary != null ? primary.getMailboxService() : null;
    }

    public static net.milkbowl.vault.economy.VaultEscrowAPI getEscrowAPI() {
        return serviceRegistry.getEscrowManager();
    }

    public static net.milkbowl.vault.economy.VaultFirewallAPI getFirewallAPI() {
        return serviceRegistry.getFirewall();
    }

    public static net.milkbowl.vault.economy.VaultBlackMarketAPI getBlackMarketAPI() {
        return serviceRegistry.getBlackMarketManager();
    }

    public static net.milkbowl.vault.economy.VaultStockAPI getStockAPI() {
        return serviceRegistry.getStockExchangeManager();
    }

    public static net.milkbowl.vault.economy.VaultBoosterAPI getBoosterAPI() {
        OptimizedEconomy primary = getPrimaryEconomy();
        return primary != null ? primary.getBoosterService() : null;
    }

    public static net.milkbowl.vault.economy.VaultAnalyticsAPI getAnalyticsAPI() {
        return serviceRegistry.getAnalyticsService();
    }

    public static net.milkbowl.vault.economy.VaultCurrencyRegistry getCurrencyRegistry() {
        OptimizedEconomy primary = getPrimaryEconomy();
        return primary != null ? primary.getCurrencyService() : null;
    }

    public static net.milkbowl.vault.economy.VaultSnapshotAPI getSnapshotAPI() {
        return serviceRegistry.getAdvancedBankingService();
    }

    public static net.milkbowl.vault.economy.VaultAuditAPI getAuditAPI() {
        return serviceRegistry.getAuditService();
    }

    public static net.milkbowl.vault.economy.VaultRollbackAPI getRollbackAPI() {
        return serviceRegistry.getRollbackService();
    }

    public static net.milkbowl.vault.economy.VaultCorporationAPI getCorporationAPI() {
        return serviceRegistry.getCorporationManager();
    }

    public static net.milkbowl.vault.economy.CryptoManager getCryptoManager() {
        return serviceRegistry.getCryptoManager();
    }

    public static net.milkbowl.vault.economy.AuctionManager getAuctionManager() {
        return serviceRegistry.getAuctionManager();
    }

    public static net.milkbowl.vault.economy.StakingManager getStakingManager() {
        return serviceRegistry.getStakingManager();
    }

    public static net.milkbowl.vault.economy.CreditManager getCreditManager() {
        return serviceRegistry.getCreditManager();
    }

    public static net.milkbowl.vault.economy.VaultMultiSigAPI getMultiSigAPI() {
        return serviceRegistry.getAdvancedBankingService();
    }

    public static net.milkbowl.vault.economy.VaultAMMExchangeAPI getAMMExchangeAPI() {
        return serviceRegistry.getAdvancedBankingService();
    }

    public static net.milkbowl.vault.economy.VaultSmartContractAPI getSmartContractAPI() {
        return serviceRegistry.getAdvancedBankingService();
    }

    public static net.milkbowl.vault.economy.VaultStandingOrderAPI getStandingOrderAPI() {
        return serviceRegistry.getAdvancedBankingService();
    }

    public static net.milkbowl.vault.economy.VaultCashbackLoyaltyAPI getCashbackLoyaltyAPI() {
        return serviceRegistry.getAdvancedBankingService();
    }

    @Override
    public void onDisable() {
        org.bukkit.event.HandlerList.unregisterAll(this);
        serviceRegistry.shutdownAll(this);
        dynamicTaxCache.clear();
        messages = null;
        fallbackMessages = null;
        gui = null;
        instance = null;
    }

    @Override
    public void onEnable() {
        instance = this;
        bootstrap = new PluginBootstrap(this);
        bootstrap.initializeConfig();

        loadMessagesConfig();
        loadGuiConfig();
        sm = getServer().getServicesManager();

        bootstrap.checkUpdates();

        // Initialize Failover Manager & module-gated managers
        serviceRegistry.setFailoverManager(new net.milkbowl.vault.redis.LocalFailoverManager(this));
        if (isModuleEnabled("escrow")) {
            serviceRegistry.setEscrowManager(new net.milkbowl.vault.redis.EscrowManager(this));
        }
        if (isModuleEnabled("exchange")) {
            serviceRegistry.setExchangeRateManager(new net.milkbowl.vault.economy.ExchangeRateManager(this));
        }
        if (isModuleEnabled("banks")) {
            serviceRegistry.setCentralBankManager(
                    new net.milkbowl.vault.economy.CentralBankManager(this, serviceRegistry.getExchangeRateManager()));
        }
        if (isModuleEnabled("mailbox")) {
            serviceRegistry.setMailboxManager(new net.milkbowl.vault.economy.MailboxManager(this));
        }
        if (isModuleEnabled("gui")) {
            serviceRegistry.setVaultXGUI(new net.milkbowl.vault.util.VaultXGUI(this));
        }
        if (isModuleEnabled("stocks") && getConfig().getBoolean("stocks.enabled", true)) {
            serviceRegistry.setStockExchangeManager(new net.milkbowl.vault.economy.StockExchangeManager(this));
        }
        if (isModuleEnabled("loans") && getConfig().getBoolean("loans.enabled", true)) {
            serviceRegistry.setLoanManager(new net.milkbowl.vault.economy.LoanManager(this));
        }
        if (isModuleEnabled("subscriptions")) {
            serviceRegistry.setSubscriptionManager(new net.milkbowl.vault.economy.SubscriptionManager(this));
        }
        if (isModuleEnabled("dynamic-pricing") && getConfig().getBoolean("dynamic-pricing.enabled", true)) {
            serviceRegistry.setDynamicPricingManager(new net.milkbowl.vault.economy.DynamicPricingManager(this));
        }
        if (isModuleEnabled("discord") && getConfig().getBoolean("discord.enabled", true)) {
            serviceRegistry.setDiscordManager(new net.milkbowl.vault.discord.DiscordManager(this));
        }
        if (isModuleEnabled("towny-hooks") && getConfig().getBoolean("towns-lands-factions.enabled", true)) {
            serviceRegistry.setTownyLandsFactionsHook(new net.milkbowl.vault.integration.TownyLandsFactionsHook(this));
        }
        if (isModuleEnabled("blackmarket") && getConfig().getBoolean("blackmarket.enabled", true)) {
            serviceRegistry.setBlackMarketManager(new net.milkbowl.vault.economy.BlackMarketManager(this));
        }

        // Initialize shared singleton managers (never duplicated per wrapped economy)
        if (isModuleEnabled("crypto") && getConfig().getBoolean("crypto.enabled", true)) {
            serviceRegistry.setCryptoManager(new net.milkbowl.vault.economy.CryptoManager(this));
        }
        if (isModuleEnabled("auctions") && getConfig().getBoolean("auctions.enabled", true)) {
            serviceRegistry.setAuctionManager(new net.milkbowl.vault.economy.AuctionManager(this));
        }
        if (isModuleEnabled("staking")) {
            serviceRegistry.setStakingManager(new net.milkbowl.vault.economy.StakingManager(this));
        }
        if (isModuleEnabled("credit")) {
            serviceRegistry.setCreditManager(new net.milkbowl.vault.economy.CreditManager(this));
        }
        if (isModuleEnabled("enterprise")) {
            serviceRegistry.setAdvancedBankingService(
                    new net.milkbowl.vault.economy.service.AdvancedBankingService(this, serviceRegistry.getSharedAsyncExecutor()));
        }
        if (isModuleEnabled("invoices")) {
            serviceRegistry.setInvoiceManager(new net.milkbowl.vault.economy.InvoiceManager(this));
        }
        if (isModuleEnabled("lottery")) {
            serviceRegistry.setLotteryManager(new net.milkbowl.vault.economy.LotteryManager(this));
        }
        if (isModuleEnabled("orderbook")) {
            serviceRegistry.setCurrencyOrderBookManager(new net.milkbowl.vault.economy.CurrencyOrderBookManager(this));
        }
        if (isModuleEnabled("gifts")) {
            var giftManager = new net.milkbowl.vault.economy.GiftManager(this);
            serviceRegistry.setGiftManager(giftManager);
            getServer().getPluginManager().registerEvents(giftManager, this);
        }
        serviceRegistry.setPaySettingsManager(new net.milkbowl.vault.economy.PaySettingsManager(this));
        getServer().getPluginManager().registerEvents(
                new net.milkbowl.vault.listener.LoginSummaryListener(this, serviceRegistry), this);

        // Schedule Hourly Analytics Aggregation Task
        net.milkbowl.vault.util.FoliaScheduler.runTimerAsync(this, () -> {
            if (isModuleEnabled("analytics") && serviceRegistry.getFailoverManager() != null) {
                serviceRegistry.getFailoverManager().runAnalyticsAggregation();
            }
        }, 1200L, 72000L);

        // Register Backup Perms (SuperPerms)
        this.perms = new Permission_SuperPerms(this);
        sm.register(Permission.class, perms, this, ServicePriority.Lowest);

        // Set Command Executors
        if (getCommand("vault-info") != null)
            getCommand("vault-info").setExecutor(this);
        if (getCommand("vault-convert") != null)
            getCommand("vault-convert").setExecutor(this);
        if (getCommand("vaultx") != null) {
            net.milkbowl.vault.command.VaultXCommand vxCmd = new net.milkbowl.vault.command.VaultXCommand(this);
            getCommand("vaultx").setExecutor(vxCmd);
            getCommand("vaultx").setTabCompleter(vxCmd);
            net.milkbowl.vault.command.CommandRegistrationManager.registerCommands(this, vxCmd, vxCmd);
        }

        // Metrics
        if (getConfig().getBoolean("metrics.enabled", true)) {
            int pluginId = 31404;
            Metrics metrics = new Metrics(this, pluginId);
            findCustomData(metrics);
        }

        // Initialize Sync Provider (Redis or PostgreSQL)
        bootstrap.initializeStorageProvider();

        // Initialize UUID Cache
        boolean uuidCacheEnabled = getConfig().getBoolean("advanced.global-uuid-cache", true);
        net.milkbowl.vault.util.UUIDCache.init(this, uuidCacheEnabled);

        // Initialize Bank Backup Manager
        if (isModuleEnabled("banks")) {
            boolean backupEnabled = getConfig().getBoolean("banks.backup.enabled", true);
            int backupInterval = getConfig().getInt("banks.backup.interval-minutes", 30);
            serviceRegistry.setBankBackupManager(
                    new net.milkbowl.vault.economy.BankBackupManager(this, backupEnabled, backupInterval));
        }

        // Inject Modern Economy Interceptor Engine
        registerEconomyInterceptor();

        // Initialize Transaction Firewall
        serviceRegistry.setFirewall(new net.milkbowl.vault.security.TransactionFirewall(this));

        // Initialize Paydays
        if (isModuleEnabled("paydays") && getConfig().getBoolean("paydays.enabled", true)) {
            serviceRegistry.setPaydayManager(new net.milkbowl.vault.economy.PaydayManager(this));
        }

        // Register Physical Economy ATM & Check Listener
        if (isModuleEnabled("checks") || isModuleEnabled("gui")) {
            getServer().getPluginManager().registerEvents(new net.milkbowl.vault.listener.PhysicalEconomyListener(this),
                    this);
        }

        // Register Modern VaultX APIs in Bukkit ServicesManager (after economy interceptor & firewall are initialized)
        bootstrap.registerServices(serviceRegistry);
        if (serviceRegistry.getLotteryManager() != null && getPrimaryEconomy() != null) {
            serviceRegistry.getLotteryManager().startScheduler(getPrimaryEconomy());
        }
        if (serviceRegistry.getEscrowManager() != null) {
            getServer().getServicesManager().register(net.milkbowl.vault.economy.VaultEscrowAPI.class,
                    serviceRegistry.getEscrowManager(), this, org.bukkit.plugin.ServicePriority.Highest);
        }
        if (serviceRegistry.getFirewall() != null) {
            getServer().getServicesManager().register(net.milkbowl.vault.economy.VaultFirewallAPI.class,
                    serviceRegistry.getFirewall(), this, org.bukkit.plugin.ServicePriority.Highest);
        }
        if (serviceRegistry.getBlackMarketManager() != null) {
            getServer().getServicesManager().register(net.milkbowl.vault.economy.VaultBlackMarketAPI.class,
                    serviceRegistry.getBlackMarketManager(), this, org.bukkit.plugin.ServicePriority.Highest);
        }
        if (serviceRegistry.getStockExchangeManager() != null) {
            getServer().getServicesManager().register(net.milkbowl.vault.economy.VaultStockAPI.class,
                    serviceRegistry.getStockExchangeManager(), this, org.bukkit.plugin.ServicePriority.Highest);
        }

        // Register Integrations (PlaceholderAPI & Skript)
        bootstrap.initializeIntegrations();

        Bukkit.getConsoleSender().sendMessage("§6───────────────────────────────────────────────────────────────────");
        Bukkit.getConsoleSender().sendMessage("§e⚡ If you have any suggestions or encounter any bugs");
        Bukkit.getConsoleSender().sendMessage("§e   related to this plugin, please join this Discord server:");
        Bukkit.getConsoleSender().sendMessage("§8   » §bhttps://discord.gg/3QzcDHC6 §8«");
        Bukkit.getConsoleSender().sendMessage("§7   Thank you for using this plugin — §6§lSkyNex§a. ");
        Bukkit.getConsoleSender().sendMessage("§6   ⭐ §eDon't forget to rate this plugin §6⭐ ");
        Bukkit.getConsoleSender().sendMessage("§6───────────────────────────────────────────────────────────────────");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String commandLabel, String[] args) {
        if (!sender.hasPermission("vault.admin")) {
            sender.sendMessage(
                    getMessage("general.no-permission", "§cYou do not have permission to use that command!"));
            return true;
        }

        if (command.getName().equalsIgnoreCase("vault-info")) {
            infoCommand(sender);
            return true;
        } else if (command.getName().equalsIgnoreCase("vault-convert")) {
            convertCommand(sender, args);
            return true;
        }

        return false;
    }

    private void convertCommand(CommandSender sender, String[] args) {
        net.milkbowl.vault.command.EconomyConverter.convertCommand(this, sender, args);
    }

    private void infoCommand(CommandSender sender) {
        String registeredEcons = getServiceList(Economy.class);
        String registeredPerms = getServiceList(Permission.class);
        String registeredChats = getServiceList(Chat.class);

        RegisteredServiceProvider<Economy> rsp = getServer().getServicesManager().getRegistration(Economy.class);
        Economy econ = rsp != null ? rsp.getProvider() : null;

        RegisteredServiceProvider<Permission> rspp = getServer().getServicesManager().getRegistration(Permission.class);
        Permission perm = rspp != null ? rspp.getProvider() : null;

        RegisteredServiceProvider<Chat> rspc = getServer().getServicesManager().getRegistration(Chat.class);
        Chat chat = rspc != null ? rspc.getProvider() : null;

        sender.sendMessage(getMessage("admin-core.info.header", "§b§l=== Vault Modern X Information ==="));
        sender.sendMessage(getMessage("admin-core.info.economy", "§fEconomy Provider: §e%provider% §7[%list%]")
                .replace("%provider%", econ == null ? "None" : econ.getName())
                .replace("%list%", registeredEcons));
        sender.sendMessage(getMessage("admin-core.info.permission", "§fPermission Provider: §e%provider% §7[%list%]")
                .replace("%provider%", perm == null ? "None" : perm.getName())
                .replace("%list%", registeredPerms));
        sender.sendMessage(getMessage("admin-core.info.chat", "§fChat Provider: §e%provider% §7[%list%]")
                .replace("%provider%", chat == null ? "None" : chat.getName())
                .replace("%list%", registeredChats));
        sender.sendMessage(getMessage("admin-core.info.footer", "§b§l==============================="));
    }

    private <T> String getServiceList(Class<T> serviceClass) {
        Collection<RegisteredServiceProvider<T>> registrations = getServer().getServicesManager()
                .getRegistrations(serviceClass);
        if (registrations.isEmpty())
            return "None";
        StringBuilder sb = new StringBuilder();
        for (RegisteredServiceProvider<T> reg : registrations) {
            if (sb.length() > 0)
                sb.append(", ");
            // Use actual provider's reported name via reflection fallback if standard
            // name() missing
            try {
                java.lang.reflect.Method getName = reg.getProvider().getClass().getMethod("getName");
                sb.append(getName.invoke(reg.getProvider()));
            } catch (Exception e) {
                sb.append(reg.getProvider().getClass().getSimpleName());
            }
        }
        return sb.toString();
    }

    private void findCustomData(Metrics metrics) {
        metrics.addCustomChart(new SimplePie("economy", () -> {
            RegisteredServiceProvider<Economy> rsp = Bukkit.getServer().getServicesManager()
                    .getRegistration(Economy.class);
            return rsp != null ? rsp.getProvider().getName() : "No Economy";
        }));

        metrics.addCustomChart(new SimplePie("permission", () -> {
            RegisteredServiceProvider<Permission> rsp = Bukkit.getServer().getServicesManager()
                    .getRegistration(Permission.class);
            return rsp != null ? rsp.getProvider().getName() : "No Permission";
        }));

        metrics.addCustomChart(new SimplePie("chat", () -> {
            RegisteredServiceProvider<Chat> rsp = Bukkit.getServer().getServicesManager().getRegistration(Chat.class);
            return rsp != null ? rsp.getProvider().getName() : "No Chat";
        }));
    }

    private void registerEconomyInterceptor() {
        // 1. Wrap any economy plugin already loaded at startup
        wrapExistingEconomies();

        // 2. Dynamically intercept future economy providers and clean cache on
        // disconnect
        getServer().getPluginManager().registerEvents(new Listener() {

            @EventHandler
            public void onServiceRegister(ServiceRegisterEvent event) {
                if (event.getProvider().getService().equals(Economy.class)) {
                    Object rawProvider = event.getProvider().getProvider();
                    if (!(rawProvider instanceof OptimizedEconomy)) {
                        wrapAndRegisterEconomy((Economy) rawProvider);
                    }
                }
            }

            @EventHandler
            public void onPlayerQuit(PlayerQuitEvent event) {
                for (OptimizedEconomy econ : serviceRegistry.getWrappedEconomies()) {
                    if (econ != null) {
                        econ.invalidateCache(event.getPlayer());
                    }
                }
                UUID quitUuid = event.getPlayer().getUniqueId();
                if (serviceRegistry.getFirewall() != null) {
                    serviceRegistry.getFirewall().invalidateCache(event.getPlayer());
                }
                if (serviceRegistry.getBlackMarketManager() != null) {
                    serviceRegistry.getBlackMarketManager().cleanupPlayer(quitUuid);
                }
                if (serviceRegistry.getDiscordManager() != null) {
                    serviceRegistry.getDiscordManager().cleanupPlayer(quitUuid);
                }
                if (serviceRegistry.getCryptoManager() != null) {
                    serviceRegistry.getCryptoManager().invalidatePlayer(quitUuid);
                }
                if (serviceRegistry.getCreditManager() != null) {
                    serviceRegistry.getCreditManager().invalidatePlayer(quitUuid);
                }
                if (serviceRegistry.getAdvancedBankingService() != null) {
                    serviceRegistry.getAdvancedBankingService().evictLoyaltyCache(quitUuid);
                }
                if (serviceRegistry.getPaySettingsManager() != null) {
                    serviceRegistry.getPaySettingsManager().cleanupPlayer(quitUuid);
                }
            }

            @EventHandler(priority = org.bukkit.event.EventPriority.MONITOR)
            public void onPlayerPreLogin(org.bukkit.event.player.AsyncPlayerPreLoginEvent event) {
                if (event.getLoginResult() != org.bukkit.event.player.AsyncPlayerPreLoginEvent.Result.ALLOWED) {
                    return;
                }
                final UUID uuid = event.getUniqueId();
                for (OptimizedEconomy econ : serviceRegistry.getWrappedEconomies()) {
                    if (econ != null) {
                        econ.warmCache(uuid);
                    }
                }
                if (serviceRegistry.getCryptoManager() != null) {
                    serviceRegistry.getCryptoManager().warmPlayer(uuid);
                }
            }

            @EventHandler
            public void onPlayerJoin(org.bukkit.event.player.PlayerJoinEvent event) {
                org.bukkit.entity.Player player = event.getPlayer();
                final boolean firstJoin = player != null && !player.hasPlayedBefore();
                for (OptimizedEconomy econ : serviceRegistry.getWrappedEconomies()) {
                    if (econ != null) {
                        econ.onPlayerJoin(player);
                    }
                }
                OptimizedEconomy primary = getPrimaryEconomy();
                if (primary != null) {
                    primary.applyStartingBalancesIfNew(player, firstJoin);
                }
            }

        }, this);

        // 3. Register native SQLite/Redis fallback economy at Lowest priority
        wrapAndRegisterEconomyFallback();
    }

    private void createAndRegisterWrapper(Economy delegate, ServicePriority priority) {
        boolean useCache = getConfig().getBoolean("economy.use-cache", true);
        boolean debugTransactions = getConfig().getBoolean("economy.debug-transactions", false);

        boolean rateLimiterEnabled = getConfig().getBoolean("security.rate-limiter.enabled", true);
        int maxTps = getConfig().getInt("security.rate-limiter.max-transactions-per-second", 20);
        int cooldown = getConfig().getInt("security.rate-limiter.cooldown-seconds", 5);

        boolean nativeBanks = getConfig().getBoolean("banks.native-redis.enabled", true);

        // Shutdown any previous wrapper for this delegate
        serviceRegistry.getWrappedEconomies().removeIf(econ -> {
            if (econ.getDelegate() == delegate) {
                try {
                    econ.shutdown();
                } catch (Exception ignored) {
                }
                return true;
            }
            return false;
        });

        OptimizedEconomy wrapped = new OptimizedEconomy(this, delegate, useCache, debugTransactions, rateLimiterEnabled,
                maxTps, cooldown, nativeBanks);
        serviceRegistry.getWrappedEconomies().add(wrapped);

        sm.register(Economy.class, wrapped, this, priority);
        sm.register(MultiCurrencyEconomy.class, wrapped, this, priority);
        if (wrapped.getAuctionManager() != null)
            sm.register(net.milkbowl.vault.economy.VaultAuctionAPI.class, wrapped.getAuctionManager(), this, priority);
        if (wrapped.getStakingManager() != null)
            sm.register(net.milkbowl.vault.economy.VaultStakingAPI.class, wrapped.getStakingManager(), this, priority);
        if (wrapped.getWealthTaxManager() != null)
            sm.register(net.milkbowl.vault.economy.VaultTaxAPI.class, wrapped.getWealthTaxManager(), this, priority);
        if (wrapped.getCreditManager() != null)
            sm.register(net.milkbowl.vault.economy.VaultCreditAPI.class, wrapped.getCreditManager(), this, priority);

        if (delegate != null && bootstrap != null) {
            bootstrap.registerServices(serviceRegistry);
        }
    }

    private void wrapAndRegisterEconomyFallback() {
        createAndRegisterWrapper(null, ServicePriority.Lowest);
    }

    private void wrapExistingEconomies() {
        Collection<RegisteredServiceProvider<Economy>> registrations = sm.getRegistrations(Economy.class);
        for (RegisteredServiceProvider<Economy> reg : registrations) {
            if (!(reg.getProvider() instanceof OptimizedEconomy)) {
                wrapAndRegisterEconomy(reg.getProvider());
            }
        }
    }

    private void wrapAndRegisterEconomy(Economy original) {
        createAndRegisterWrapper(original, ServicePriority.Highest);
    }

    private void loadMessagesConfig() {
        // Extract bundled language files (en, fr) into plugins/Vault/lang/
        File langDir = new File(getDataFolder(), "lang");
        if (!langDir.exists()) {
            langDir.mkdirs();
        }
        for (String code : new String[]{"en", "fr"}) {
            String resPath = "lang/messages_" + code + ".yml";
            File langFile = new File(getDataFolder(), resPath);
            if (!langFile.exists()) {
                try (java.io.InputStream check = getResource(resPath)) {
                    if (check != null) {
                        saveResource(resPath, false);
                    }
                } catch (Exception ignored) {}
            } else {
                try (java.io.InputStream is = getResource(resPath)) {
                    if (is != null) {
                        net.milkbowl.vault.util.ConfigUpdater.updateConfig(langFile, is);
                    }
                } catch (Exception e) {
                    getLogger().warning("Could not auto-update " + resPath + ": " + e.getMessage());
                }
            }
        }

        File enFile = new File(getDataFolder(), "lang/messages_en.yml");
        fallbackMessages = enFile.exists() ? YamlConfiguration.loadConfiguration(enFile) : new YamlConfiguration();

        String lang = getConfig().getString("settings.language", "en").toLowerCase().trim();
        File selectedLangFile = new File(getDataFolder(), "lang/messages_" + lang + ".yml");
        if (selectedLangFile.exists()) {
            messages = YamlConfiguration.loadConfiguration(selectedLangFile);
            getLogger().info("[VaultX] Loaded language file: lang/messages_" + lang + ".yml");
        } else {
            messages = fallbackMessages;
            getLogger().warning("[VaultX] Language file lang/messages_" + lang + ".yml not found, falling back to lang/messages_en.yml.");
        }

        // Notify admins upgrading from older versions if a legacy root messages.yml still exists
        File legacyFile = new File(getDataFolder(), "messages.yml");
        if (legacyFile.exists()) {
            getLogger().info("[VaultX] Legacy messages.yml detected: translations are now managed in plugins/Vault/lang/ (settings.language: " + lang + ").");
        }
    }

    private void loadGuiConfig() {
        File file = new File(getDataFolder(), "gui.yml");
        if (file.exists()) {
            try {
                net.milkbowl.vault.util.ConfigUpdater.updateConfig(file, getResource("gui.yml"));
            } catch (Exception e) {
                getLogger().warning("Could not auto-update gui.yml: " + e.getMessage());
            }
        } else {
            saveResource("gui.yml", false);
        }
        gui = YamlConfiguration.loadConfiguration(file);
    }

    public static YamlConfiguration getGuiConfig() {
        return gui;
    }

    public static String getMessage(String path, String def) {
        String val = (messages != null) ? messages.getString(path) : null;
        if (val == null && fallbackMessages != null) {
            val = fallbackMessages.getString(path);
        }
        return net.milkbowl.vault.util.TextFormatter.format(val != null ? val : def);
    }

    private static final int MAX_DYNAMIC_TAX_CACHE_SIZE = 256;
    private static final java.util.Map<String, Double> dynamicTaxCache = new java.util.concurrent.ConcurrentHashMap<>();

    private static void putDynamicTaxCache(String taxKey, double value) {
        if (taxKey == null) return;
        if (dynamicTaxCache.size() >= MAX_DYNAMIC_TAX_CACHE_SIZE && !dynamicTaxCache.containsKey(taxKey)) {
            dynamicTaxCache.values().removeIf(v -> v == null || Double.isNaN(v));
            if (dynamicTaxCache.size() >= MAX_DYNAMIC_TAX_CACHE_SIZE) {
                int toRemove = Math.max(1, MAX_DYNAMIC_TAX_CACHE_SIZE / 4);
                var it = dynamicTaxCache.keySet().iterator();
                while (it.hasNext() && toRemove > 0) {
                    it.next();
                    it.remove();
                    toRemove--;
                }
            }
        }
        dynamicTaxCache.put(taxKey, value);
    }

    public static double getDynamicTaxPercent(String taxKey, double fallback) {
        if (taxKey == null || serviceRegistry.getFailoverManager() == null)
            return fallback;
        Double cached = dynamicTaxCache.get(taxKey);
        if (cached != null) {
            return Double.isNaN(cached) ? fallback : cached;
        }
        String val = serviceRegistry.getFailoverManager().getSetting("tax_" + taxKey);
        if (val == null) {
            putDynamicTaxCache(taxKey, Double.NaN);
            return fallback;
        }
        try {
            double parsed = Double.parseDouble(val);
            putDynamicTaxCache(taxKey, parsed);
            return parsed;
        } catch (NumberFormatException e) {
            putDynamicTaxCache(taxKey, Double.NaN);
            return fallback;
        }
    }

    public static void updateDynamicTaxCacheFromSync(String taxKey, double percent) {
        if (taxKey != null) {
            putDynamicTaxCache(taxKey, percent);
        }
    }

    @Override
    public void reloadConfig() {
        super.reloadConfig();
        net.milkbowl.vault.util.VaultXVisuals.refreshConfig(getConfig());
    }

    public void reloadAll() {
        reloadConfig();
        loadMessagesConfig();
        loadGuiConfig();
        dynamicTaxCache.clear();
        if (serviceRegistry.getFirewall() != null) {
            serviceRegistry.getFirewall().loadConfig();
        }
        if (serviceRegistry.getDynamicPricingManager() != null) {
            serviceRegistry.getDynamicPricingManager().reloadConfig();
        }
        if (serviceRegistry.getPaySettingsManager() != null) {
            serviceRegistry.getPaySettingsManager().reloadConfig();
        }
        serviceRegistry.clearPlaceholderCaches();
        for (OptimizedEconomy econ : serviceRegistry.getWrappedEconomies()) {
            if (econ != null) {
                econ.reloadLimitsConfig();
            }
        }
    }

    public static void setDynamicTaxPercent(String taxKey, double percent) {
        if (taxKey == null) return;
        putDynamicTaxCache(taxKey, percent);
        if (serviceRegistry.getFailoverManager() != null) {
            serviceRegistry.getFailoverManager().saveSetting("tax_" + taxKey, String.valueOf(percent));
        }
        var redis = net.milkbowl.vault.redis.VaultRedisManager.getInstance();
        if (redis != null) {
            redis.publishTaxUpdate(taxKey, percent);
        }
        var postgres = net.milkbowl.vault.redis.VaultPostgresManager.getInstance();
        if (postgres != null) {
            postgres.publishTaxUpdate(taxKey, percent);
        }
    }
}
