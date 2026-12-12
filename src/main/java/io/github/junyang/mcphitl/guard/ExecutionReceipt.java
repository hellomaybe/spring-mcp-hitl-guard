package io.github.junyang.mcphitl.guard;

import io.github.junyang.mcphitl.settlement.SettlementRecord;
import java.time.Instant;

/**
 * Deterministic execution receipt returned after Phase-2 confirmation (and cached by idempotencyKey).
 */
public record ExecutionReceipt(
        String receiptId,
        String idempotencyKey,
        String toolName,
        String actorId,
        String tenantId,
        boolean idempotentReplay,
        Instant executedAt,
        SettlementRecord updatedRecord) {}
