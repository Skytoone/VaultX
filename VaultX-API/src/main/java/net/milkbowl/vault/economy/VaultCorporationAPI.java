package net.milkbowl.vault.economy;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Public API for player-owned Corporations / Companies with employees, automatic salaries,
 * corporate treasury, taxes, and wealth rankings.
 */
public interface VaultCorporationAPI {

    enum CorpRole {
        CEO,
        MANAGER,
        EMPLOYEE
    }

    record CorporationInfo(
            String corpId,
            String name,
            UUID ceoUuid,
            double treasuryBalance,
            String currency,
            double taxRatePercent,
            long createdAt,
            int memberCount
    ) {}

    record CorporationMember(
            String corpId,
            UUID playerUuid,
            CorpRole role,
            double salary,
            long joinedAt
    ) {}

    record CorpActionResult(
            boolean success,
            String message,
            String corpId
    ) {}

    CompletableFuture<CorpActionResult> createCorporationAsync(UUID ceoUuid, String name, String currency);

    CompletableFuture<CorpActionResult> disbandCorporationAsync(String corpId, UUID requesterUuid);

    CompletableFuture<CorpActionResult> hireEmployeeAsync(String corpId, UUID actorUuid, UUID targetUuid, double salary);

    CompletableFuture<CorpActionResult> fireEmployeeAsync(String corpId, UUID actorUuid, UUID targetUuid);

    CompletableFuture<CorpActionResult> setSalaryAsync(String corpId, UUID actorUuid, UUID targetUuid, double newSalary);

    CompletableFuture<CorpActionResult> depositTreasuryAsync(String corpId, UUID actorUuid, double amount);

    CompletableFuture<CorpActionResult> withdrawTreasuryAsync(String corpId, UUID actorUuid, double amount);

    CompletableFuture<Integer> processPayrollsAsync();

    CompletableFuture<CorporationInfo> getCorporationAsync(String corpIdOrName);

    CompletableFuture<List<CorporationMember>> getMembersAsync(String corpId);

    CompletableFuture<List<CorporationInfo>> getTopCorporationsAsync(int limit);

    CompletableFuture<CorporationInfo> getPlayerCorporationAsync(UUID playerUuid);
}
