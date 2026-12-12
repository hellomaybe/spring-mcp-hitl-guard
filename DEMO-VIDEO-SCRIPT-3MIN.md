# 3-Minute English Demo Video Script (Loom / OBS Screen Recording)

> **Recording Setup**: Open VS Code / IntelliJ with `spring-mcp-hitl-guard` on the left and a terminal on the right (font size 16px+). Turn on clean screen recording with English captions enabled (Loom auto-captions work great). Speak calmly at ~115 words/minute.

---

## [0:00 – 0:30] Hook & Real-World Problem (Show `README.md` Mermaid diagram)

"Hi, I'm Jun Yang, a Senior Java and Spring Boot engineer with 17 years of enterprise delivery experience.

When teams add AI agents or MCP tools to regulated systems like healthcare settlements or ERP backends, there is one big problem: **you cannot let an LLM mutate financial data directly**. Prompts can hallucinate, network streams can drop, and permissions can change mid-flight.

This repository, `spring-mcp-hitl-guard`, is a clean Java 17 and Spring Boot 4 reference implementation of the exact safety architecture I built in production for a 147-command healthcare platform."

---

## [0:30 – 1:45] Walk Through the 3 Deterministic Guardrails (Click into `McpToolRegistry.java` → `HitlWriteGuardService.java`)

"**Guardrail one: permission-filtered tool discovery.**  
In `McpToolRegistry`, before an LLM ever plans an action, we filter the exposed MCP tools strictly by the signed-in user's RBAC permissions. A read-only viewer never even sees mutating tools.

**Guardrail two: two-phase frozen write previews.**  
In `HitlWriteGuardService`, Phase 1 (`createPreview`) validates tenant ownership, business state, and record version—and freezes the exact parameters with a SHA-256 hash and a single-use expiring token. Zero state changes in Phase 1.

In Phase 2 (`confirmAndExecute`), the **same authenticated user** must explicitly confirm with an `Idempotency-Key`. Before committing, the backend rechecks five things:
1. Same user and tenant—blocking confused-deputy attacks;
2. Token is unused and unexpired;
3. **Live permissions**—so if a role was revoked between preview and confirm, the write still fails;
4. **Optimistic version locking**—if someone else edited the settlement concurrently, we return `409 Conflict` instead of silently overwriting;
5. **Idempotent replay**—if a mobile client retries after a network timeout, it gets the original receipt without executing a duplicate payout.

**Guardrail three: immutable audit trail.**  
Every preview, rejected probe, and committed transition is written to `AuditLogService`, giving users a safe read-only way to verify uncertain outcomes."

---

## [1:45 – 2:40] Live Terminal Proof (Run `mvn test`)

*(Switch to terminal and run `mvn test`)*

"Let's run the full JUnit 5 and Spring MockMvc suite.

As you can see, all tests pass in a few seconds—verifying RBAC filtering, cross-tenant blocking, confused-deputy rejection, revoked permissions, optimistic locking conflicts, expired tokens, and idempotent network retries.

I also included a multi-stage non-root `Dockerfile` and a read-only rootfs `docker-compose.yml` matching how I deploy hardened Spring Boot services in production."

---

## [2:40 – 3:00] Closing

"Everything is open-source on GitHub and runnable in one command with `mvn test`. If your team is scaling Java backends or adding auditable AI workflows, I'd be glad to connect. Thanks for watching."
