package io.github.junyang.mcphitl.api;

import io.github.junyang.mcphitl.audit.AuditEvent;
import io.github.junyang.mcphitl.audit.AuditLogService;
import io.github.junyang.mcphitl.guard.ExecutionReceipt;
import io.github.junyang.mcphitl.guard.FrozenWritePreview;
import io.github.junyang.mcphitl.guard.GuardException;
import io.github.junyang.mcphitl.guard.HitlWriteGuardService;
import io.github.junyang.mcphitl.mcp.McpToolDefinition;
import io.github.junyang.mcphitl.mcp.McpToolRegistry;
import io.github.junyang.mcphitl.security.AuthenticatedActor;
import io.github.junyang.mcphitl.security.PermissionDirectory;
import io.github.junyang.mcphitl.settlement.SettlementRecord;
import io.github.junyang.mcphitl.settlement.SettlementRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class McpGuardController {

    public static final String HEADER_ACTOR_ID = "X-Actor-Id";
    public static final String HEADER_IDEMPOTENCY_KEY = "Idempotency-Key";

    private final PermissionDirectory permissionDirectory;
    private final McpToolRegistry toolRegistry;
    private final SettlementRepository settlementRepository;
    private final HitlWriteGuardService writeGuardService;
    private final AuditLogService auditLogService;

    public McpGuardController(
            PermissionDirectory permissionDirectory,
            McpToolRegistry toolRegistry,
            SettlementRepository settlementRepository,
            HitlWriteGuardService writeGuardService,
            AuditLogService auditLogService) {
        this.permissionDirectory = permissionDirectory;
        this.toolRegistry = toolRegistry;
        this.settlementRepository = settlementRepository;
        this.writeGuardService = writeGuardService;
        this.auditLogService = auditLogService;
    }

    @GetMapping("/mcp/tools")
    public List<McpToolDefinition> discoverTools(@RequestHeader(HEADER_ACTOR_ID) String actorId) {
        AuthenticatedActor actor = resolveActor(actorId);
        return toolRegistry.discoverFor(actor);
    }

    @GetMapping("/settlements")
    public List<SettlementRecord> listTenantSettlements(@RequestHeader(HEADER_ACTOR_ID) String actorId) {
        AuthenticatedActor actor = resolveActor(actorId);
        if (!actor.hasPermission("settlement:read")) {
            throw new GuardException(HttpStatus.FORBIDDEN, "INSUFFICIENT_PERMISSION", "Missing settlement:read");
        }
        return settlementRepository.findAllByTenant(actor.tenantId());
    }

    @PostMapping("/mcp/tools/{toolName}/preview")
    public FrozenWritePreview previewWrite(
            @RequestHeader(HEADER_ACTOR_ID) String actorId,
            @PathVariable String toolName,
            @Valid @RequestBody PreviewRequest request) {
        AuthenticatedActor actor = resolveActor(actorId);
        return writeGuardService.createPreview(
                actor,
                toolName,
                request.settlementId(),
                request.expectedVersion(),
                request.detailNote());
    }

    @PostMapping("/mcp/confirm")
    public ExecutionReceipt confirmWrite(
            @RequestHeader(HEADER_ACTOR_ID) String actorId,
            @RequestHeader(HEADER_IDEMPOTENCY_KEY) String idempotencyKey,
            @Valid @RequestBody ConfirmRequest request) {
        AuthenticatedActor actor = resolveActor(actorId);
        return writeGuardService.confirmAndExecute(actor, request.confirmationToken(), idempotencyKey);
    }

    @GetMapping("/audit/events")
    public List<AuditEvent> listAuditEvents(@RequestHeader(HEADER_ACTOR_ID) String actorId) {
        AuthenticatedActor actor = resolveActor(actorId);
        if (!actor.hasPermission("audit:read")) {
            throw new GuardException(HttpStatus.FORBIDDEN, "INSUFFICIENT_PERMISSION", "Missing audit:read");
        }
        return auditLogService.findByTenant(actor.tenantId());
    }

    private AuthenticatedActor resolveActor(String actorId) {
        return permissionDirectory.findById(actorId)
                .orElseThrow(() -> new GuardException(
                        HttpStatus.UNAUTHORIZED,
                        "UNKNOWN_ACTOR",
                        "Unknown actor header: " + actorId));
    }

    public record PreviewRequest(
            @NotBlank String settlementId,
            @Min(1) long expectedVersion,
            String detailNote) {}

    public record ConfirmRequest(
            @NotBlank String confirmationToken) {}
}
