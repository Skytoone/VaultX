# ⚡ VaultX & VaultX-API

> **Requirements:** **Java 21+** for the server plugin (`VaultX-Core`, Java 21 Virtual Threads). **`VaultX-API`** is compiled for **Java 17+** so Java 17 plugins can integrate cleanly. Compatible with **Spigot**, **Paper**, **Purpur**, and **Folia** (`1.8.8` – `1.21+`) as a drop-in replacement for Vault.

## 🌟 Core Features

- **⚡ Virtual Threading & O(1) Memory Caching**: Zero main-thread blocking, powered by Java 21 Virtual Threads and instant RAM cache.
- **🌐 Multi-Currency Support**: Infinite custom currencies (`dollars`, `gems`, `tokens`, `coins`) with dedicated symbols and exchange rates.
- **💳 Physical Bank Checks**: Issue, trade, and redeem physical check items in player inventories (`VaultCheckAPI`).
- **🏦 Bank Loans & Credit Scoring**: Dynamic credit score calculation (300-850), automated loans, and repayment schedules (`VaultLoanAPI`).
- **📈 Inflation & Wealth Tax Control**: Global inflation multipliers, transaction taxes, and progressive wealth tax regulation (`VaultInflationAPI`).
- **🏆 Milestones & Achievements**: Automatic balance milestone triggers and custom rewards (`VaultMilestoneAPI`).
- **🐘 PostgreSQL & LISTEN/NOTIFY Synchronization**: Native PostgreSQL storage support with HikariCP connection pooling and zero-Redis real-time cross-server sync via `LISTEN / NOTIFY`.
- **🔏 Multi-Signature Joint Accounts**: Shared guild & faction bank accounts with rank withdrawal limits and multi-officer transaction signing (`VaultMultiSigAPI`).
- **🔄 AMM & Dynamic Bonding Curves**: Automated Market Maker (AMM) liquidity pools and dynamic supply-demand exchange rates (`VaultAMMExchangeAPI`).
- **📜 Smart Contracts & Escrow Bounties**: Conditional player bounties and quest rewards backed by locked escrow funds (`VaultSmartContractAPI`).
- **💳 Standing Orders & Auto-Payments**: Automated recurring payments for plot rents, subscriptions, and shop licenses (`VaultStandingOrderAPI`).
- **🎁 Cashback & Loyalty Tiers**: Automated purchase cashback and spending-based loyalty tiers (`VaultCashbackLoyaltyAPI`).
- **🛡️ Memory Leak Proof**: Strict cache invalidation on player quit and complete thread pool shutdown on plugin disable.
- **✨ Server-Ready QoL**: Zero-Redis SQL `/baltop` & placeholders fallback, shorthand amounts (`10k`, `2.5m`, `1b`), `/paytoggle` & large-transfer confirmations, plus configurable `starting-balance`, `max-balance`, and `min-balance` overdraft limits.

---

## 📦 Developer Integration (Maven & Gradle)

You can easily add `VaultX-API` to your project using **JitPack**.

### Maven (`pom.xml`)

Add the JitPack repository and the `VaultX-API` dependency:

```xml
<repositories>
    <repository>
        <id>jitpack.io</id>
        <url>https://jitpack.io</url>
    </repository>
</repositories>

<dependencies>
    <!-- VaultX API Dependency -->
    <dependency>
        <groupId>com.github.Skytoone</groupId>
        <artifactId>VaultX-API</artifactId>
        <version>1.1.7</version> <!-- Replace with desired tag or release version -->
        <scope>provided</scope>
    </dependency>
</dependencies>
```

### Gradle (`build.gradle`)

```groovy
repositories {
    mavenCentral()
    maven { url 'https://jitpack.io' }
}

dependencies {
    compileOnly 'com.github.Skytoone:VaultX-API:1.1.7'
}
```

---

## 💻 API Usage Examples

### 1. Accessing Multi-Currency Economy

```java
import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.MultiCurrencyEconomy;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;

public class EconomyExample {

    public void checkCustomBalance(Player player) {
        RegisteredServiceProvider<Economy> rsp = Bukkit.getServicesManager().getRegistration(Economy.class);
        if (rsp == null) return;

        Economy econ = rsp.getProvider();

        // Check if the provider supports VaultX MultiCurrencyEconomy
        if (econ instanceof MultiCurrencyEconomy multiEcon) {
            double gems = multiEcon.getCurrencyBalance(player, "gems");
            player.sendMessage("You have " + gems + " gems!");

            // Deposit custom currency
            multiEcon.depositCurrencyPlayer(player, "gems", 50.0);
        } else {
            // Standard Vault fallback
            double balance = econ.getBalance(player);
            player.sendMessage("Your balance is $" + balance);
        }
    }
}
```

### 2. Listening to VaultX Events

```java
import net.milkbowl.vault.economy.events.VaultBankTransactionEvent;
import net.milkbowl.vault.economy.events.VaultTransactionEvent;
import net.milkbowl.vault.economy.events.VaultInflationUpdateEvent;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;

public class EconomyEventListener implements Listener {

    @EventHandler
    public void onTransaction(VaultTransactionEvent event) {
        Bukkit.getLogger().info("Transaction: " + event.getPlayerName() 
            + " | Currency: " + event.getCurrency()
            + " | Amount: " + event.getAmount() 
            + " | Target: " + event.getTargetName()
            + " | New Balance: " + event.getNewBalance()
            + " | Type: " + event.getType());
    }

    @EventHandler
    public void onBankTransaction(VaultBankTransactionEvent event) {
        Bukkit.getLogger().info("Bank Transaction: " + event.getBankName()
            + " | Amount: " + event.getAmount()
            + " | New Balance: " + event.getNewBankBalance()
            + " | Type: " + event.getType());
    }

    @EventHandler
    public void onInflationUpdate(VaultInflationUpdateEvent event) {
        Bukkit.getLogger().info("New inflation multiplier for " + event.getCurrency() + ": " + event.getNewMultiplier());
    }
}
```

### 3. Using 1-Line `VaultXHook` Helper

```java
import fr.skynex.vaultx.util.VaultXHook;
import org.bukkit.entity.Player;
import java.util.UUID;

public class QuickHookExample {

    public void rewardPlayer(Player player) {
        // Fast 1-line access to VaultX multi-currency
        VaultXHook.getMultiCurrencyEconomy().ifPresent(econ -> {
            econ.depositCurrencyPlayer(player, "tokens", 10.0);
        });
    }

    public void transferAndVaultUnlocked(UUID fromUuid, UUID toUuid) {
        // Atomic multi-currency transfer by UUID
        VaultXHook.getAsyncEconomy().ifPresent(async ->
            async.transferCurrencyAsync(fromUuid, toUuid, "gems", 25.0)
        );

        // Access VaultUnlocked (BigDecimal & UUID-first Economy)
        VaultXHook.getVaultUnlockedEconomy().ifPresent(vault2 ->
            vault2.deposit("MyPlugin", toUuid, java.math.BigDecimal.valueOf(100.0))
        );
    }
}
```

### 🔄 Quick Migration: Vault 1.7 → VaultX

| Use Case | Vault 1.7 | VaultX Modern API |
| :--- | :--- | :--- |
| Check VaultX availability | `getRegistration(Economy.class)` | `VaultXHook.isVaultXPresent()` |
| Multi-currency & atomic transfer | Manual `withdraw` + `deposit` | `econ.transferCurrency(from, to, currency, amount, reason)` |
| Exact balance set | Manual delta calculation | `econ.setCurrencyBalance(player, currency, target)` |
| Non-blocking Virtual Threads | Custom `BukkitScheduler` | `VaultXHook.getAsyncEconomy()` (`UUID` & `OfflinePlayer` overloads) |
| `BigDecimal` & `UUID`-first | Not supported | `VaultXHook.getVaultUnlockedEconomy()` |
| Currency exchange | Not supported | `VaultXHook.getExchangeAPI()` (`exchange` / `exchangeAsync`) |
| Unit testing without server | Custom mocks | `VaultXTestKit.createMockEconomy(...)`, `createMockAsyncEconomy(...)`, `createMockFormatAPI()` |
| Domain events | `Economy` only | `VaultPreTransactionEvent`, `VaultTransactionEvent` (`DEPOSIT`, `WITHDRAW`, `TRANSFER`, `SET`), `VaultCurrencyRegisterEvent`, `VaultCheckEvent`, `VaultAuctionEvent`, `VaultStakingEvent`, `VaultRollbackEvent` |

### 4. Enterprise Multi-Sig, Smart Contracts & Standing Orders

```java
import fr.skynex.vaultx.util.VaultXHook;

// 1. Create a Multi-Sig Guild Account requiring 2 signatures
VaultXHook.getMultiSigAPI().ifPresent(api ->
    api.createAccountAsync("Guild Vault", "dollars", membersList, 2)
        .thenAccept(result -> System.out.println("Guild Account Created: " + result.txId))
);

// 2. Create a Bounty Smart Contract
VaultXHook.getSmartContractAPI().ifPresent(api ->
    api.createBountyContractAsync(killerPlayer, targetPlayer, 50000.0, "dollars", 86400)
        .thenAccept(result -> System.out.println("Bounty Created: " + result.contractId))
);

// 3. Schedule automated weekly land rent standing order
VaultXHook.getStandingOrderAPI().ifPresent(api ->
    api.createOrderAsync(tenantPlayer, landlordPlayer, 500.0, "dollars", 604800)
);
```

### 5. Dynamic Currency Registration & Inspection (`VaultCurrencyRegistry`)

Register new native currencies or custom currency providers dynamically via code without editing `config.yml`:

```java
import fr.skynex.vaultx.util.VaultXHook;

public class CustomCurrencyRegistration {

    public void registerMyCurrency() {
        VaultXHook.getCurrencyRegistry().ifPresent(registry -> {
            // Register a native currency "crystals" with symbol "🔮", starting balance 100.0, exchange rate 2.5
            if (registry.registerCurrency("crystals", "🔮", 100.0, 2.5)) {
                System.out.println("Crystals registered! Info: " + registry.getCurrencyInfo("crystals"));
            }

            // Or register a custom CustomCurrencyProvider implementation
            registry.registerCurrency("crypto", new MyCryptoProvider());
        });
    }
}
```

### 6. Leaderboard & Top Balances API (`VaultLeaderboardAPI`)

```java
import fr.skynex.vaultx.util.VaultXHook;

public class LeaderboardExample {

    public void printTop10Gems() {
        VaultXHook.getLeaderboardAPI().ifPresent(api -> {
            api.getTopBalancesAsync("gems", 10).thenAccept(entries -> {
                for (var entry : entries) {
                    System.out.println("#" + entry.rank() + " " + entry.playerName() + ": " + entry.balance() + " gems");
                }
            });
        });
    }
}
```

### 7. Atomic Batch Transactions with Automatic Rollback (`VaultBatchTransactionAPI`)

```java
import net.milkbowl.vault.economy.VaultBatchTransactionAPI.BatchOperation;
import net.milkbowl.vault.economy.VaultBatchTransactionAPI.OperationType;
import fr.skynex.vaultx.util.VaultXHook;
import java.util.List;

public class TradeSystem {

    public void executePlayerTrade(Player seller, Player buyer, double amount) {
        VaultXHook.getBatchAPI().ifPresent(api -> {
            List<BatchOperation> ops = List.of(
                new BatchOperation(buyer, "dollars", amount, OperationType.WITHDRAW),
                new BatchOperation(seller, "dollars", amount, OperationType.DEPOSIT)
            );
            api.executeAtomicBatchAsync(ops).thenAccept(result -> {
                if (result.success()) {
                    seller.sendMessage("Trade completed successfully!");
                } else {
                    buyer.sendMessage("Trade failed: " + result.errorMessage());
                }
            });
        });
    }
}
```

### 8. Cancelling Transactions (`VaultPreTransactionEvent`)

```java
import net.milkbowl.vault.economy.events.VaultPreTransactionEvent;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;

public class CombatLoggerProtection implements Listener {

    @EventHandler
    public void onPreTransaction(VaultPreTransactionEvent event) {
        if (isInCombat(event.getPlayer())) {
            event.setCancelled(true);
            event.setCancelReason("You cannot execute financial transactions while in combat!");
        }
    }
}
```

### 9. Anti-Duplication Thread-Safe Lock (`VaultLockAPI`)

```java
import fr.skynex.vaultx.util.VaultXHook;
import org.bukkit.entity.Player;

public class CasinoGame {

    public void spinRoulette(Player player, double betAmount) {
        VaultXHook.getLockAPI().ifPresent(lock -> {
            lock.executeWithLock(player, () -> {
                // Guaranteed 100% thread-safe against click spam duplication
                VaultXHook.getMultiCurrencyEconomy().ifPresent(econ -> {
                    if (econ.has(player, betAmount)) {
                        econ.withdrawPlayer(player, betAmount);
                        // Process roulette outcome safely...
                    }
                });
            });
        });
    }
}
```

### 10. Unit Testing Without Spigot Server (`VaultXTestKit`)

```java
import net.milkbowl.vault.economy.MultiCurrencyEconomy;
import net.milkbowl.vault.economy.VaultAsyncEconomy;
import fr.skynex.vaultx.util.VaultXTestKit;
import org.junit.jupiter.api.Test;

public class PluginUnitTest {

    @Test
    public void testShopPurchase() {
        // Mock economy with $1000 starting balance (supports players, multi-currency & banks)
        MultiCurrencyEconomy mockEcon = VaultXTestKit.createMockEconomy(1000.0);
        VaultAsyncEconomy mockAsync = VaultXTestKit.createMockAsyncEconomy(mockEcon);

        mockEcon.withdrawPlayer("PlayerName", 50.0);
        mockAsync.depositCurrencyPlayerAsync("PlayerName", "gems", 25.0).join();
    }
}
```

### 11. Real-Time Currency Exchange API (`CurrencyExchangeAPI`)

```java
import fr.skynex.vaultx.util.VaultXHook;
import org.bukkit.entity.Player;

public class ForexSystem {

    public void convertGemsToDollars(Player player, double gemsAmount) {
        VaultXHook.getExchangeAPI().ifPresent(api -> {
            double preview = api.convert("gems", "dollars", gemsAmount);
            api.exchangeAsync(player, "gems", "dollars", gemsAmount).thenAccept(res -> {
                if (res.success()) {
                    player.sendMessage("Converted " + gemsAmount + " gems into " + res.receivedAmount() + " (est. " + preview + ")");
                }
            });
        });
    }
}
```

### 12. Recurring Subscriptions & Taxes (`VaultSubscriptionAPI`)

```java
import fr.skynex.vaultx.util.VaultXHook;
import org.bukkit.entity.Player;

public class TownyTaxSystem {

    public void registerPlotTax(Player player, String plotId, double taxAmount) {
        VaultXHook.getSubscriptionAPI().ifPresent(api -> {
            // Deduct $50 every 7 days (604,800,000 ms)
            api.registerSubscriptionAsync(player, "tax_" + plotId, "dollars", taxAmount, 604800000L);
        });
    }
}
```

### 13. Offline Player Payouts (`VaultMailboxAPI`)

```java
import fr.skynex.vaultx.util.VaultXHook;
import java.util.UUID;

public class AuctionHousePayout {

    public void rewardOfflineSeller(UUID sellerUuid, double profit) {
        VaultXHook.getMailboxAPI().ifPresent(api -> {
            api.sendOfflinePaymentAsync(sellerUuid, "dollars", profit, "Auction House Sale #512");
        });
    }
}
```

### 14. Payout Boosters & Event Multipliers (`VaultBoosterAPI`)

```java
import fr.skynex.vaultx.util.VaultXHook;

public class EventManager {

    public void startDoubleGemsEvent() {
        VaultXHook.getBoosterAPI().ifPresent(api -> {
            // Activate 2.0x multiplier for gems for 2 hours (7,200,000 ms)
            api.registerGlobalBooster("gems", 2.0, 7200000L);
        });
    }
}
```

### 15. Economy Server-Wide Analytics (`VaultAnalyticsAPI`)

```java
import fr.skynex.vaultx.util.VaultXHook;

public class AdminStats {

    public void printServerMoneySupply() {
        VaultXHook.getAnalyticsAPI().ifPresent(api -> {
            api.getTotalSupplyAsync("dollars").thenAccept(total -> {
                System.out.println("Total dollars in circulation: $" + total);
            });
        });
    }
}
```

### 16. Transaction History Audit (`VaultAuditAPI`)

```java
import fr.skynex.vaultx.util.VaultXHook;
import org.bukkit.entity.Player;

public class SecurityAudit {

    public void checkPlayerLogs(Player player) {
        VaultXHook.getAuditAPI().ifPresent(api -> {
            api.getPlayerTransactionHistoryAsync(player, 20).thenAccept(logs -> {
                logs.forEach(log -> System.out.println(log.timestamp() + " | " + log.type() + " | " + log.amount()));
            });
        });
    }
}
```

### 17. Escrow Transactions API (`VaultEscrowAPI`)

```java
import fr.skynex.vaultx.util.VaultXHook;
import org.bukkit.entity.Player;

public class EscrowTradeExample {

    public void startTradeEscrow(Player seller, Player buyer, double amount) {
        VaultXHook.getEscrowAPI().ifPresent(api -> {
            api.startEscrow(buyer, seller, amount, "default", 300).thenAccept(result -> {
                if (result.success) {
                    buyer.sendMessage("Escrow created! ID: " + result.escrowId);
                }
            });
        });
    }
}
```

### 18. Security Firewall & Account Freeze API (`VaultFirewallAPI`)

```java
import fr.skynex.vaultx.util.VaultXHook;
import org.bukkit.entity.Player;

public class AntiCheatProtection {

    public void freezeSuspiciousAccount(Player player, String reason) {
        VaultXHook.getFirewallAPI().ifPresent(api -> {
            if (!api.isFrozen(player)) {
                api.freezePlayer(player, reason);
            }
        });
    }
}
```

### 19. Black Market & Dirty Money API (`VaultBlackMarketAPI`)

```java
import fr.skynex.vaultx.util.VaultXHook;
import org.bukkit.entity.Player;

public class IllegalQuests {

    public void rewardDirtyMoney(Player player, double dirtyAmount) {
        VaultXHook.getBlackMarketAPI().ifPresent(api -> {
            api.addDirtyMoney(player, dirtyAmount);
        });
    }
}
```

### 20. Real-Time Stock Market & Commodities API (`VaultStockAPI`)

```java
import fr.skynex.vaultx.util.VaultXHook;
import org.bukkit.entity.Player;

public class InvestmentBroker {

    public void buyGoldShares(Player player, double shares) {
        VaultXHook.getStockAPI().ifPresent(api -> {
            double currentPrice = api.getCommodityPrice("gold");
            api.buySharesAsync(player, "gold", shares).thenAccept(success -> {
                if (success) {
                    player.sendMessage("Successfully bought " + shares + " gold shares at $" + currentPrice + "/share!");
                }
            });
        });
    }
}
```

### 21. Physical Bank Checks & Vouchers API (`VaultCheckAPI`)

```java
import fr.skynex.vaultx.util.VaultXHook;
import org.bukkit.entity.Player;

public class BankerNPC {

    public void issueCheck(Player player, double amount) {
        VaultXHook.getCheckAPI().ifPresent(api -> {
            api.createCheckAsync(player, "dollars", amount).thenAccept(checkItem -> {
                player.getInventory().addItem(checkItem);
                player.sendMessage("Here is your physical bank check of $" + amount);
            });
        });
    }
}
```

### 22. Loans, Credit Scores & Repayment API (`VaultLoanAPI`)

```java
import fr.skynex.vaultx.util.VaultXHook;
import org.bukkit.entity.Player;

public class LoanManager {

    public void evaluateCredit(Player player) {
        VaultXHook.getLoanAPI().ifPresent(api -> {
            api.getCreditScoreAsync(player).thenAccept(score -> {
                player.sendMessage("Your Financial Credit Score is: " + score + "/850");
                if (score >= 700) {
                    api.takeLoanAsync(player, "dollars", 10000.0, 7, 5.0);
                }
            });
        });
    }
}
```

### 23. Economy Inflation & Tax Control API (`VaultInflationAPI`)

```java
import fr.skynex.vaultx.util.VaultXHook;

public class EconomyGovernor {

    public void adjustServerTaxes() {
        VaultXHook.getInflationAPI().ifPresent(api -> {
            api.setTransactionTaxRate("dollars", 2.5); // 2.5% transaction tax
            api.setInflationRate("dollars", 1.05);     // 5% inflation rate
        });
    }
}
```

### 24. Financial Milestones & Achievements API (`VaultMilestoneAPI`)

```java
import fr.skynex.vaultx.util.VaultXHook;
import net.milkbowl.vault.economy.VaultMilestoneAPI.Milestone;

public class MilestoneSystem {

    public void registerMilestones() {
        VaultXHook.getMilestoneAPI().ifPresent(api -> {
            api.registerMilestone(new Milestone("billionaire", "Server Billionaire", "dollars", 1000000000.0));
        });
    }
}
```

### 25. Digital Tokens & Crypto Wallets API (`VaultCryptoAPI`)

```java
import fr.skynex.vaultx.util.VaultXHook;
import org.bukkit.entity.Player;

public class CryptoMiner {

    public void rewardMining(Player player, double tokens) {
        VaultXHook.getCryptoAPI().ifPresent(api -> {
            api.mineTokensAsync(player, "vaultcoin", tokens).thenAccept(resp -> {
                player.sendMessage("Mined " + tokens + " VaultCoins!");
            });
        });
    }
}
```

### 26. Atomic Snapshots & 1-Click Rollback API (`VaultSnapshotAPI`)

Take point-in-time economy snapshots and perform 1-click server-wide or per-player economy rollbacks following dupe exploits:

```java
import fr.skynex.vaultx.util.VaultXHook;
import java.util.UUID;

public class DupeProtectionManager {

    public void createBackupSnapshot() {
        VaultXHook.getSnapshotAPI().ifPresent(api -> {
            api.createSnapshotAsync("Daily Auto Backup").thenAccept(snap -> {
                System.out.println("Snapshot created: " + snap.snapshotId());
            });
        });
    }

    public void rollbackPlayerAfterExploit(UUID playerUuid, String snapshotId) {
        VaultXHook.getSnapshotAPI().ifPresent(api -> {
            api.restorePlayerSnapshotAsync(playerUuid, snapshotId).thenAccept(success -> {
                if (success) System.out.println("Player economy restored!");
            });
        });
    }
}
```

### 27. Fluent Transaction Builder (`VaultTransactionBuilder`)

```java
import fr.skynex.vaultx.builder.VaultTransactionBuilder;
import org.bukkit.entity.Player;

public class FluentTransferExample {

    public void payWithTax(Player sender, Player receiver, double amount) {
        VaultTransactionBuilder.create()
            .from(sender)
            .to(receiver)
            .currency("gems")
            .amount(amount)
            .applyTax(true)
            .reason("Marketplace purchase")
            .executeAsync()
            .thenAccept(res -> {
                if (res.transactionSuccess()) {
                    sender.sendMessage("Sent! New balance: " + res.balance);
                }
            });
    }
}
```

### 28. Rich Currency Formatting (`VaultFormatAPI`)

```java
import fr.skynex.vaultx.util.VaultXHook;
import java.util.Locale;

public class FormattingExample {

    public String formatGems(double amount) {
        return VaultXHook.getFormatAPI()
            .map(api -> api.formatCurrency("gems", amount, Locale.FRANCE))
            .orElse(String.valueOf(amount));
    }
}
```

### 29. Live Auctions API (`VaultAuctionAPI`)

```java
import fr.skynex.vaultx.util.VaultXHook;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

public class AuctionHouseExample {

    public void createAndBid(Player seller, Player bidder, ItemStack item) {
        VaultXHook.getAuctionAPI().ifPresent(api -> {
            api.createAuctionAsync(seller, item, "dollars", 500.0, 60)
                .thenAccept(listing -> api.placeBidAsync(bidder, listing.auctionId(), 650.0));
        });
    }
}
```

### 30. High-Yield Staking API (`VaultStakingAPI`)

```java
import fr.skynex.vaultx.util.VaultXHook;
import org.bukkit.entity.Player;

public class StakingExample {

    public void stakeGems(Player player) {
        VaultXHook.getStakingAPI().ifPresent(api -> {
            api.createStakeAsync(player, "gems", 1000.0, 7);
        });
    }
}
```

### 31. Regional & Territorial Tax Rules (`VaultTaxAPI`)

```java
import fr.skynex.vaultx.util.VaultXHook;
import net.milkbowl.vault.economy.VaultTaxAPI.TaxRule;

public class RegionalTaxExample {

    public void addSpawnMarketTax() {
        VaultXHook.getTaxAPI().ifPresent(api -> {
            api.registerTaxRuleAsync(new TaxRule("spawn_tax", "spawn", "dollars", 5.0, 0.0, true, true));
        });
    }
}
```

### 32. Credit Lines & Overdraft API (`VaultCreditAPI`)

```java
import fr.skynex.vaultx.util.VaultXHook;
import org.bukkit.entity.Player;

public class CreditLineExample {

    public void grantOverdraft(Player player) {
        VaultXHook.getCreditAPI().ifPresent(api -> {
            api.setOverdraftLimitAsync(player, "dollars", 2500.0);
        });
    }
}
```

### 33. AMM Liquidity Pools & Swaps (`VaultAMMExchangeAPI`)

```java
import fr.skynex.vaultx.util.VaultXHook;
import org.bukkit.entity.Player;

public class AMMSwapExample {

    public void swapCurrency(Player player, String poolId) {
        VaultXHook.getAMMExchangeAPI().ifPresent(api -> {
            api.executeSwapAsync(poolId, player, "dollars", 1000.0, 45.0)
                .thenAccept(res -> {
                    if (res.success) player.sendMessage("Received: " + res.amountReceived);
                });
        });
    }
}
```

### 34. Cashback & Loyalty Tiers (`VaultCashbackLoyaltyAPI`)

```java
import fr.skynex.vaultx.util.VaultXHook;
import org.bukkit.entity.Player;

public class LoyaltyExample {

    public void rewardPurchase(Player player, double spent) {
        VaultXHook.getCashbackLoyaltyAPI().ifPresent(api -> {
            api.processPurchaseCashbackAsync(player, spent, "dollars", "tokens");
        });
    }
}
```

### 35. Anti-Dupe Money Flow Tracing & Rollback (`VaultRollbackAPI`)

```java
import fr.skynex.vaultx.util.VaultXHook;
import java.util.UUID;

public class AntiDupeTraceExample {

    public void traceAndFreeze(UUID suspectUuid) {
        VaultXHook.getRollbackAPI().ifPresent(api -> {
            // Trace outgoing transfers over the last 30 minutes up to 4 hops and freeze tainted accounts
            api.traceMoneyFlowAsync(suspectUuid, 1_800_000L, 4, true).thenAccept(trace -> {
                System.out.println("Tainted accounts frozen: " + trace.frozenCount());
            });
        });
    }
}
```

### 36. Player Corporations & Payrolls (`VaultCorporationAPI`)

```java
import fr.skynex.vaultx.util.VaultXHook;
import java.util.UUID;

public class CorporationExample {

    public void foundCompany(UUID ceoUuid) {
        VaultXHook.getCorporationAPI().ifPresent(api -> {
            api.createCorporationAsync(ceoUuid, "SkyNex Industries", "dollars");
        });
    }
}
```

---

## 🔌 PlaceholderAPI Placeholders

VaultX automatically registers official Placeholders when `PlaceholderAPI` is installed:

| Placeholder | Description | Example Output |
| :--- | :--- | :--- |
| `%vaultx_balance%` | Default currency balance | `1500.50` |
| `%vaultx_balance_formatted%` | Formatted default currency balance | `$1,500.50` |
| `%vaultx_balance_<currency>%` | Custom currency balance | `50.00` |
| `%vaultx_balance_formatted_<currency>%` | Formatted balance with symbol | `1,500.50 💎` |
| `%vaultx_symbol_<currency>%` | Configured currency symbol | `💎`, `🪙`, `$` |
| `%vaultx_multiplier_<currency>%` | Active event multiplier | `2.00` |
| `%vaultx_top_name_<rank>_<currency>%` | Leaderboard player name at rank (1-10) | `Notch` |
| `%vaultx_top_balance_<rank>_<currency>%` | Leaderboard balance at rank (1-10) | `1,000,000.00` |
| `%vaultx_dirty_money%` | Player dirty money balance | `250.00` |
| `%vaultx_stock_price_<commodity>%` | Real-time stock market price | `105.40` |

> **Tip:** All placeholders also accept the optional `eco_` prefix (e.g., `%vaultx_eco_balance%`).

---

## 📜 Skript Integration

When `Skript` is installed, VaultX automatically registers native multi-currency expressions (supporting `set`, `add`, `remove`, and `reset`):

```applescript
command /mycurrencies:
    trigger:
        send "Gems: %the gems balance of player%"
        send "Tokens: %player's tokens balance%"
        add 50 to player's gems balance
        remove 10 from the tokens balance of player
```


---

## 🛠️ Commands & Permissions

| Command | Description | Permission | Default Aliases |
| :--- | :--- | :--- | :--- |
| `/vaultx` | Main plugin command & admin controls | `vault.use` | `/vx` |
| `/vault-info` | Displays Vault & provider information | `vault.admin` | None |
| `/vault-convert` | Converts data from one economy provider to another | `vault.admin` | None |
| `/vaultx admin snapshot <create\|list\|rollback\|delete>` | Atomic snapshots & 1-click economy rollbacks | `vault.admin` | `/vx admin snapshot` |
| `/vaultx admin export <transactions\|audits> [player\|all] [csv\|json]` | Export transaction/security logs to CSV or JSON | `vault.admin` | `/vx admin export` |
| `/vaultx migrate <sqlite-to-mysql\|sqlite-to-postgres\|essentials\|playerpoints>` | Built-in economy & database migration assistant | `vault.admin` | `/vx import` |
| `/money` | View your balances across currencies | `vault.command.money` | `/balance`, `/bal` |
| `/pay <player> <amount> [currency]` | Pay another player (supports `10k`/`2.5m`/`1b`, confirmation prompt, cooldown & min/max limits) | `vault.command.pay` | None |
| `/paytoggle` | Block or allow incoming `/pay` transfers (SQL-persisted; also `/pay toggle`) | `vault.command.paytoggle` | `/togglepay` |
| `/baltop [currency] [page]` | View wealth leaderboard (Redis or SQL fallback without Redis) | `vault.top` | `/moneytop` |
| `/bank` | Manage shared group & town bank accounts | `vault.command.bank` | `/sharedbank` |
| `/loan` | Access bank loans, credit scores & repayments | `vault.command.loan` | `/loans` |
| `/mailbox` | Collect offline payments & mail notifications | `vault.command.mailbox` | `/mail` |
| `/escrow` | Initiate secure third-party player trades | `vault.command.escrow` | None |
| `/stocks` | View real-time commodities stock market | `vault.command.stocks` | `/stockmarket` |
| `/exchange` | Convert between custom currencies | `vault.convert` | `/forex`, `/convert` |
| `/eco <give\|take\|set> <player> <amount> [currency]` | Admin economy management (`currency` defaults to `default`) | `vault.admin` | `/economy` |
| `/eco <giveall\|takeall> <amount> [currency]` | Bulk give or take across all online players | `vault.admin` | `/vx admin giveall` |
| `/eco reset <player\|*> [currency] [confirm]` | Reset one player or all SQL balances to `economy.starting-balance` | `vault.admin` | `/vx admin reset` |
| `/check write <amount>` | Issue a physical bank check item | `vault.command.check` | `/cheque` |
| `/payday` | Claim periodic group salary allowance | `vault.command.payday` | `/salary` |
| `/transactions` | View personal transaction audit log | `vault.command.transactions` | `/tx`, `/history` |
| `/subscribe` | Manage recurring payments & rent | `vault.command.subscribe` | `/subscriptions` |
| `/dynamicpricing` | View dynamic price scaling & inflation | `vault.admin` | `/dp`, `/dynamic` |
| `/blackmarket` | Launder dirty money at the Black Market | `vault.command.blackmarket` | `/launder`, `/marchenoir` |
| `/discord` | Link your Minecraft account to Discord | `vault.command.discord` | `/linkdiscord` |
| `/auction` | Create, bid on, and browse live auctions | `vault.command.auction` | None |
| `/crypto` | Manage digital tokens & crypto wallets | `vault.command.crypto` | None |
| `/staking` | Stake currencies for time-locked interest | `vault.command.staking` | None |
| `/credit` | View credit score & overdraft limit | `vault.command.credit` | None |
| `/invoice <player> <amount> [currency]` | Send clickable player-to-player invoices | `vault.command.invoice` | `/request`, `/bill` |
| `/lottery [info\|buy\|draw]` | Enter the anti-inflation server lottery | `vault.command.lottery` | `/jackpot` |
| `/orderbook [list\|sell\|fill\|cancel]` | Trade currencies P2P with escrow protection | `vault.command.exchange` | `/p2pexchange`, `/exchangemarket` |
| `/gift <amount> [currency] [player]` | Create nominative or open physical gift packets | `vault.command.gift` | `/cadeau` |

**Additional Permissions:** `vault.command.exchange` (use `/vx exchange`), `vault.firewall.bypass` (bypass transaction firewall checks), `vault.admin.rollback` (execute anti-dupe money-flow rollbacks), `vault.pay.bypass-toggle` (pay players with `/paytoggle` disabled), `vault.pay.bypass-cooldown` (bypass `/pay` cooldown).

---

## 🛠️ Building from Source

To compile VaultX locally:

```bash
git clone https://github.com/Skytoone/VaultX.git
cd VaultX
mvn clean package
```

The output JARs will be generated under `VaultX-API/target/` and `VaultX-Core/target/`.

---

## 📄 License

VaultX is licensed under the standard GNU General Public License (GPLv3).
