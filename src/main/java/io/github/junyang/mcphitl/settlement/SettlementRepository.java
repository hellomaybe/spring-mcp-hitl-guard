package io.github.junyang.mcphitl.settlement;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Repository;

/**
 * In-memory tenant-scoped settlement store with strict optimistic version verification.
 * Replace with Spring Data JPA (@Version) or MyBatis-Plus (@Version) in production.
 */
@Repository
public class SettlementRepository {

    private final Map<String, SettlementRecord> store = new ConcurrentHashMap<>();

    public SettlementRepository() {
        resetDefaults();
    }

    public final void resetDefaults() {
        store.clear();
        saveNew(new SettlementRecord(
                "SET-2026-001",
                "tenant-de-01",
                "Rheinland MedTech GmbH",
                new BigDecimal("14850.00"),
                SettlementStatus.DRAFT,
                1L,
                "Q4 field operations batch",
                Instant.parse("2026-12-01T09:00:00Z")));
        saveNew(new SettlementRecord(
                "SET-2026-002",
                "tenant-de-01",
                "Bavaria Logistics Systems GmbH",
                new BigDecimal("6200.00"),
                SettlementStatus.APPROVED,
                2L,
                "Approved awaiting SEPA transfer",
                Instant.parse("2026-12-05T14:30:00Z")));
        saveNew(new SettlementRecord(
                "SET-2026-999",
                "tenant-de-02",
                "Nordic CleanEnergy GmbH",
                new BigDecimal("29500.00"),
                SettlementStatus.DRAFT,
                1L,
                "Isolated tenant record",
                Instant.parse("2026-12-08T11:15:00Z")));
    }

    public void saveNew(SettlementRecord record) {
        store.put(record.id(), record);
    }

    public Optional<SettlementRecord> findById(String id) {
        return Optional.ofNullable(store.get(id));
    }

    public List<SettlementRecord> findAllByTenant(String tenantId) {
        return store.values().stream()
                .filter(r -> r.tenantId().equals(tenantId))
                .sorted(java.util.Comparator.comparing(SettlementRecord::id))
                .toList();
    }

    /**
     * Atomic compare-and-swap update enforcing optimistic concurrency control.
     */
    public synchronized Optional<SettlementRecord> compareAndUpdate(
            String id,
            long expectedVersion,
            SettlementRecord nextState) {
        SettlementRecord current = store.get(id);
        if (current == null || current.version() != expectedVersion) {
            return Optional.empty();
        }
        store.put(id, nextState);
        return Optional.of(nextState);
    }
}
