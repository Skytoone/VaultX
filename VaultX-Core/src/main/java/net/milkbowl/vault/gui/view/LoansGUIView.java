package net.milkbowl.vault.gui.view;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import net.milkbowl.vault.redis.LocalFailoverManager;
import net.milkbowl.vault.model.LoanRecord;
import net.milkbowl.vault.util.FoliaScheduler;
import net.milkbowl.vault.util.VaultXGUI;
import net.milkbowl.vault.util.VaultXGUI.GUILoansHolder;
import net.milkbowl.vault.util.VaultXVisuals;

import static net.milkbowl.vault.gui.view.GUIHelper.*;

public class LoansGUIView {

    private static final int PAGE_SIZE = 14;
    private static final int PREV_SLOT = 29;
    private static final int NEXT_SLOT = 33;
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("dd/MM HH:mm").withZone(ZoneId.systemDefault());

    private final Plugin plugin;
    private final Map<UUID, Integer> playerPages = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Set<String> activeLoanRepayments = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public LoansGUIView(Plugin plugin) {
        this.plugin = plugin;
    }

    public void clearPlayer(UUID uuid) {
        playerPages.remove(uuid);
    }

    public void clearAll() {
        playerPages.clear();
        activeLoanRepayments.clear();
    }

    public void openLoans(Player player) {
        openLoans(player, 1);
    }

    public void openLoans(Player player, int page) {
        LocalFailoverManager fm = Vault.getFailoverManager();
        if (fm == null)
            return;

        FoliaScheduler.runAsync(plugin, () -> {
            List<LoanRecord> loans = fm.getLoansForPlayer(player.getUniqueId());
            double debt = fm.getPlayerDebt(player.getUniqueId());
            Economy econ = getEconomy();

            int totalPages = Math.max(1, (int) Math.ceil(loans.size() / (double) PAGE_SIZE));
            int safePage = Math.max(1, Math.min(page, totalPages));
            playerPages.put(player.getUniqueId(), safePage);
            int startIdx = (safePage - 1) * PAGE_SIZE;
            int endIdx = Math.min(loans.size(), startIdx + PAGE_SIZE);
            List<LoanRecord> pageSlice = startIdx < loans.size() ? loans.subList(startIdx, endIdx) : Collections.emptyList();

            FoliaScheduler.runEntitySync(plugin, player, () -> {
                if (!player.isOnline()) return;
                String baseTitle = getGuiTitle("loans", "§c§lYour Loans & Credits");
                String title = totalPages > 1 ? (baseTitle + " §7(" + safePage + "/" + totalPages + ")") : baseTitle;
                GUILoansHolder holder = new GUILoansHolder();
                Inventory inv = Bukkit.createInventory(holder, getGuiSize("loans", 36), title);

                int slot = 10;

                for (LoanRecord loan : pageSlice) {
                    if (slot > 16 && slot < 19)
                        slot = 19;
                    if (slot > 25)
                        break;

                    boolean active = loan.status.equalsIgnoreCase("ACTIVE");
                    String color = active ? "§a" : "§7";
                    String nextBillingStr = active ? DATE_FMT.format(Instant.ofEpochMilli(loan.nextBilling)) : "Expired/Paid";

                    Map<String, String> reps = new HashMap<>();
                    reps.put("%id%", loan.id);
                    reps.put("%bank%", loan.bankName.toUpperCase());
                    reps.put("%principal%", econ != null ? econ.format(loan.principal) : String.valueOf(loan.principal));
                    reps.put("%remaining%", econ != null ? econ.format(loan.remaining) : String.valueOf(loan.remaining));
                    reps.put("%interest%", (loan.interestRate * 100.0) + "%");
                    reps.put("%next%", nextBillingStr);
                    reps.put("%status%", loan.status);

                    String[] defLore = new String[] {
                        "§7Lending bank: §f" + loan.bankName.toUpperCase(),
                        "§7Borrowed amount: §a" + (econ != null ? econ.format(loan.principal) : loan.principal),
                        "§7Remaining to pay (with interest): " + color + (econ != null ? econ.format(loan.remaining) : loan.remaining),
                        "§7Interest rate: §f" + (loan.interestRate * 100.0) + "%",
                        "§7Next installment: §f" + nextBillingStr,
                        "§7Status: §f" + loan.status,
                        "",
                        "§e▶ Left Click: §fRepay 1 installment",
                        "§e▶ Shift + Click: §fRepay in full"
                    };

                    int itemSlot = slot++;
                    holder.putLoanId(itemSlot, loan.id);
                    inv.setItem(itemSlot, loadItem("loans.items.loan-entry", PAPER, 0, "§e§lLoan ID: " + loan.id, defLore, reps));
                }

                if (debt > 0.0) {
                    Map<String, String> reps = new HashMap<>();
                    reps.put("%debt%", econ != null ? econ.format(debt) : String.valueOf(debt));

                    String[] defLore = new String[] {
                        "§7Total pending debt: §e" + (econ != null ? econ.format(debt) : debt),
                        "§7This debt will be automatically deducted",
                        "§7from your next Payday salary."
                    };

                    inv.setItem(getSlot("loans.items.salary-garnishment", 32), loadItem("loans.items.salary-garnishment", BARRIER, 0, "§c§lSalary Garnishments", defLore, reps));
                }

                if (safePage > 1) {
                    inv.setItem(getPrevPageSlot(), getPrevPageItem(safePage - 1));
                }
                if (safePage < totalPages) {
                    inv.setItem(getNextPageSlot(), getNextPageItem(safePage + 1));
                }

                inv.setItem(getSlot("back-item", 31), loadItem("back-item", BARRIER, 0,
                        Vault.getMessage("gui.back", "&cBack"),
                        new String[]{Vault.getMessage("gui.back-lore", "&7Return to the dashboard")}, null));
                fillBorder(inv);
                player.openInventory(inv);
            });
        });
    }

    public void handleClick(Player player, int slot, InventoryClickEvent event, VaultXGUI gui) {
        handleClick(player, slot, event, null, gui);
    }

    public void handleClick(Player player, int slot, InventoryClickEvent event, GUILoansHolder holder, VaultXGUI gui) {
        if (slot == getSlot("back-item", 31)) {
            playerPages.remove(player.getUniqueId());
            gui.openDashboard(player);
            return;
        }
        int currentPage = playerPages.getOrDefault(player.getUniqueId(), 1);
        if (slot == getPrevPageSlot() && currentPage > 1) {
            openLoans(player, currentPage - 1);
            return;
        }
        if (slot == getNextPageSlot()) {
            openLoans(player, currentPage + 1);
            return;
        }

        LocalFailoverManager fm = Vault.getFailoverManager();
        Economy econ = getEconomy();
        if (fm == null || econ == null)
            return;

        ItemStack clickedItem = event.getCurrentItem();
        if (clickedItem == null || clickedItem.getType() != Material.PAPER)
            return;

        final boolean payFull = event.isShiftClick();
        final int clickedSlot = slot;
        final String boundLoanId = holder != null ? holder.getLoanId(slot) : null;
        String displayLoanId = null;
        if (boundLoanId == null && clickedItem.hasItemMeta() && clickedItem.getItemMeta().hasDisplayName()) {
            String display = ChatColor.stripColor(clickedItem.getItemMeta().getDisplayName());
            if (display.startsWith("Loan ID: ")) {
                displayLoanId = display.substring(9).trim();
            }
        }
        final String targetLoanId = boundLoanId != null ? boundLoanId : displayLoanId;

        FoliaScheduler.runAsync(plugin, () -> {
            List<LoanRecord> allLoans = fm.getLoansForPlayer(player.getUniqueId());
            LoanRecord active = null;

            if (targetLoanId != null) {
                for (LoanRecord lr : allLoans) {
                    if (lr.id.equalsIgnoreCase(targetLoanId) && lr.status.equalsIgnoreCase("ACTIVE")) {
                        active = lr;
                        break;
                    }
                }
            } else {
                int startIdx = (currentPage - 1) * PAGE_SIZE;
                int endIdx = Math.min(allLoans.size(), startIdx + PAGE_SIZE);
                List<LoanRecord> loans = startIdx < allLoans.size() ? allLoans.subList(startIdx, endIdx) : Collections.emptyList();
                int listSlot = 10;
                for (int i = 0; i < loans.size(); i++) {
                    if (listSlot > 16 && listSlot < 19) listSlot = 19;
                    if (listSlot > 25) break;
                    if (listSlot == clickedSlot) {
                        LoanRecord lr = loans.get(i);
                        if (lr.status.equalsIgnoreCase("ACTIVE")) {
                            active = lr;
                        }
                        break;
                    }
                    listSlot++;
                }
            }

            if (active == null)
                return;

            final LoanRecord finalActive = active;
            if (!activeLoanRepayments.add(finalActive.id)) {
                return;
            }

            FoliaScheduler.runEntitySync(plugin, player, () -> {
                boolean handedOffToAsync = false;
                try {
                    if (!player.isOnline()) {
                        return;
                    }
                    double repaymentAmount;
                    double installment = (finalActive.principal * (1.0 + finalActive.interestRate)) / 10.0;
                    if (payFull) {
                        repaymentAmount = finalActive.remaining;
                    } else {
                        repaymentAmount = Math.min(finalActive.remaining, installment);
                    }

                    double bal = econ.getBalance(player);
                    if (bal < repaymentAmount) {
                        player.sendMessage(Vault.getMessage("commands.loan.repay-insufficient", "§cYou do not have enough funds for this repayment (Requires: %amount%).")
                                .replace("%amount%", econ.format(repaymentAmount)));
                        VaultXVisuals.playFailureSound(player);
                        return;
                    }

                    final double finalRepaymentAmount = repaymentAmount;
                    EconomyResponse wRes = econ.withdrawPlayer(player, repaymentAmount);
                    if (wRes.transactionSuccess()) {
                        EconomyResponse bDep = econ.bankDeposit(finalActive.bankName, repaymentAmount);
                        boolean externalEcon = !(econ instanceof net.milkbowl.vault.economy.OptimizedEconomy);
                        double authoritativeBankBal = bDep != null ? bDep.balance : 0.0;
                        double newRemaining = Math.max(0.0, finalActive.remaining - repaymentAmount);
                        String newStatus = newRemaining <= 0.0 ? "PAID" : "ACTIVE";

                        handedOffToAsync = true;
                        FoliaScheduler.runAsync(plugin, () -> {
                            try {
                                if (externalEcon && bDep != null && bDep.transactionSuccess()) {
                                    fm.saveBankBalance(finalActive.bankName, authoritativeBankBal);
                                }
                                fm.updateLoanRemaining(finalActive.id, newRemaining, newStatus);
                                fm.savePlayerTransaction(player.getUniqueId(), "WITHDRAW_LOAN_REPAY", "default", finalRepaymentAmount,
                                        finalActive.bankName.toUpperCase());
                            } finally {
                                activeLoanRepayments.remove(finalActive.id);
                            }
                        });

                        player.sendMessage(Vault.getMessage("commands.loan.repay-success", "§a§l✔ §aRepayment of %amount% successfully made for the loan!")
                                .replace("%amount%", econ.format(repaymentAmount)));
                        openLoans(player);
                    } else {
                        player.sendMessage(Vault.getMessage("commands.loan.repay-failed", "§cTransaction failed: %error%")
                                .replace("%error%", wRes.errorMessage));
                        VaultXVisuals.playFailureSound(player);
                    }
                } finally {
                    if (!handedOffToAsync) {
                        activeLoanRepayments.remove(finalActive.id);
                    }
                }
            });
        });
    }
}
