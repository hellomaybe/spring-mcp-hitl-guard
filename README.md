# spring-mcp-hitl-guard

> **Production-pattern reference implementation in Java 17 / Spring Boot 4 for safely connecting LLMs & MCP tool clients to regulated enterprise backends.**

[![CI](https://github.com/hellomaybe/spring-mcp-hitl-guard/actions/workflows/ci.yml/badge.svg)](https://github.com/hellomaybe/spring-mcp-hitl-guard/actions/workflows/ci.yml)
[![Java 17](https://img.shields.io/badge/Java-17-124734.svg)](https://adoptium.net/)
[![Spring Boot 4](https://img.shields.io/badge/Spring%20Boot-4.0.3-1d6b50.svg)](https://spring.io/projects/spring-boot)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

## Why This Exists

In regulated European enterprise domains (healthcare operations, financial settlements, ERP/WMS, compliance), letting an LLM invoke mutating backend APIs directly is unacceptable under **GDPR, internal audit controls, and financial separation-of-duties rules**.

This repository extracts the core deterministic safety architecture I built in production (powering up to **147 permission-filtered business MCP commands**) into a clean, minimal, runnable Java 17 / Spring Boot 4 reference implementation:

1. **Permission-Filtered Tool Discovery**: MCP tool catalogs are filtered per authenticated actor before reaching the model—users never expose tools they are unauthorized to call.
2. **Two-Phase Human-in-the-Loop (HITL) Frozen Write Previews**:
   - **Phase 1 (`preview`)** validates permissions, tenant scope, state transitions, and record version, then returns a frozen preview bound by SHA-256 hash and a **cryptographically random, single-use, expiring confirmation token** (`hitl_...`). Zero database state is mutated in Phase 1.
   - **Phase 2 (`confirm`)** requires explicit confirmation by the **same authenticated user**, revalidates **live RBAC permissions** (catching mid-flight role revocations), enforces **optimistic concurrency locking** (`expectedVersion`), and guarantees **idempotent execution** via `Idempotency-Key`.
3. **Immutable Audit Trail & Read-Only Recovery**: Every preview, rejection (confused deputy, cross-tenant probe, stale version, expired token), and committed transition writes an append-only audit event so clients can safely inspect uncertain outcomes after SSE/network drops instead of blindly retrying writes.

---

## Architecture Sequence

```mermaid
sequenceDiagram
    autonumber
    actor User as Authenticated User
    participant AI as LLM / MCP Client
    participant API as Spring Boot HITL Guard
    participant Store as Tenant Settlement Store
    participant Audit as Immutable Audit Log

    User->>AI: "Approve settlement SET-2026-001"
    AI->>API: GET /api/mcp/tools (X-Actor-Id)
    API-->>AI: Only tools matching actor's live RBAC permissions

    AI->>API: POST /api/mcp/tools/settlement.approve/preview
    API->>Store: Verify tenant ownership, status & expectedVersion
    API->>Audit: Record PREVIEW_CREATED
    API-->>User: FrozenWritePreview + single-use expiring token (NO WRITE YET)

    User->>API: POST /api/mcp/confirm (token + Idempotency-Key)
    API->>API: Verify same actor/tenant, token unused & unexpired, live RBAC
    API->>Store: Atomic CAS update (version == expectedVersion)
    API->>Audit: Record WRITE_EXECUTED
    API-->>User: Deterministic ExecutionReceipt (replayed safely on retry)
```

---

## Quick Start

### 1. Run the Full Automated Verification Suite (Unit + HTTP Integration)
```bash
mvn test
```

The test suite verifies **10 critical security & concurrency invariants**:
- RBAC-filtered MCP tool discovery (`alice.finance` sees 3 tools; `bob.viewer` sees only read-only `settlement.list`)
- Full two-phase preview → explicit confirmation → version increment (`v1 → v2`) → immutable audit event
- **Confused-deputy defense**: another user attempting to confirm Alice's token is rejected with `403 Forbidden`
- **Cross-tenant isolation**: a privileged finance user from `tenant-de-02` cannot preview `tenant-de-01` records (`403 Forbidden`)
- **Live permission revocation**: revoking `settlement:approve` between Phase 1 and Phase 2 blocks confirmation (`403 Forbidden`)
- **Optimistic locking**: concurrent version update between Phase 1 and Phase 2 aborts safely with `409 Conflict`
- **Single-use token enforcement**: replaying a consumed token under a new `Idempotency-Key` returns `410 Gone`
- **Idempotent retry recovery**: re-sending the exact same `Idempotency-Key` after a client timeout returns the original receipt (`idempotentReplay: true`) without double mutation
- **Token expiration**: expired preview tokens are rejected deterministically with `410 Gone`

### 2. Run Locally or via Hardened Docker
```bash
mvn spring-boot:run
```
Or using the hardened non-root, read-only rootfs Docker Compose configuration:
```bash
docker compose up --build
```

---

## Interactive `curl` Walkthrough

### 1. Discover permitted MCP tools
```bash
# Finance approver sees read + mutating tools
curl -s -H "X-Actor-Id: alice.finance" http://localhost:8080/api/mcp/tools

# Read-only viewer sees only settlement.list
curl -s -H "X-Actor-Id: bob.viewer" http://localhost:8080/api/mcp/tools
```

### 2. Phase 1 — Generate a frozen write preview (zero mutation)
```bash
curl -s -X POST http://localhost:8080/api/mcp/tools/settlement.approve/preview \
  -H "Content-Type: application/json" \
  -H "X-Actor-Id: alice.finance" \
  -d '{"settlementId":"SET-2026-001","expectedVersion":1,"detailNote":"Verified Q4 field invoices"}'
```

### 3. Phase 2 — Explicitly confirm with the returned `confirmationToken` + `Idempotency-Key`
```bash
curl -s -X POST http://localhost:8080/api/mcp/confirm \
  -H "Content-Type: application/json" \
  -H "X-Actor-Id: alice.finance" \
  -H "Idempotency-Key: approve-001-req-1" \
  -d '{"confirmationToken":"<TOKEN_FROM_PHASE_1>"}'
```

### 4. Inspect immutable audit trail
```bash
curl -s -H "X-Actor-Id: alice.finance" http://localhost:8080/api/audit/events
```

---

## Production Adaptation Notes

This repository keeps storage in-memory so reviewers can clone and run `mvn test` in seconds with zero external dependencies. In production Spring Boot deployments:
- Replace `X-Actor-Id` resolution with Spring Security JWT / OIDC principal extraction across isolated auth domains.
- Back `SettlementRepository` with PostgreSQL / MySQL 8 using `@Version` optimistic locking and a `UNIQUE(tenant_id, actor_id, idempotency_key)` constraint table.
- Store short-lived frozen previews in Redis with TTL + atomic single-use deletion (`GETDEL` / Lua script).

## Author

**Jun Yang** — Senior Java / Spring Boot & Applied AI Backend Engineer (17 years enterprise software delivery)  
- LinkedIn: [linkedin.com/in/smhy-2026-germany](https://www.linkedin.com/in/smhy-2026-germany)  
- Live Portfolio: [ynsmhy.com/resume/?lang=en](https://ynsmhy.com/resume/?lang=en)  
- Email: `ynsmhy2026@gmail.com`
