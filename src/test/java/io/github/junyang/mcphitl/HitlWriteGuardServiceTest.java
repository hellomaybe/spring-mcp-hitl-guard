package io.github.junyang.mcphitl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.junyang.mcphitl.audit.AuditLogService;
import io.github.junyang.mcphitl.guard.ExecutionReceipt;
import io.github.junyang.mcphitl.guard.FrozenWritePreview;
import io.github.junyang.mcphitl.guard.GuardException;
import io.github.junyang.mcphitl.guard.HitlWriteGuardService;
import io.github.junyang.mcphitl.mcp.McpToolRegistry;
import io.github.junyang.mcphitl.security.AuthenticatedActor;
import io.github.junyang.mcphitl.security.PermissionDirectory;
import io.github.junyang.mcphitl.settlement.SettlementRecord;
import io.github.junyang.mcphitl.settlement.SettlementRepository;
import io.github.junyang.mcphitl.settlement.SettlementStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class HitlWriteGuardServiceTest {

    private MutableClock clock;
    private McpToolRegistry toolRegistry;
    private SettlementRepository settlementRepository;
    private PermissionDirectory permissionDirectory;
    private AuditLogService auditLogService;
    private HitlWriteGuardService guardService;

    private AuthenticatedActor alice;
    private AuthenticatedActor bob;
    private AuthenticatedActor clara;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-12-12T10:00:00Z"));
        toolRegistry = new McpToolRegistry();
        settlementRepository = new SettlementRepository();
        permissionDirectory = new PermissionDirectory();
        auditLogService = new AuditLogService(clock);
        guardService = new HitlWriteGuardService(
                toolRegistry, settlementRepository, permissionDirectory, auditLogService, clock, 300);

        alice = permissionDirectory.findById("alice.finance").orElseThrow();
        bob = permissionDirectory.findById("bob.viewer").orElseThrow();
        clara = permissionDirectory.findById("clara.other-tenant").orElseThrow();
    }

    @Test
    void filtersToolsStrictlyByActorPermissions() {
        assertThat(toolRegistry.discoverFor(alice))
                .extracting(t -> t.name())
                .containsExactly("settlement.list", "settlement.approve", "settlement.mark_paid");

        assertThat(toolRegistry.discoverFor(bob))
                .extracting(t -> t.name())
                .containsExactly("settlement.list");
    }

    @Test
    void twoPhasePreviewDoesNotMutateUntilExplicitConfirmation() {
        FrozenWritePreview preview = guardService.createPreview(
                alice, McpToolRegistry.TOOL_APPROVE_SETTLEMENT, "SET-2026-001", 1L, "Verified invoices");

        assertThat(preview.confirmationToken()).startsWith("hitl_");
        assertThat(preview.payloadSha256()).hasSize(64);
        assertThat(settlementRepository.findById("SET-2026-001").orElseThrow().status())
                .isEqualTo(SettlementStatus.DRAFT);

        ExecutionReceipt receipt = guardService.confirmAndExecute(alice, preview.confirmationToken(), "idem-001");

        assertThat(receipt.idempotentReplay()).isFalse();
        assertThat(receipt.updatedRecord().status()).isEqualTo(SettlementStatus.APPROVED);
        assertThat(receipt.updatedRecord().version()).isEqualTo(2L);
        assertThat(auditLogService.findByTenant("tenant-de-01"))
                .extracting(e -> e.eventType())
                .containsExactly("PREVIEW_CREATED", "WRITE_EXECUTED");
    }

    @Test
    void blocksConfusedDeputyConfirmationByDifferentUser() {
        FrozenWritePreview preview = guardService.createPreview(
                alice, McpToolRegistry.TOOL_APPROVE_SETTLEMENT, "SET-2026-001", 1L, "Alice preview");

        assertThatThrownBy(() -> guardService.confirmAndExecute(bob, preview.confirmationToken(), "idem-bob"))
                .isInstanceOf(GuardException.class)
                .satisfies(ex -> {
                    GuardException ge = (GuardException) ex;
                    assertThat(ge.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(ge.getErrorCode()).isEqualTo("ACTOR_MISMATCH");
                });
    }

    @Test
    void blocksCrossTenantPreviewAttempt() {
        assertThatThrownBy(() -> guardService.createPreview(
                clara, McpToolRegistry.TOOL_APPROVE_SETTLEMENT, "SET-2026-001", 1L, "Cross-tenant probe"))
                .isInstanceOf(GuardException.class)
                .satisfies(ex -> {
                    GuardException ge = (GuardException) ex;
                    assertThat(ge.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(ge.getErrorCode()).isEqualTo("TENANT_SCOPE_VIOLATION");
                });
    }

    @Test
    void blocksConfirmationWhenPermissionRevokedAfterPreview() {
        FrozenWritePreview preview = guardService.createPreview(
                alice, McpToolRegistry.TOOL_APPROVE_SETTLEMENT, "SET-2026-001", 1L, "Before revocation");

        permissionDirectory.revokePermission("alice.finance", "settlement:approve");

        assertThatThrownBy(() -> guardService.confirmAndExecute(alice, preview.confirmationToken(), "idem-revoked"))
                .isInstanceOf(GuardException.class)
                .satisfies(ex -> {
                    GuardException ge = (GuardException) ex;
                    assertThat(ge.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(ge.getErrorCode()).isEqualTo("INSUFFICIENT_PERMISSION");
                });
    }

    @Test
    void rejectsConcurrentModificationViaOptimisticLocking() {
        FrozenWritePreview preview = guardService.createPreview(
                alice, McpToolRegistry.TOOL_APPROVE_SETTLEMENT, "SET-2026-001", 1L, "Stale preview");

        // Simulate concurrent update incrementing version from 1 -> 2
        SettlementRecord current = settlementRepository.findById("SET-2026-001").orElseThrow();
        settlementRepository.compareAndUpdate("SET-2026-001", 1L, new SettlementRecord(
                current.id(), current.tenantId(), current.supplierName(), current.amountEur(),
                current.status(), 2L, "Concurrent edit", clock.instant()));

        assertThatThrownBy(() -> guardService.confirmAndExecute(alice, preview.confirmationToken(), "idem-stale"))
                .isInstanceOf(GuardException.class)
                .satisfies(ex -> {
                    GuardException ge = (GuardException) ex;
                    assertThat(ge.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(ge.getErrorCode()).isEqualTo("OPTIMISTIC_LOCK_CONFLICT");
                });
    }

    @Test
    void replaysCachedReceiptOnSameIdempotencyKeyAndBlocksNewKeyTokenReuse() {
        FrozenWritePreview preview = guardService.createPreview(
                alice, McpToolRegistry.TOOL_APPROVE_SETTLEMENT, "SET-2026-001", 1L, "Retry test");

        ExecutionReceipt first = guardService.confirmAndExecute(alice, preview.confirmationToken(), "idem-retry");
        ExecutionReceipt replay = guardService.confirmAndExecute(alice, preview.confirmationToken(), "idem-retry");

        assertThat(replay.idempotentReplay()).isTrue();
        assertThat(replay.receiptId()).isEqualTo(first.receiptId());
        assertThat(replay.updatedRecord().version()).isEqualTo(2L);

        assertThatThrownBy(() -> guardService.confirmAndExecute(alice, preview.confirmationToken(), "idem-different"))
                .isInstanceOf(GuardException.class)
                .satisfies(ex -> {
                    GuardException ge = (GuardException) ex;
                    assertThat(ge.getStatus()).isEqualTo(HttpStatus.GONE);
                    assertThat(ge.getErrorCode()).isEqualTo("TOKEN_ALREADY_USED");
                });
    }

    @Test
    void rejectsExpiredPreviewToken() {
        FrozenWritePreview preview = guardService.createPreview(
                alice, McpToolRegistry.TOOL_APPROVE_SETTLEMENT, "SET-2026-001", 1L, "Will expire");

        clock.advance(Duration.ofSeconds(301));

        assertThatThrownBy(() -> guardService.confirmAndExecute(alice, preview.confirmationToken(), "idem-expired"))
                .isInstanceOf(GuardException.class)
                .satisfies(ex -> {
                    GuardException ge = (GuardException) ex;
                    assertThat(ge.getStatus()).isEqualTo(HttpStatus.GONE);
                    assertThat(ge.getErrorCode()).isEqualTo("TOKEN_EXPIRED");
                });
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        MutableClock(Instant initial) {
            this.current = initial;
        }

        void advance(Duration duration) {
            this.current = this.current.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
