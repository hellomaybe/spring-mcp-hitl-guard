package io.github.junyang.mcphitl.guard;

import io.github.junyang.mcphitl.audit.AuditLogService;
import io.github.junyang.mcphitl.mcp.McpToolDefinition;
import io.github.junyang.mcphitl.mcp.McpToolRegistry;
import io.github.junyang.mcphitl.security.AuthenticatedActor;
import io.github.junyang.mcphitl.security.PermissionDirectory;
import io.github.junyang.mcphitl.settlement.SettlementRecord;
import io.github.junyang.mcphitl.settlement.SettlementRepository;
import io.github.junyang.mcphitl.settlement.SettlementStatus;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Core two-phase Human-in-the-Loop (HITL) execution guard for enterprise AI/MCP backends.
 *
 * <p>Guarantees:
 * <ol>
 *   <li>LLMs cannot execute business writes directly—Phase 1 only freezes a signed preview.</li>
 *   <li>Confirmation tokens are single-use, time-bounded, and bound to actor + tenant + tool + version + payload hash.</li>
 *   <li>Live RBAC permissions and tenant ownership are revalidated at Phase 2 confirmation time.</li>
 *   <li>Optimistic version locking blocks silent overwrites under concurrent edits.</li>
 *   <li>Idempotency keys make network retries safe without double financial mutations.</li>
 * </ol>
 */
@Service
public class HitlWriteGuardService {

    private final McpToolRegistry toolRegistry;
    private final SettlementRepository settlementRepository;
    private final PermissionDirectory permissionDirectory;
    private final AuditLogService auditLogService;
    private final Clock clock;
    private final Duration previewTtl;
    private final SecureRandom secureRandom = new SecureRandom();

    private final Map<String, FrozenWritePreview> previews = new ConcurrentHashMap<>();
    private final Set<String> consumedTokens = ConcurrentHashMap.newKeySet();
    private final Map<String, ExecutionReceipt> idempotencyReceipts = new ConcurrentHashMap<>();

    public HitlWriteGuardService(
            McpToolRegistry toolRegistry,
            SettlementRepository settlementRepository,
            PermissionDirectory permissionDirectory,
            AuditLogService auditLogService,
            Clock clock,
            @Value("${hitl.preview-ttl-seconds:300}") long previewTtlSeconds) {
        this.toolRegistry = toolRegistry;
        this.settlementRepository = settlementRepository;
        this.permissionDirectory = permissionDirectory;
        this.auditLogService = auditLogService;
        this.clock = clock;
        this.previewTtl = Duration.ofSeconds(previewTtlSeconds);
    }

    /**
     * Phase 1: Validate authority, tenant ownership, state transition, and freeze a read-only preview.
     */
    public FrozenWritePreview createPreview(
            AuthenticatedActor actor,
            String toolName,
            String settlementId,
            long expectedVersion,
            String detailNote) {

        McpToolDefinition tool = requireMutatingTool(actor, toolName);
        SettlementRecord current = loadAuthorizedSettlement(actor, toolName, settlementId);

        if (current.version() != expectedVersion) {
            auditLogService.record(
                    actor.tenantId(), actor.actorId(), "PREVIEW_REJECTED", toolName, settlementId,
                    "CONFLICT", "Expected version " + expectedVersion + " did not match current version " + current.version());
            throw new GuardException(
                    HttpStatus.CONFLICT,
                    "VERSION_MISMATCH",
                    "Record version changed before preview creation (expected " + expectedVersion
                            + ", current " + current.version() + ").");
        }

        validateStateTransition(actor, toolName, current);

        String normalizedNote = detailNote == null ? "" : detailNote.trim();
        Map<String, String> frozenParams = new TreeMap<>();
        frozenParams.put("settlementId", settlementId);
        frozenParams.put("expectedVersion", String.valueOf(expectedVersion));
        frozenParams.put("detailNote", normalizedNote);

        String payloadHash = sha256Canonical(tool.name(), actor.tenantId(), actor.actorId(), frozenParams);
        String token = generateSecureToken();
        Instant now = clock.instant();
        Instant expiresAt = now.plus(previewTtl);

        String summary = buildSummary(tool.name(), current, normalizedNote);
        FrozenWritePreview preview = new FrozenWritePreview(
                token,
                actor.actorId(),
                actor.tenantId(),
                tool.name(),
                settlementId,
                expectedVersion,
                payloadHash,
                Map.copyOf(frozenParams),
                summary,
                now,
                expiresAt);

        previews.put(token, preview);
        auditLogService.record(
                actor.tenantId(), actor.actorId(), "PREVIEW_CREATED", tool.name(), settlementId,
                "FROZEN", "Preview frozen for version " + expectedVersion + ", expires at " + expiresAt);
        return preview;
    }

    /**
     * Phase 2: Explicitly confirm and execute a previously frozen write preview.
     */
    public synchronized ExecutionReceipt confirmAndExecute(
            AuthenticatedActor caller,
            String confirmationToken,
            String idempotencyKey) {

        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new GuardException(
                    HttpStatus.BAD_REQUEST,
                    "MISSING_IDEMPOTENCY_KEY",
                    "An explicit Idempotency-Key is required for confirmed business writes.");
        }

        String scopedIdempotencyKey = caller.tenantId() + ":" + caller.actorId() + ":" + idempotencyKey.trim();
        ExecutionReceipt existing = idempotencyReceipts.get(scopedIdempotencyKey);
        if (existing != null) {
            auditLogService.record(
                    caller.tenantId(), caller.actorId(), "WRITE_REPLAYED", existing.toolName(),
                    existing.updatedRecord().id(), "IDEMPOTENT_REPLAY",
                    "Returned cached receipt " + existing.receiptId());
            return new ExecutionReceipt(
                    existing.receiptId(),
                    existing.idempotencyKey(),
                    existing.toolName(),
                    existing.actorId(),
                    existing.tenantId(),
                    true,
                    existing.executedAt(),
                    existing.updatedRecord());
        }

        FrozenWritePreview preview = previews.get(confirmationToken);
        if (preview == null) {
            throw new GuardException(
                    HttpStatus.GONE,
                    "UNKNOWN_TOKEN",
                    "Confirmation token does not exist or has been invalidated.");
        }

        if (!preview.actorId().equals(caller.actorId()) || !preview.tenantId().equals(caller.tenantId())) {
            auditLogService.record(
                    caller.tenantId(), caller.actorId(), "CONFIRM_REJECTED", preview.toolName(),
                    preview.targetId(), "FORBIDDEN",
                    "Confused-deputy attempt: preview belonged to " + preview.actorId());
            throw new GuardException(
                    HttpStatus.FORBIDDEN,
                    "ACTOR_MISMATCH",
                    "Confirmation must be submitted by the same authenticated user who created the preview.");
        }

        if (consumedTokens.contains(confirmationToken)) {
            auditLogService.record(
                    caller.tenantId(), caller.actorId(), "CONFIRM_REJECTED", preview.toolName(),
                    preview.targetId(), "GONE", "Single-use confirmation token already consumed.");
            throw new GuardException(
                    HttpStatus.GONE,
                    "TOKEN_ALREADY_USED",
                    "Single-use confirmation token has already been consumed.");
        }

        Instant now = clock.instant();
        if (now.isAfter(preview.expiresAt())) {
            consumedTokens.add(confirmationToken);
            auditLogService.record(
                    caller.tenantId(), caller.actorId(), "CONFIRM_REJECTED", preview.toolName(),
                    preview.targetId(), "GONE", "Confirmation token expired at " + preview.expiresAt());
            throw new GuardException(
                    HttpStatus.GONE,
                    "TOKEN_EXPIRED",
                    "Confirmation token expired; request a fresh preview before executing.");
        }

        // Revalidate live permissions in case privileges were revoked after preview creation.
        AuthenticatedActor liveActor = permissionDirectory.findById(caller.actorId())
                .orElseThrow(() -> new GuardException(HttpStatus.FORBIDDEN, "ACTOR_REVOKED", "Actor no longer active."));
        requireMutatingTool(liveActor, preview.toolName());

        SettlementRecord current = loadAuthorizedSettlement(liveActor, preview.toolName(), preview.targetId());
        if (current.version() != preview.expectedVersion()) {
            auditLogService.record(
                    liveActor.tenantId(), liveActor.actorId(), "CONFIRM_REJECTED", preview.toolName(),
                    preview.targetId(), "CONFLICT",
                    "Optimistic lock conflict: preview version " + preview.expectedVersion()
                            + ", live version " + current.version());
            throw new GuardException(
                    HttpStatus.CONFLICT,
                    "OPTIMISTIC_LOCK_CONFLICT",
                    "Target record changed after preview was generated (expected version "
                            + preview.expectedVersion() + ", current " + current.version() + ").");
        }

        validateStateTransition(liveActor, preview.toolName(), current);

        SettlementStatus nextStatus = McpToolRegistry.TOOL_APPROVE_SETTLEMENT.equals(preview.toolName())
                ? SettlementStatus.APPROVED
                : SettlementStatus.PAID;

        String noteUpdate = preview.frozenParameters().getOrDefault("detailNote", "");
        String updatedNote = noteUpdate.isBlank() ? current.note() : noteUpdate;
        SettlementRecord nextRecord = new SettlementRecord(
                current.id(),
                current.tenantId(),
                current.supplierName(),
                current.amountEur(),
                nextStatus,
                current.version() + 1,
                updatedNote,
                now);

        SettlementRecord committed = settlementRepository
                .compareAndUpdate(current.id(), preview.expectedVersion(), nextRecord)
                .orElseThrow(() -> new GuardException(
                        HttpStatus.CONFLICT,
                        "OPTIMISTIC_LOCK_CONFLICT",
                        "Concurrent modification detected during atomic commit."));

        consumedTokens.add(confirmationToken);

        ExecutionReceipt receipt = new ExecutionReceipt(
                "RCPT-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(),
                idempotencyKey.trim(),
                preview.toolName(),
                liveActor.actorId(),
                liveActor.tenantId(),
                false,
                now,
                committed);
        idempotencyReceipts.put(scopedIdempotencyKey, receipt);

        auditLogService.record(
                liveActor.tenantId(), liveActor.actorId(), "WRITE_EXECUTED", preview.toolName(),
                committed.id(), "COMMITTED",
                "Transitioned " + current.status() + " -> " + committed.status()
                        + " (v" + current.version() + " -> v" + committed.version()
                        + ", receipt " + receipt.receiptId() + ")");
        return receipt;
    }

    public void resetState() {
        previews.clear();
        consumedTokens.clear();
        idempotencyReceipts.clear();
    }

    private McpToolDefinition requireMutatingTool(AuthenticatedActor actor, String toolName) {
        McpToolDefinition tool = toolRegistry.find(toolName)
                .orElseThrow(() -> new GuardException(HttpStatus.NOT_FOUND, "UNKNOWN_TOOL", "Tool not registered: " + toolName));
        if (!tool.mutating()) {
            throw new GuardException(HttpStatus.BAD_REQUEST, "NOT_MUTATING_TOOL", "Read-only tools do not require write confirmation.");
        }
        if (!actor.hasPermission(tool.requiredPermission())) {
            auditLogService.record(
                    actor.tenantId(), actor.actorId(), "ACCESS_DENIED", toolName, "-",
                    "FORBIDDEN", "Missing required permission " + tool.requiredPermission());
            throw new GuardException(
                    HttpStatus.FORBIDDEN,
                    "INSUFFICIENT_PERMISSION",
                    "Actor lacks required permission: " + tool.requiredPermission());
        }
        return tool;
    }

    private SettlementRecord loadAuthorizedSettlement(AuthenticatedActor actor, String toolName, String settlementId) {
        SettlementRecord record = settlementRepository.findById(settlementId)
                .orElseThrow(() -> new GuardException(HttpStatus.NOT_FOUND, "SETTLEMENT_NOT_FOUND", "Settlement not found: " + settlementId));
        if (!record.tenantId().equals(actor.tenantId())) {
            auditLogService.record(
                    actor.tenantId(), actor.actorId(), "TENANT_VIOLATION", toolName, settlementId,
                    "FORBIDDEN", "Cross-tenant access blocked.");
            throw new GuardException(
                    HttpStatus.FORBIDDEN,
                    "TENANT_SCOPE_VIOLATION",
                    "Access to target settlement is outside the actor's tenant boundary.");
        }
        return record;
    }

    private void validateStateTransition(AuthenticatedActor actor, String toolName, SettlementRecord current) {
        if (McpToolRegistry.TOOL_APPROVE_SETTLEMENT.equals(toolName) && current.status() != SettlementStatus.DRAFT) {
            auditLogService.record(
                    actor.tenantId(), actor.actorId(), "INVALID_STATE", toolName, current.id(),
                    "CONFLICT", "Cannot approve settlement in state " + current.status());
            throw new GuardException(
                    HttpStatus.CONFLICT,
                    "INVALID_STATE_TRANSITION",
                    "Only DRAFT settlements can be approved (current status: " + current.status() + ").");
        }
        if (McpToolRegistry.TOOL_MARK_PAID.equals(toolName) && current.status() != SettlementStatus.APPROVED) {
            auditLogService.record(
                    actor.tenantId(), actor.actorId(), "INVALID_STATE", toolName, current.id(),
                    "CONFLICT", "Cannot mark paid in state " + current.status());
            throw new GuardException(
                    HttpStatus.CONFLICT,
                    "INVALID_STATE_TRANSITION",
                    "Only APPROVED settlements can be marked PAID (current status: " + current.status() + ").");
        }
    }

    private String buildSummary(String toolName, SettlementRecord current, String note) {
        String action = McpToolRegistry.TOOL_APPROVE_SETTLEMENT.equals(toolName)
                ? "Approve settlement"
                : "Register offline payout for settlement";
        return action + " " + current.id() + " (" + current.supplierName() + ", EUR " + current.amountEur()
                + ", v" + current.version() + ")" + (note.isBlank() ? "" : " — note: " + note);
    }

    private String generateSecureToken() {
        byte[] bytes = new byte[24];
        secureRandom.nextBytes(bytes);
        return "hitl_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String sha256Canonical(String toolName, String tenantId, String actorId, Map<String, String> params) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            StringBuilder canonical = new StringBuilder();
            canonical.append(toolName).append('|').append(tenantId).append('|').append(actorId);
            params.forEach((k, v) -> canonical.append('|').append(k).append('=').append(v));
            return HexFormat.of().formatHex(digest.digest(canonical.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
