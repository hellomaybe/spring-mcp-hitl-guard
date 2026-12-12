package io.github.junyang.mcphitl.guard;

import java.time.Instant;
import java.util.Map;

/**
 * Phase-1 immutable preview artifact frozen before any business write occurs.
 */
public record FrozenWritePreview(
        String confirmationToken,
        String actorId,
        String tenantId,
        String toolName,
        String targetId,
        long expectedVersion,
        String payloadSha256,
        Map<String, String> frozenParameters,
        String humanReadableSummary,
        Instant createdAt,
        Instant expiresAt) {}
