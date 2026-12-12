package io.github.junyang.mcphitl;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.junyang.mcphitl.audit.AuditLogService;
import io.github.junyang.mcphitl.guard.HitlWriteGuardService;
import io.github.junyang.mcphitl.security.PermissionDirectory;
import io.github.junyang.mcphitl.settlement.SettlementRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
class McpGuardControllerIntegrationTest {

    @Autowired
    private WebApplicationContext webApplicationContext;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private SettlementRepository settlementRepository;

    @Autowired
    private PermissionDirectory permissionDirectory;

    @Autowired
    private HitlWriteGuardService writeGuardService;

    @Autowired
    private AuditLogService auditLogService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).build();
        settlementRepository.resetDefaults();
        permissionDirectory.resetDefaults();
        writeGuardService.resetState();
        auditLogService.clear();
    }

    @Test
    void fullHttpTwoPhaseWorkflowAndAuditRecovery() throws Exception {
        // 1. Bob (viewer) only discovers read-only tools
        mockMvc.perform(get("/api/mcp/tools").header("X-Actor-Id", "bob.viewer"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].name", is("settlement.list")));

        // 2. Alice previews approving SET-2026-001 (v1)
        MvcResult previewResult = mockMvc.perform(post("/api/mcp/tools/settlement.approve/preview")
                        .header("X-Actor-Id", "alice.finance")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "settlementId": "SET-2026-001",
                                  "expectedVersion": 1,
                                  "detailNote": "Approved after invoice audit"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.toolName", is("settlement.approve")))
                .andExpect(jsonPath("$.expectedVersion", is(1)))
                .andReturn();

        JsonNode previewJson = objectMapper.readTree(previewResult.getResponse().getContentAsString());
        String token = previewJson.get("confirmationToken").asText();

        // 3. Alice confirms with Idempotency-Key
        String confirmBody = objectMapper.writeValueAsString(java.util.Map.of("confirmationToken", token));
        mockMvc.perform(post("/api/mcp/confirm")
                        .header("X-Actor-Id", "alice.finance")
                        .header("Idempotency-Key", "http-idem-100")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(confirmBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.idempotentReplay", is(false)))
                .andExpect(jsonPath("$.updatedRecord.status", is("APPROVED")))
                .andExpect(jsonPath("$.updatedRecord.version", is(2)));

        // 4. Retrying the exact same Idempotency-Key returns cached receipt safely
        mockMvc.perform(post("/api/mcp/confirm")
                        .header("X-Actor-Id", "alice.finance")
                        .header("Idempotency-Key", "http-idem-100")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(confirmBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.idempotentReplay", is(true)))
                .andExpect(jsonPath("$.updatedRecord.version", is(2)));

        // 5. Audit log reflects preview, execution, and replay
        mockMvc.perform(get("/api/audit/events").header("X-Actor-Id", "alice.finance"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(3)))
                .andExpect(jsonPath("$[0].eventType", is("PREVIEW_CREATED")))
                .andExpect(jsonPath("$[1].eventType", is("WRITE_EXECUTED")))
                .andExpect(jsonPath("$[2].eventType", is("WRITE_REPLAYED")));
    }

    @Test
    void rejectsCrossTenantAccessWithHttp403() throws Exception {
        mockMvc.perform(post("/api/mcp/tools/settlement.approve/preview")
                        .header("X-Actor-Id", "clara.other-tenant")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "settlementId": "SET-2026-001",
                                  "expectedVersion": 1,
                                  "detailNote": "Unauthorized tenant probe"
                                }
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error", is("TENANT_SCOPE_VIOLATION")));
    }
}
