package net.milkbowl.vault.economy;

import net.milkbowl.vault.redis.LocalFailoverManager;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.function.BiFunction;

public class AuctionManager implements Listener, VaultAuctionAPI {

    private static final int MAX_PENDING_CLAIM_PLAYERS = 2000;
    private final Plugin plugin;
    private final Map<String, VaultAuctionAPI.AuctionListing> activeAuctions = new ConcurrentHashMap<>();
    private final Map<UUID, List<ItemStack>> pendingClaimItems = new ConcurrentHashMap<>();
    private org.bukkit.scheduler.BukkitTask expirationTask;

    public AuctionManager(Plugin plugin) {
        this.plugin = plugin;
        if (plugin != null) {
            Bukkit.getPluginManager().registerEvents(this, plugin);
            int intervalSec = plugin.getConfig().getInt("auctions.check-interval-seconds", 30);
            long ticks = Math.max(10, intervalSec * 20L);
            this.expirationTask = net.milkbowl.vault.util.FoliaScheduler.runTimerAsync(plugin, this::processExpiredAuctions, ticks, ticks);
        }
        loadAllFromDb();
    }

    public Plugin getPlugin() {
        return plugin;
    }

    public void loadAllFromDb() {
        LocalFailoverManager failover = LocalFailoverManager.getInstance();
        if (failover != null) {
            Map<String, VaultAuctionAPI.AuctionListing> loaded = failover.loadAllAuctions();
            for (Map.Entry<String, VaultAuctionAPI.AuctionListing> entry : loaded.entrySet()) {
                if (entry.getValue() != null && !entry.getValue().isClosed()) {
                    activeAuctions.put(entry.getKey(), entry.getValue());
                }
            }
        }
    }

    private void processExpiredAuctions() {
        long now = System.currentTimeMillis();
        for (VaultAuctionAPI.AuctionListing listing : activeAuctions.values()) {
            if (!listing.isClosed() && now >= listing.expiresAtMs()) {
                settleAuctionAsync(listing.auctionId(), (p, c, amt) -> {
                    var econ = getPrimaryEconomy();
                    return econ != null ? econ.depositCurrencyPlayer(p, c, amt) : new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "No economy provider");
                }, null);
            }
        }
    }

    private void giveOrDropItem(UUID targetUuid, ItemStack item) {
        if (targetUuid == null || item == null) return;
        Player onlinePlayer = Bukkit.getPlayer(targetUuid);
        if (onlinePlayer != null && onlinePlayer.isOnline() && plugin != null) {
            net.milkbowl.vault.util.FoliaScheduler.runEntitySync(plugin, onlinePlayer, () -> {
                Map<Integer, ItemStack> leftover = onlinePlayer.getInventory().addItem(item.clone());
                for (ItemStack remaining : leftover.values()) {
                    onlinePlayer.getWorld().dropItemNaturally(onlinePlayer.getLocation(), remaining);
                }
            });
        } else {
            LocalFailoverManager failover = LocalFailoverManager.getInstance();
            synchronized (pendingClaimItems) {
                if (failover != null && pendingClaimItems.size() >= MAX_PENDING_CLAIM_PLAYERS
                        && !pendingClaimItems.containsKey(targetUuid)) {
                    int toRemove = Math.max(1, MAX_PENDING_CLAIM_PLAYERS / 4);
                    var it = pendingClaimItems.keySet().iterator();
                    while (it.hasNext() && toRemove > 0) {
                        it.next();
                        it.remove();
                        toRemove--;
                    }
                }
                pendingClaimItems.computeIfAbsent(targetUuid, k -> new java.util.concurrent.CopyOnWriteArrayList<>()).add(item.clone());
            }
            if (failover != null) {
                net.milkbowl.vault.util.FoliaScheduler.runAsync(plugin, () -> {
                    failover.savePendingAuctionItem(targetUuid, item);
                });
            }
        }
    }

    private final java.util.Set<UUID> deliveringPlayers = ConcurrentHashMap.newKeySet();

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        if (!deliveringPlayers.add(uuid)) {
            return;
        }
        List<ItemStack> memItems;
        synchronized (pendingClaimItems) {
            memItems = pendingClaimItems.remove(uuid);
        }
        if (memItems != null && !memItems.isEmpty()) {
            deliverAuctionItems(player, uuid, memItems);
            return;
        }
        LocalFailoverManager failover = LocalFailoverManager.getInstance();
        if (failover != null && plugin != null) {
            // Query only this player's pending items asynchronously (never block main thread!)
            net.milkbowl.vault.util.FoliaScheduler.runAsync(plugin, () -> {
                try {
                    List<ItemStack> dbItems = failover.loadPendingAuctionItemsForPlayer(uuid);
                    if (dbItems != null && !dbItems.isEmpty() && player.isOnline()) {
                        deliverAuctionItems(player, uuid, dbItems);
                    } else {
                        deliveringPlayers.remove(uuid);
                    }
                } catch (Exception e) {
                    deliveringPlayers.remove(uuid);
                }
            });
        } else {
            deliveringPlayers.remove(uuid);
        }
    }

    private void deliverAuctionItems(Player player, UUID uuid, List<ItemStack> deliverItems) {
        net.milkbowl.vault.util.FoliaScheduler.runEntitySync(plugin, player, () -> {
            try {
                if (!player.isOnline()) {
                    // Player disconnected before delivery: restore in memory so nothing is lost
                    synchronized (pendingClaimItems) {
                        pendingClaimItems.computeIfAbsent(uuid, k -> new java.util.concurrent.CopyOnWriteArrayList<>()).addAll(deliverItems);
                    }
                    return;
                }
                for (ItemStack item : deliverItems) {
                    Map<Integer, ItemStack> leftover = player.getInventory().addItem(item.clone());
                    for (ItemStack remaining : leftover.values()) {
                        player.getWorld().dropItemNaturally(player.getLocation(), remaining);
                    }
                }
                player.sendMessage(net.milkbowl.vault.Vault.getMessage("auctions.items-claimed",
                        "&a&l[Auction] &aYou received &e%count% &aitem(s) from auction claims!")
                        .replace("%count%", String.valueOf(deliverItems.size())));
                // Delete from DB ONLY after confirmed delivery to online player
                LocalFailoverManager failover = LocalFailoverManager.getInstance();
                if (failover != null) {
                    net.milkbowl.vault.util.FoliaScheduler.runAsync(plugin, () -> failover.deletePendingAuctionItems(uuid));
                }
            } finally {
                deliveringPlayers.remove(uuid);
            }
        });
    }

    public CompletableFuture<VaultAuctionAPI.AuctionListing> createAuctionAsync(
            OfflinePlayer seller, ItemStack item, String currency, double startingPrice, long durationMinutes, ExecutorService executor) {
        java.util.function.Supplier<VaultAuctionAPI.AuctionListing> supplier = () -> {
            long maxMinutes = plugin != null ? plugin.getConfig().getLong("auctions.max-duration-minutes", 10080L) : 10080L;
            if (maxMinutes <= 0L || maxMinutes > 525_600L) {
                maxMinutes = 10080L;
            }
            if (seller == null || item == null || !net.milkbowl.vault.util.MoneyMath.isValidPositive(startingPrice)
                    || durationMinutes <= 0L || durationMinutes > maxMinutes) {
                return null;
            }
            String auctionId = "auc_" + UUID.randomUUID().toString().substring(0, 8);
            long now = System.currentTimeMillis();
            long durationMs = Math.multiplyExact(durationMinutes, 60_000L);
            long expiresAt = now + durationMs;
            VaultAuctionAPI.AuctionListing listing = new VaultAuctionAPI.AuctionListing(
                    auctionId, seller.getUniqueId(), item.clone(),
                    (currency == null || currency.trim().isEmpty()) ? "default" : currency.trim().toLowerCase(),
                    startingPrice, startingPrice, null, durationMs, expiresAt, false
            );
            activeAuctions.put(auctionId, listing);

            LocalFailoverManager failover = LocalFailoverManager.getInstance();
            if (failover != null) {
                failover.saveAuction(listing);
            }
            fireAuctionEvent(auctionId, seller.getUniqueId(), startingPrice, listing.currency(), net.milkbowl.vault.economy.events.VaultAuctionEvent.Action.CREATED);
            return listing;
        };
        return executor != null ? CompletableFuture.supplyAsync(supplier, executor) : CompletableFuture.supplyAsync(supplier);
    }

    public CompletableFuture<EconomyResponse> placeBidAsync(
            OfflinePlayer bidder, String auctionId, double bidAmount,
            BiFunction<OfflinePlayer, String, Double> getBalFunc,
            TriFunction<OfflinePlayer, String, Double, EconomyResponse> withdrawFunc,
            TriFunction<OfflinePlayer, String, Double, EconomyResponse> depositFunc,
            ExecutorService executor) {
        java.util.function.Supplier<EconomyResponse> supplier = () -> {
            if (bidder == null || auctionId == null || !net.milkbowl.vault.util.MoneyMath.isValidPositive(bidAmount)) {
                return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Invalid bidder or auctionId");
            }
            synchronized (activeAuctions) {
                VaultAuctionAPI.AuctionListing listing = activeAuctions.get(auctionId);
                if (listing == null || listing.isClosed() || System.currentTimeMillis() > listing.expiresAtMs()) {
                    return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Auction closed or expired");
                }
                if (listing.sellerUuid().equals(bidder.getUniqueId())) {
                    return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "You cannot bid on your own auction");
                }
                if (bidAmount <= listing.currentBid()) {
                    return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Bid amount must be higher than current bid");
                }
                EconomyResponse res = withdrawFunc.apply(bidder, listing.currency(), bidAmount);
                if (!res.transactionSuccess()) return res;

                if (listing.highestBidderUuid() != null) {
                    OfflinePlayer previousBidder = null;
                    String prevName = net.milkbowl.vault.util.UUIDCache.getName(listing.highestBidderUuid());
                    if (prevName != null) {
                        previousBidder = net.milkbowl.vault.util.UUIDCache.getOfflinePlayerFast(prevName);
                    }
                    if (previousBidder == null) {
                        previousBidder = org.bukkit.Bukkit.getOfflinePlayer(listing.highestBidderUuid());
                    }
                    if (depositFunc != null && previousBidder != null) {
                        depositFunc.apply(previousBidder, listing.currency(), listing.currentBid());
                    }
                }

                VaultAuctionAPI.AuctionListing updated = new VaultAuctionAPI.AuctionListing(
                        listing.auctionId(), listing.sellerUuid(), listing.item(), listing.currency(),
                        listing.startingPrice(), bidAmount, bidder.getUniqueId(), listing.durationMs(), listing.expiresAtMs(), false
                );
                activeAuctions.put(auctionId, updated);

                LocalFailoverManager failover = LocalFailoverManager.getInstance();
                if (failover != null) {
                    failover.saveAuction(updated);
                }
                fireAuctionEvent(auctionId, bidder.getUniqueId(), bidAmount, listing.currency(), net.milkbowl.vault.economy.events.VaultAuctionEvent.Action.BID);
                return new EconomyResponse(bidAmount, getBalFunc.apply(bidder, listing.currency()), EconomyResponse.ResponseType.SUCCESS, "Bid placed successfully");
            }
        };
        return executor != null ? CompletableFuture.supplyAsync(supplier, executor) : CompletableFuture.supplyAsync(supplier);
    }

    public CompletableFuture<EconomyResponse> cancelAuctionAsync(OfflinePlayer seller, String auctionId, ExecutorService executor) {
        java.util.function.Supplier<EconomyResponse> supplier = () -> {
            if (seller == null || auctionId == null) {
                return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Invalid arguments");
            }
            VaultAuctionAPI.AuctionListing removedListing;
            synchronized (activeAuctions) {
                VaultAuctionAPI.AuctionListing listing = activeAuctions.get(auctionId);
                if (listing == null || !listing.sellerUuid().equals(seller.getUniqueId())) {
                    return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Auction not found or unauthorized");
                }
                if (listing.isClosed() || System.currentTimeMillis() >= listing.expiresAtMs()) {
                    return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Auction is already closed or expired");
                }
                if (listing.highestBidderUuid() != null) {
                    return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Cannot cancel auction with active bids");
                }
                removedListing = activeAuctions.remove(auctionId);
                if (removedListing == null) {
                    return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Auction already cancelled");
                }
            }

            LocalFailoverManager failover = LocalFailoverManager.getInstance();
            if (failover != null) {
                failover.deleteAuction(auctionId);
            }

            // Return item to seller exactly once
            giveOrDropItem(removedListing.sellerUuid(), removedListing.item());
            fireAuctionEvent(auctionId, seller.getUniqueId(), removedListing.currentBid(), removedListing.currency(), net.milkbowl.vault.economy.events.VaultAuctionEvent.Action.CANCELLED);

            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.SUCCESS, "Auction cancelled and item returned");
        };
        return executor != null ? CompletableFuture.supplyAsync(supplier, executor) : CompletableFuture.supplyAsync(supplier);
    }

    public CompletableFuture<List<VaultAuctionAPI.AuctionListing>> getActiveAuctionsAsync(ExecutorService executor) {
        java.util.function.Supplier<List<VaultAuctionAPI.AuctionListing>> supplier = () -> {
            long now = System.currentTimeMillis();
            return activeAuctions.values().stream()
                    .filter(a -> !a.isClosed() && a.expiresAtMs() > now)
                    .toList();
        };
        return executor != null ? CompletableFuture.supplyAsync(supplier, executor) : CompletableFuture.supplyAsync(supplier);
    }

    public CompletableFuture<Boolean> settleAuctionAsync(
            String auctionId,
            TriFunction<OfflinePlayer, String, Double, EconomyResponse> depositFunc,
            ExecutorService executor) {
        java.util.function.Supplier<Boolean> supplier = () -> {
            synchronized (activeAuctions) {
                VaultAuctionAPI.AuctionListing listing = activeAuctions.get(auctionId);
                if (listing == null || listing.isClosed()) return false;

                long now = System.currentTimeMillis();
                if (now < listing.expiresAtMs()) return false;

                VaultAuctionAPI.AuctionListing closedListing = new VaultAuctionAPI.AuctionListing(
                        listing.auctionId(), listing.sellerUuid(), listing.item(), listing.currency(),
                        listing.startingPrice(), listing.currentBid(), listing.highestBidderUuid(), listing.durationMs(), listing.expiresAtMs(), true
                );
                // Evict closed auction (and its full ItemStack NBT) from RAM immediately after persisting to DB
                activeAuctions.remove(auctionId);

                LocalFailoverManager failover = LocalFailoverManager.getInstance();
                if (failover != null) {
                    failover.saveAuction(closedListing);
                }

                if (listing.highestBidderUuid() != null) {
                    OfflinePlayer seller = net.milkbowl.vault.util.UUIDCache.getOfflinePlayerFast(
                            net.milkbowl.vault.util.UUIDCache.getName(listing.sellerUuid()));
                    if (seller == null) seller = org.bukkit.Bukkit.getOfflinePlayer(listing.sellerUuid());
                    if (depositFunc != null) {
                        depositFunc.apply(seller, listing.currency(), listing.currentBid());
                    }
                    if (net.milkbowl.vault.Vault.getMailboxManager() != null) {
                        net.milkbowl.vault.Vault.getMailboxManager().sendOfflineMail(
                                listing.sellerUuid(), "Auction House",
                                "Your auction for " + listing.item().getType() + " ended. Payout: " + listing.currentBid() + " " + listing.currency(),
                                0.0, listing.currency()
                        );
                    }
                    // Deliver item to winning bidder
                    giveOrDropItem(listing.highestBidderUuid(), listing.item());
                    fireAuctionEvent(auctionId, listing.highestBidderUuid(), listing.currentBid(), listing.currency(), net.milkbowl.vault.economy.events.VaultAuctionEvent.Action.WON);
                } else {
                    if (net.milkbowl.vault.Vault.getMailboxManager() != null) {
                        net.milkbowl.vault.Vault.getMailboxManager().sendOfflineMail(
                                listing.sellerUuid(), "Auction House",
                                "Your auction for " + listing.item().getType() + " expired with no bids. Item returned.",
                                0.0, listing.currency()
                        );
                    }
                    // Return item to seller if no bids
                    giveOrDropItem(listing.sellerUuid(), listing.item());
                }
                return true;
            }
        };
        return executor != null ? CompletableFuture.supplyAsync(supplier, executor) : CompletableFuture.supplyAsync(supplier);
    }

    public void saveAllAndClear() {
        if (expirationTask != null) {
            try {
                expirationTask.cancel();
            } catch (Exception ignored) {}
            expirationTask = null;
        }
        try {
            org.bukkit.event.HandlerList.unregisterAll(this);
        } catch (Exception ignored) {}
        LocalFailoverManager failover = LocalFailoverManager.getInstance();
        if (failover != null) {
            for (VaultAuctionAPI.AuctionListing listing : activeAuctions.values()) {
                failover.saveAuction(listing);
            }
        }
        activeAuctions.clear();
        pendingClaimItems.clear();
    }

    @Override
    public CompletableFuture<VaultAuctionAPI.AuctionListing> createAuctionAsync(OfflinePlayer seller, ItemStack item, String currency, double startingPrice, long durationMinutes) {
        return createAuctionAsync(seller, item, currency, startingPrice, durationMinutes, null);
    }

    private MultiCurrencyEconomy getPrimaryEconomy() {
        return net.milkbowl.vault.Vault.getPrimaryEconomy();
    }

    @Override
    public CompletableFuture<EconomyResponse> placeBidAsync(OfflinePlayer bidder, String auctionId, double bidAmount) {
        return placeBidAsync(bidder, auctionId, bidAmount, (p, c) -> {
            var econ = getPrimaryEconomy();
            return econ != null ? econ.getCurrencyBalance(p, c) : 0.0;
        }, (p, c, amt) -> {
            var econ = getPrimaryEconomy();
            return econ != null ? econ.withdrawCurrencyPlayer(p, c, amt) : new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "No economy provider");
        }, (p, c, amt) -> {
            var econ = getPrimaryEconomy();
            return econ != null ? econ.depositCurrencyPlayer(p, c, amt) : new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "No economy provider");
        }, null);
    }

    @Override
    public CompletableFuture<EconomyResponse> cancelAuctionAsync(OfflinePlayer seller, String auctionId) {
        return cancelAuctionAsync(seller, auctionId, null);
    }

    @Override
    public CompletableFuture<List<VaultAuctionAPI.AuctionListing>> getActiveAuctionsAsync() {
        return getActiveAuctionsAsync((ExecutorService) null);
    }

    @FunctionalInterface
    public interface TriFunction<A, B, C, R> {
        R apply(A a, B b, C c);
    }

    private void fireAuctionEvent(String auctionId, UUID actorUuid, double amount, String currency,
                                  net.milkbowl.vault.economy.events.VaultAuctionEvent.Action action) {
        try {
            if (org.bukkit.Bukkit.getServer() != null && org.bukkit.Bukkit.getPluginManager() != null) {
                org.bukkit.Bukkit.getPluginManager().callEvent(
                        new net.milkbowl.vault.economy.events.VaultAuctionEvent(auctionId, actorUuid, amount, currency, action));
            }
        } catch (Throwable ignored) {
        }
    }
}

