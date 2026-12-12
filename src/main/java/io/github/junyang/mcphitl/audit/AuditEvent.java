package io.github.junyang.mcphitl.audit;

import java.time.Instant;

public record AuditEvent(
        String eventId,
        Instant timestamp,
        String tenantId,
        String actorId,
        String eventType,
        String toolName,
        String targetId,
        String outcome,
        String detail) {}
