package io.github.junyang.mcphitl.settlement;

import java.math.BigDecimal;
import java.time.Instant;

public record SettlementRecord(
        String id,
        String tenantId,
        String supplierName,
        BigDecimal amountEur,
        SettlementStatus status,
        long version,
        String note,
        Instant updatedAt) {}
