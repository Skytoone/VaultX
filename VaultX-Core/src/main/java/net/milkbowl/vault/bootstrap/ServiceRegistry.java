package net.milkbowl.vault.bootstrap;

import net.milkbowl.vault.discord.DiscordManager;
import net.milkbowl.vault.economy.BankBackupManager;
import net.milkbowl.vault.economy.BlackMarketManager;
import net.milkbowl.vault.economy.CentralBankManager;
import net.milkbowl.vault.economy.CurrencyExchangeAPI;
import net.milkbowl.vault.economy.DynamicPricingManager;
import net.milkbowl.vault.economy.ExchangeRateManager;
import net.milkbowl.vault.economy.LoanManager;
import net.milkbowl.vault.economy.MailboxManager;
import net.milkbowl.vault.economy.OptimizedEconomy;
import net.milkbowl.vault.economy.PaydayManager;
import net.milkbowl.vault.economy.StockExchangeManager;
import net.milkbowl.vault.economy.SubscriptionManager;
import net.milkbowl.vault.integration.TownyLandsFactionsHook;
import net.milkbowl.vault.redis.EscrowManager;
import net.milkbowl.vault.redis.LocalFailoverManager;
import net.milkbowl.vault.security.TransactionFirewall;
import net.milkbowl.vault.util.VaultXGUI;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Service registry holding references to all Vault component managers and APIs.
 */
public class ServiceRegistry {

    private TransactionFirewall firewall;
    private LocalFailoverManager failoverManager;
    private EscrowManager escrowManager;
    private ExchangeRateManager exchangeRateManager;
    private CentralBankManager centralBankManager;
    private MailboxManager mailboxManager;
    private VaultXGUI vaultXGUI;
    private StockExchangeManager stockExchangeManager;
    private LoanManager loanManager;
    private PaydayManager paydayManager;
    private SubscriptionManager subscriptionManager;
    private DynamicPricingManager dynamicPricingManager;
    private DiscordManager discordManager;
    private TownyLandsFactionsHook townyLandsFactionsHook;
    private BlackMarketManager blackMarketManager;
    private BankBackupManager bankBackupManager;
    private net.milkbowl.vault.economy.service.LeaderboardEconomyService leaderboardService;
    private net.milkbowl.vault.economy.service.AsyncEconomyService asyncEconomyService;
    private net.milkbowl.vault.economy.service.BatchTransactionService batchTransactionService;
    private net.milkbowl.vault.economy.service.InflationEconomyService inflationEconomyService;
    private net.milkbowl.vault.economy.service.AnalyticsService analyticsService;
    private net.milkbowl.vault.economy.service.AuditService auditService;
    private net.milkbowl.vault.economy.service.AntiDupeRollbackService rollbackService;

    // Shared singleton managers (instantiated once, never duplicated per wrapped economy)
    private net.milkbowl.vault.economy.CryptoManager cryptoManager;
    private net.milkbowl.vault.economy.AuctionManager auctionManager;
    private net.milkbowl.vault.economy.StakingManager stakingManager;
    private net.milkbowl.vault.economy.CreditManager creditManager;
    private net.milkbowl.vault.economy.CorporationManager corporationManager;
    private net.milkbowl.vault.economy.service.AdvancedBankingService advancedBankingService;
    private net.milkbowl.vault.economy.InvoiceManager invoiceManager;
    private net.milkbowl.vault.economy.LotteryManager lotteryManager;
    private net.milkbowl.vault.economy.CurrencyOrderBookManager currencyOrderBookManager;
    private net.milkbowl.vault.economy.GiftManager giftManager;
    private net.milkbowl.vault.economy.PaySettingsManager paySettingsManager;
    private Runnable placeholderCacheClearer;
    private java.util.concurrent.ExecutorService sharedAsyncExecutor;

    private final List<OptimizedEconomy> wrappedEconomies = new java.util.concurrent.CopyOnWriteArrayList<>();

    public TransactionFirewall getFirewall() {
        return firewall;
    }

    public net.milkbowl.vault.economy.InvoiceManager getInvoiceManager() { return invoiceManager; }
    public void setInvoiceManager(net.milkbowl.vault.economy.InvoiceManager invoiceManager) { this.invoiceManager = invoiceManager; }

    public net.milkbowl.vault.economy.LotteryManager getLotteryManager() { return lotteryManager; }
    public void setLotteryManager(net.milkbowl.vault.economy.LotteryManager lotteryManager) { this.lotteryManager = lotteryManager; }

    public net.milkbowl.vault.economy.CurrencyOrderBookManager getCurrencyOrderBookManager() { return currencyOrderBookManager; }
    public void setCurrencyOrderBookManager(net.milkbowl.vault.economy.CurrencyOrderBookManager currencyOrderBookManager) { this.currencyOrderBookManager = currencyOrderBookManager; }

    public net.milkbowl.vault.economy.GiftManager getGiftManager() { return giftManager; }
    public void setGiftManager(net.milkbowl.vault.economy.GiftManager giftManager) { this.giftManager = giftManager; }

    public net.milkbowl.vault.economy.PaySettingsManager getPaySettingsManager() { return paySettingsManager; }
    public void setPaySettingsManager(net.milkbowl.vault.economy.PaySettingsManager paySettingsManager) { this.paySettingsManager = paySettingsManager; }

    public void setPlaceholderCacheClearer(Runnable placeholderCacheClearer) {
        this.placeholderCacheClearer = placeholderCacheClearer;
    }

    public void clearPlaceholderCaches() {
        if (placeholderCacheClearer != null) {
            placeholderCacheClearer.run();
        }
    }

    public void setFirewall(TransactionFirewall firewall) {
        this.firewall = firewall;
    }

    public LocalFailoverManager getFailoverManager() {
        return failoverManager;
    }

    public void setFailoverManager(LocalFailoverManager failoverManager) {
        this.failoverManager = failoverManager;
    }

    public EscrowManager getEscrowManager() {
        return escrowManager;
    }

    public void setEscrowManager(EscrowManager escrowManager) {
        this.escrowManager = escrowManager;
    }

    public CurrencyExchangeAPI getCurrencyExchangeAPI() {
        return exchangeRateManager;
    }

    public ExchangeRateManager getExchangeRateManager() {
        return exchangeRateManager;
    }

    public void setExchangeRateManager(ExchangeRateManager exchangeRateManager) {
        this.exchangeRateManager = exchangeRateManager;
    }

    public CentralBankManager getCentralBankManager() {
        return centralBankManager;
    }

    public void setCentralBankManager(CentralBankManager centralBankManager) {
        this.centralBankManager = centralBankManager;
    }

    public MailboxManager getMailboxManager() {
        return mailboxManager;
    }

    public void setMailboxManager(MailboxManager mailboxManager) {
        this.mailboxManager = mailboxManager;
    }

    public VaultXGUI getVaultXGUI() {
        return vaultXGUI;
    }

    public void setVaultXGUI(VaultXGUI vaultXGUI) {
        this.vaultXGUI = vaultXGUI;
    }

    public StockExchangeManager getStockExchangeManager() {
        return stockExchangeManager;
    }

    public void setStockExchangeManager(StockExchangeManager stockExchangeManager) {
        this.stockExchangeManager = stockExchangeManager;
    }

    public LoanManager getLoanManager() {
        return loanManager;
    }

    public void setLoanManager(LoanManager loanManager) {
        this.loanManager = loanManager;
    }

    public PaydayManager getPaydayManager() {
        return paydayManager;
    }

    public void setPaydayManager(PaydayManager paydayManager) {
        this.paydayManager = paydayManager;
    }

    public SubscriptionManager getSubscriptionManager() {
        return subscriptionManager;
    }

    public void setSubscriptionManager(SubscriptionManager subscriptionManager) {
        this.subscriptionManager = subscriptionManager;
    }

    public DynamicPricingManager getDynamicPricingManager() {
        return dynamicPricingManager;
    }

    public void setDynamicPricingManager(DynamicPricingManager dynamicPricingManager) {
        this.dynamicPricingManager = dynamicPricingManager;
    }

    public DiscordManager getDiscordManager() {
        return discordManager;
    }

    public void setDiscordManager(DiscordManager discordManager) {
        this.discordManager = discordManager;
    }

    public TownyLandsFactionsHook getTownyLandsFactionsHook() {
        return townyLandsFactionsHook;
    }

    public void setTownyLandsFactionsHook(TownyLandsFactionsHook townyLandsFactionsHook) {
        this.townyLandsFactionsHook = townyLandsFactionsHook;
    }

    public BlackMarketManager getBlackMarketManager() {
        return blackMarketManager;
    }

    public void setBlackMarketManager(BlackMarketManager blackMarketManager) {
        this.blackMarketManager = blackMarketManager;
    }

    public BankBackupManager getBankBackupManager() {
        return bankBackupManager;
    }

    public void setBankBackupManager(BankBackupManager bankBackupManager) {
        this.bankBackupManager = bankBackupManager;
    }

    public net.milkbowl.vault.economy.service.LeaderboardEconomyService getLeaderboardService() {
        return leaderboardService;
    }

    public void setLeaderboardService(net.milkbowl.vault.economy.service.LeaderboardEconomyService leaderboardService) {
        this.leaderboardService = leaderboardService;
    }

    public net.milkbowl.vault.economy.service.AsyncEconomyService getAsyncEconomyService() {
        return asyncEconomyService;
    }

    public void setAsyncEconomyService(net.milkbowl.vault.economy.service.AsyncEconomyService asyncEconomyService) {
        this.asyncEconomyService = asyncEconomyService;
    }

    public net.milkbowl.vault.economy.service.BatchTransactionService getBatchTransactionService() {
        return batchTransactionService;
    }

    public void setBatchTransactionService(net.milkbowl.vault.economy.service.BatchTransactionService batchTransactionService) {
        this.batchTransactionService = batchTransactionService;
    }

    public net.milkbowl.vault.economy.service.InflationEconomyService getInflationEconomyService() {
        return inflationEconomyService;
    }

    public void setInflationEconomyService(net.milkbowl.vault.economy.service.InflationEconomyService inflationEconomyService) {
        this.inflationEconomyService = inflationEconomyService;
    }

    public net.milkbowl.vault.economy.service.AnalyticsService getAnalyticsService() {
        return analyticsService;
    }

    public void setAnalyticsService(net.milkbowl.vault.economy.service.AnalyticsService analyticsService) {
        this.analyticsService = analyticsService;
    }

    public net.milkbowl.vault.economy.service.AuditService getAuditService() {
        return auditService;
    }

    public void setAuditService(net.milkbowl.vault.economy.service.AuditService auditService) {
        this.auditService = auditService;
    }

    public net.milkbowl.vault.economy.service.AntiDupeRollbackService getRollbackService() {
        if (rollbackService == null) {
            rollbackService = new net.milkbowl.vault.economy.service.AntiDupeRollbackService(getSharedAsyncExecutor());
        }
        return rollbackService;
    }

    public void setRollbackService(net.milkbowl.vault.economy.service.AntiDupeRollbackService rollbackService) {
        this.rollbackService = rollbackService;
    }

    public List<OptimizedEconomy> getWrappedEconomies() {
        return wrappedEconomies;
    }

    public net.milkbowl.vault.economy.CryptoManager getCryptoManager() {
        return cryptoManager;
    }

    public void setCryptoManager(net.milkbowl.vault.economy.CryptoManager cryptoManager) {
        this.cryptoManager = cryptoManager;
    }

    public net.milkbowl.vault.economy.AuctionManager getAuctionManager() {
        return auctionManager;
    }

    public void setAuctionManager(net.milkbowl.vault.economy.AuctionManager auctionManager) {
        this.auctionManager = auctionManager;
    }

    public net.milkbowl.vault.economy.StakingManager getStakingManager() {
        return stakingManager;
    }

    public void setStakingManager(net.milkbowl.vault.economy.StakingManager stakingManager) {
        this.stakingManager = stakingManager;
    }

    public net.milkbowl.vault.economy.CreditManager getCreditManager() {
        return creditManager;
    }

    public void setCreditManager(net.milkbowl.vault.economy.CreditManager creditManager) {
        this.creditManager = creditManager;
    }

    public net.milkbowl.vault.economy.CorporationManager getCorporationManager() {
        return corporationManager;
    }

    public void setCorporationManager(net.milkbowl.vault.economy.CorporationManager corporationManager) {
        this.corporationManager = corporationManager;
    }

    public net.milkbowl.vault.economy.service.AdvancedBankingService getAdvancedBankingService() {
        return advancedBankingService;
    }

    public void setAdvancedBankingService(net.milkbowl.vault.economy.service.AdvancedBankingService advancedBankingService) {
        this.advancedBankingService = advancedBankingService;
    }

    public java.util.concurrent.ExecutorService getSharedAsyncExecutor() {
        if (sharedAsyncExecutor == null || sharedAsyncExecutor.isShutdown()) {
            sharedAsyncExecutor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();
        }
        return sharedAsyncExecutor;
    }

    public void shutdownAll(org.bukkit.plugin.Plugin plugin) {
        for (OptimizedEconomy econ : wrappedEconomies) {
            try {
                econ.shutdown();
            } catch (Exception e) {
                plugin.getLogger().warning("[Vault] Exception shutting down OptimizedEconomy: " + e.getMessage());
            }
        }
        wrappedEconomies.clear();

        if (cryptoManager != null) {
            try { cryptoManager.saveAllAndClear(); } catch (Exception e) { plugin.getLogger().warning("[Vault] Exception saving crypto wallets: " + e.getMessage()); }
        }
        if (auctionManager != null) {
            try { auctionManager.saveAllAndClear(); } catch (Exception e) { plugin.getLogger().warning("[Vault] Exception saving auctions: " + e.getMessage()); }
        }
        if (stakingManager != null) {
            try { stakingManager.saveAllAndClear(); } catch (Exception e) { plugin.getLogger().warning("[Vault] Exception saving stakes: " + e.getMessage()); }
        }
        if (creditManager != null) {
            try { creditManager.saveAllAndClear(); } catch (Exception e) { plugin.getLogger().warning("[Vault] Exception saving credit accounts: " + e.getMessage()); }
        }
        if (corporationManager != null) {
            try { corporationManager.close(); } catch (Exception e) { plugin.getLogger().warning("[Vault] Exception closing corporation manager: " + e.getMessage()); }
        }
        if (advancedBankingService != null) {
            try { advancedBankingService.shutdown(); } catch (Exception e) { plugin.getLogger().warning("[Vault] Exception shutting down enterprise banking: " + e.getMessage()); }
        }
        if (sharedAsyncExecutor != null) {
            try {
                sharedAsyncExecutor.shutdown();
                if (!sharedAsyncExecutor.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)) {
                    sharedAsyncExecutor.shutdownNow();
                }
            } catch (Exception ignored) {
                sharedAsyncExecutor.shutdownNow();
            }
        }

        if (vaultXGUI != null) {
            try { vaultXGUI.close(); } catch (Exception e) { plugin.getLogger().warning("[Vault] Exception closing VaultXGUI: " + e.getMessage()); }
        }

        net.milkbowl.vault.util.UUIDCache.cleanup();
        plugin.getServer().getServicesManager().unregisterAll(plugin);
        net.milkbowl.vault.util.FoliaScheduler.cancelTasks(plugin);

        closeQuietly(plugin, "VaultRedisManager", () -> {
            if (net.milkbowl.vault.redis.VaultRedisManager.getInstance() != null) {
                net.milkbowl.vault.redis.VaultRedisManager.getInstance().close();
            }
        });
        closeQuietly(plugin, "VaultPostgresManager", () -> {
            if (net.milkbowl.vault.redis.VaultPostgresManager.getInstance() != null) {
                net.milkbowl.vault.redis.VaultPostgresManager.getInstance().close();
            }
        });
        if (escrowManager != null) closeQuietly(plugin, "EscrowManager", escrowManager::close);
        if (exchangeRateManager != null) closeQuietly(plugin, "ExchangeRateManager", exchangeRateManager::close);
        if (subscriptionManager != null) closeQuietly(plugin, "SubscriptionManager", subscriptionManager::close);
        if (dynamicPricingManager != null) closeQuietly(plugin, "DynamicPricingManager", dynamicPricingManager::close);
        if (discordManager != null) closeQuietly(plugin, "DiscordManager", discordManager::close);
        if (centralBankManager != null) closeQuietly(plugin, "CentralBankManager", centralBankManager::close);
        if (paydayManager != null) closeQuietly(plugin, "PaydayManager", paydayManager::close);
        if (blackMarketManager != null) closeQuietly(plugin, "BlackMarketManager", blackMarketManager::close);
        if (stockExchangeManager != null) closeQuietly(plugin, "StockExchangeManager", stockExchangeManager::close);
        if (loanManager != null) closeQuietly(plugin, "LoanManager", loanManager::close);
        if (bankBackupManager != null) closeQuietly(plugin, "BankBackupManager", bankBackupManager::close);
        if (lotteryManager != null) closeQuietly(plugin, "LotteryManager", lotteryManager::close);
        if (invoiceManager != null) closeQuietly(plugin, "InvoiceManager", invoiceManager::clear);
        if (currencyOrderBookManager != null) closeQuietly(plugin, "CurrencyOrderBookManager", currencyOrderBookManager::clear);
        if (giftManager != null) closeQuietly(plugin, "GiftManager", giftManager::clear);
        if (paySettingsManager != null) closeQuietly(plugin, "PaySettingsManager", paySettingsManager::clear);
        if (placeholderCacheClearer != null) closeQuietly(plugin, "VaultPlaceholderExpansion", placeholderCacheClearer);
        if (failoverManager != null) closeQuietly(plugin, "LocalFailoverManager", failoverManager::close);
        if (firewall != null) closeQuietly(plugin, "TransactionFirewall", firewall::close);

        net.milkbowl.vault.listener.PhysicalEconomyListener.cleanup();

        firewall = null;
        failoverManager = null;
        escrowManager = null;
        exchangeRateManager = null;
        centralBankManager = null;
        mailboxManager = null;
        vaultXGUI = null;
        stockExchangeManager = null;
        loanManager = null;
        paydayManager = null;
        subscriptionManager = null;
        dynamicPricingManager = null;
        discordManager = null;
        townyLandsFactionsHook = null;
        blackMarketManager = null;
        bankBackupManager = null;
        leaderboardService = null;
        asyncEconomyService = null;
        batchTransactionService = null;
        inflationEconomyService = null;
        analyticsService = null;
        auditService = null;
        rollbackService = null;
        cryptoManager = null;
        auctionManager = null;
        stakingManager = null;
        creditManager = null;
        corporationManager = null;
        advancedBankingService = null;
        invoiceManager = null;
        lotteryManager = null;
        currencyOrderBookManager = null;
        giftManager = null;
        paySettingsManager = null;
        placeholderCacheClearer = null;
        sharedAsyncExecutor = null;
    }

    private static void closeQuietly(org.bukkit.plugin.Plugin plugin, String name, Runnable closeAction) {
        try {
            closeAction.run();
        } catch (Throwable t) {
            if (plugin != null) {
                plugin.getLogger().warning("[Vault] Exception closing " + name + ": " + t.getMessage());
            }
        }
    }
}
