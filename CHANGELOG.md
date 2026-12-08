# Changelog

Toutes les modifications notables de **VaultX** sont documentées dans ce fichier.

Le format est basé sur [Keep a Changelog](https://keepachangelog.com/fr/1.1.0/), et ce projet suit la gestion de version sémantique.

## [Unreleased]

### Ajouts — Indispensables Économie & QoL
- **`/baltop` et placeholders `top_*` / `rank` sans Redis** : repli asynchrone automatique sur le cache SQL local (`LocalFailoverManager.getLocalLeaderboard`) lorsque Redis est désactivé ou hors ligne, avec filtrage `baltop.excluded-accounts` partagé entre `/baltop` et PlaceholderAPI (`TopSubCommand`, `VaultPlaceholderExpansion`, `AccountRepository`).
- **Montants abrégés (`k`, `m`, `b`, `t`, `q`)** : prise en charge des notations compactes et séparateurs `_` (ex. `/pay Steve 10k`, `/eco give Steve 2.5m`, `/eco giveall 1b`) via `MoneyMath.parseAmount(...)` et `VaultXCommand`.
- **QoL `/pay` & `/paytoggle`** : ajout de `/paytoggle` (avec alias `/togglepay` et `/pay toggle`, persisté en SQL via `vaultx_pay_toggle`), confirmation obligatoire au-dessus de `pay.confirm-threshold` (`/pay confirm` / `/pay cancel`), limites `pay.min-amount` / `pay.max-amount` et cooldown anti-spam `pay.cooldown-seconds` (`PaySettingsManager`, `PayToggleSubCommand`, `PaySubCommand`).
- **Limites économiques & commandes admin de masse** :
  - Ajout de `economy.starting-balance` (solde de départ à la première connexion), `economy.max-balance` (plafond de solde) et `economy.min-balance` (découvert autorisé), configurables globalement ou par devise (`EconomyLimitsConfig`, `OptimizedEconomy`).
  - Devise désormais optionnelle (défaut `default`) sur `/eco give|take|set <joueur> <montant> [devise]`, et ajout des commandes `/eco giveall <montant> [devise]`, `/eco takeall <montant> [devise]` et `/eco reset <joueur|*> [devise] [confirm]` (`AdminSubCommand`, `AdminAccountHandler`, `AccountRepository`).

### Corrections — Sécurité, Concurrence & Performance (Audit)
- **Anti-duplication & Concurrence (`EscrowManager`, `StockExchangeManager`, `StocksGUIView`, `FailoverStorageRepository`)** :
  - Transition atomique des escrows (`UPDATE local_escrows SET status = ? WHERE id = ? AND status = ?`) via `transitionEscrowStatusAtomic`, et garde anti-concurrence `startingEscrows` sur `startEscrow`.
  - Verrouillage par commodité (`Semaphore`) et mises à jour atomiques SQL des parts d'actions (`addPlayerStockSharesAtomic` / `deductPlayerStockSharesAtomic`) sur `StockExchangeManager` et `StocksGUIView` (avec `try/finally` garanti et verrou par banque pour respecter le plafond de 100 actions).
  - Paiement des dividendes (`StockExchangeManager#payDividends`) désormais précédé du retrait bancaire effectif (avec remboursement automatique si un dépôt joueur échoue).
- **Sécurité & Cohérence des GUIs (`VaultXGUI`, `MailboxGUIView`, `EscrowGUIView`, `LoansGUIView`, `StocksGUIView`)** :
  - Interface unifiée `VaultXGuiHolder`, listeners en `EventPriority.HIGHEST`, cooldown anti-spam de 200 ms par joueur, liaison directe slot → ID dans les `InventoryHolder` paginés (évite les décalages lors d'une expiration/arrivée) et formatage de dates thread-safe via `DateTimeFormatter`.
- **Suppression des blocages Main Thread & Appels Bukkit Async** :
  - Persistance/publication asynchrone sur `ExchangeRateManager#saveRate` et `BlackMarketManager#saveDirtyBalance` ; ouverture asynchrone de `BlackMarketGUIView`.
  - Réservation SQL atomique asynchrone dans `MailboxManager#claimMailRecordAsync` et `claimAllMail` avant le passage sur le thread joueur, et correction des appels Bukkit async dans `EscrowManager` (`hasPermission`, `ConsoleSender`), `StocksGUIView` (`ItemMeta`, `bankBalance`) et `AdminStatsGUIView` (`bankBalance`).
- **Fuites mémoire (`DiscordManager`, `BankEconomyService`, `AuctionManager`, `StocksGUIView`, `LoansGUIView`, `VaultPlaceholderExpansion`)** :
  - Consommation atomique des codes Discord (`activeLinkCodes.remove`), plafonnement des caches (`linkedAccounts`, `bankBalances` sans mise en cache des banques inexistantes à `0.0`, `pendingClaimItems`), nettoyage complet des verrous GUI au quit/shutdown et ajout de `VaultPlaceholderExpansion#clearCaches()`.

## [1.1.8] - 2026-12-07

### Ajouts — Fonctionnalités In-Game
- **Factures joueur-à-joueur (`/invoice`, alias `/request`, `/bill`)** *(module `modules.invoices`, permission `vault.command.invoice`)* : permet d'envoyer, lister, payer ou refuser des demandes de paiement multi-devises (`InvoiceManager`).
- **Loterie anti-inflation (`/lottery [info|buy <count>|draw]`, alias `/jackpot`)** *(module `modules.lottery`, permission `vault.command.lottery`)* : tirages automatiques périodiques avec configuration du prix du ticket, de la devise, du nombre max de tickets et du pourcentage de taxe brûlée (`lottery.*` dans `VaultX-Core/src/main/resources/config.yml`).
- **Carnet d'ordres P2P (`/orderbook list|sell|fill|cancel`, alias `/p2pexchange`, `/exchangemarket`)** *(module `modules.orderbook`, permission `vault.command.exchange`)* : marché joueur-à-joueur pour échanger des devises entre elles (`CurrencyOrderBookManager`).
- **Paquets cadeaux physiques (`/gift <amount> [currency] [recipient] [note...]`, alias `/cadeau`)** *(module `modules.gifts`, permission `vault.command.gift`)* : création d'items cadeaux nominatifs ou ouverts échangeables en jeu (`GiftManager`).
- **Persistance SQL des nouveautés `1.1.8` (`CommunityEconomyRepository`)** : sauvegarde SQLite/MySQL/PostgreSQL des cadeaux non réclamés (`vaultx_gifts`), des ordres P2P ouverts (`vaultx_orderbook`) et de la cagnotte/tickets de loterie (`vaultx_lottery_tickets`) entre les redémarrages.
- **Rechargement à chaud (`/vx reload`, `/vx admin reload`)** : ajout de `ReloadSubCommand` et `Vault#reloadAll()` pour recharger `config.yml`, `lang/messages_*.yml`, `gui.yml`, `VaultXVisuals`, le pare-feu et les prix dynamiques sans redémarrer.
- **Traductions EN / FR complètes** : internationalisation des commandes `/invoice`, `/lottery`, `/orderbook`, `/gift`, de l'aide `/vx help` (`CommandHelpRenderer`) et de `LoginSummaryListener` dans `messages_en.yml` et `messages_fr.yml`.
- **Nouveaux placeholders PlaceholderAPI** : `%vaultx_lottery_pot%`, `%vaultx_lottery_pot_formatted%`, `%vaultx_lottery_tickets%`, `%vaultx_lottery_player_tickets%`, `%vaultx_invoices_pending%`, `%vaultx_orderbook_count%` et `%vaultx_rank%` / `%vaultx_rank_<currency>%`.
- **Résumé financier à la connexion (`LoginSummaryListener`)** : affiche automatiquement peu après la connexion les paiements en attente (`/mailbox`), factures impayées (`/invoice list`), dépôts de staking arrivés à maturité (`/staking`) et prêts actifs (`/loan`) *(configurable via `economy.login-summary`)*.

### Ajouts — VaultX-API & Développeurs
- **Nouveaux événements Bukkit** : `VaultAuctionEvent` (`CREATED`, `BID`, `CANCELLED`, `WON`), `VaultCheckEvent` (`ISSUED`, `REDEEMED`), `VaultCurrencyRegisterEvent`, `VaultRollbackEvent` et `VaultStakingEvent` (`STAKED`, `UNSTAKED`, `REWARD_CLAIMED`).
- **Types de transaction étendus** : ajout de `TRANSFER` et `SET` sur `VaultTransactionEvent` / `VaultPreTransactionEvent`, avec propagation de `targetPlayer` et `reason`.
- **Économie multi-devises & Async (`MultiCurrencyEconomy` / `VaultAsyncEconomy`)** :
  - Nouvelles surcharges acceptant directement un `UUID`.
  - Transferts atomiques `transferCurrency(...)` / `transferCurrencyAsync(...)` (avec remboursement automatique en cas d'échec du dépôt) et `setCurrencyBalance(...)` / `setCurrencyBalanceAsync(...)`.
- **Échange atomique (`CurrencyExchangeAPI`)** : ajout de `exchange(...)` et `exchangeAsync(...)` retournant un record `ExchangeResult`.
- **Registre de devises (`VaultCurrencyRegistry`)** : ajout de `isCurrencyRegistered(...)` et `getCurrencyInfo(...)` (`CurrencyInfo`).
- **Surcharges `UUID`** sur `VaultLeaderboardAPI` (`getPlayerRankAsync`) et `VaultLockAPI` (`executeWithLock`, `computeWithLock`).
- **`VaultTransactionBuilder`** : ajout de `.from(UUID)`, `.to(UUID)`, exécution synchrone `.execute()` avec verrou de compte, et délégation vers `VaultAsyncEconomy` (Virtual Threads) en mode async.
- **`VaultXHook` & `VaultXTestKit`** : nouveaux helpers (`isVaultXPresent()`, `getDefaultCurrency()`, `getRollbackAPI()`, `getCorporationAPI()`, `getVaultUnlockedEconomy()`) et mocks de test (`createMockAsyncEconomy(...)`, `createMockFormatAPI()`).
- **Tests & Documentation** : ajout de `DeveloperAPIEnhancementsTest`, `InGameFeaturesTest`, `PerformanceOptimizationsTest` et `ProductionFeaturesTest`, et enrichissement du `README.md` (exemples API + guide de migration rapide).

### Améliorations & Build
- **Détection du plugin appelant (`TransactionExecutorService`)** : migration de `Thread.getStackTrace()` vers `StackWalker` + `JavaPlugin.getProvidingPlugin(...)`, et contournement de `StackWalker` par défaut sur le hot-path lorsqu'aucun listener `VaultTransactionEvent` ni le mode debug ne sont actifs *(configurable via `advanced.resolve-caller-plugin`)*.
- **Notifications & Réflexion (`VaultXVisuals`, `GiftManager`)** : mise en cache des handles de réflexion Bungee/NMS/PDC et des paramètres `visuals.*` (avec rafraîchissement sur `reloadConfig()`), court-circuit avant `FoliaScheduler.runEntitySync` lorsque les notifications sont désactivées, et fast-path sur `PlayerInteractEvent` pour ignorer les items non-coffres.
- **Cache & Warm-up (`BalanceCacheManager`)** : chargement batch des devises au `warmCache` (`getAllCustomCurrencyBalances` via `HGETALL` Redis ou requête SQL unique) sans duplication dans `offlineBalanceCache`, et éviction bornée progressive du cache offline/négatif.
- **Loterie & Factures (`LotteryManager`, `InvoiceManager`)** : tirage pondéré sans allocation mémoire (dépôt et broadcast exécutés hors verrou) et indexation `O(1)` des factures par destinataire avec nettoyage paresseux.
- **Cache UUID & Placeholders (`UUIDCache`, `VaultPlaceholderExpansion`)** : déduplication des requêtes async concurrentes (`inFlightUuidLookups` / `inFlightNameLookups`), suppression du cache redondant `uuidStringCache` et remplacement des `String.format` restants par des `ThreadLocal<DecimalFormat>`.
- **Listeners, Délégation & SQLite (`PhysicalEconomyListener`, `CurrencyService`, `DatabaseConnectionManager`)** : évitement de `block.getState()` et de la réflexion sur les interactions hors-panneaux/chèques, mise en cache via `ClassValue` des méthodes de delegates tiers dans `CurrencyService` (avec formatage court compatible valeurs négatives), et application des PRAGMAs SQLite (`WAL`, `synchronous=NORMAL`, `temp_store=MEMORY`, `cache_size=-8000`) à toutes les connexions du pool HikariCP.
- **Gestion de la mémoire** : ajout d'un plafond de cache (5 000 entrées) avec éviction des joueurs hors-ligne dans `CreditManager` et `CryptoManager`.
- **Packaging, Tests & CI** : suppression du `maven-shade-plugin` sur `VaultX-API`, mise à jour de Mockito (`5.17.0`) et ByteBuddy (`1.17.5`), ajout de `PerformanceOptimizationsTest`, et correction du workflow GitHub Actions (`.github/workflows/build.yml` → `mvn -B clean package` et `VaultX-Core/target/VaultX.jar`).

### Corrections
- **Synchronisation Redis (`RedisSyncQueueService`)** : normalisation en minuscules de la casse des devises avant mise en file/flush, remplacement atomique des tâches debounce sans perte de mise à jour, et vérification de l'état en ligne réel au moment de l'envoi.
- **Économie multi-devises & Précision (`OptimizedEconomy`, `BalanceCacheManager`)** : lecture autoritaire du stockage sous verrou pour les devises custom natives (évite les *lost updates*), alignement de `has()` / `hasCurrency()` sur `MoneyMath.compare`, et exécution de l'auto-conversion hors du verrou de devise pour éviter tout verrou imbriqué.
- **Verrous de transfert (`StripedLock`, `TransactionExecutorService`)** : correction d'un risque de deadlock AB-BA lors des transferts concurrents en acquérant les verrous locaux par ordre croissant d'index de stripe.
- **Fuites mémoire & Cycle de vie (`ServiceRegistry`, `Vault`, `BlackMarketManager`, `CurrencyService`)** : nettoyage et remise à `null` de `invoiceManager`, `lotteryManager`, `currencyOrderBookManager` et `giftManager` dans `ServiceRegistry.shutdownAll()` ; ignore des connexions refusées dans `AsyncPlayerPreLoginEvent` ; éviction de `loyaltyCache` (`AdvancedBankingService`) au quit ; plafonnement de `Vault.dynamicTaxCache` (256) et `BlackMarketManager.dirtyBalances` (5 000) ; et remplacement du `ThreadLocal` d'instance de `CurrencyService` par un `ThreadLocal` statique indexé par configuration.
- **VaultUnlocked v2 (`VaultUnlockedEconomyAdapter`)** : nettoyage des permissions de comptes partagés lors de `deleteAccount(...)` et suppression atomique des entrées vides via `computeIfPresent`.
- **Cycle de vie & Ressources (`Vault.java`)** : arrêt propre du scheduler de loterie et vidage de `dynamicTaxCache` au disable, fermeture systématique des `InputStream` de fichiers de langue (`try-with-resources`), passage de la version Maven à `1.1.8`, résolution non-bloquante des destinataires hors-ligne dans `GiftSubCommand` (`resolvePlayerFast`) et affichage de la devise à l'ouverture d'un cadeau (`GiftManager`).
