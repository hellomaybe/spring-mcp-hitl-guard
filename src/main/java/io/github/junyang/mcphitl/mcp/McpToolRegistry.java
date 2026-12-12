package io.github.junyang.mcphitl.mcp;

import io.github.junyang.mcphitl.security.AuthenticatedActor;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Permission-filtered MCP tool registry.
 * Tools unavailable to the signed-in actor are stripped before discovery reaches the LLM.
 */
@Component
public class McpToolRegistry {

    public static final String TOOL_LIST_SETTLEMENTS = "settlement.list";
    public static final String TOOL_APPROVE_SETTLEMENT = "settlement.approve";
    public static final String TOOL_MARK_PAID = "settlement.mark_paid";

    private final Map<String, McpToolDefinition> definitions = new LinkedHashMap<>();

    public McpToolRegistry() {
        register(new McpToolDefinition(
                TOOL_LIST_SETTLEMENTS,
                "List settlements belonging strictly to the caller's tenant.",
                "settlement:read",
                false,
                List.of()));
        register(new McpToolDefinition(
                TOOL_APPROVE_SETTLEMENT,
                "Approve a DRAFT settlement for payout (requires two-phase human confirmation).",
                "settlement:approve",
                true,
                List.of("settlementId", "expectedVersion", "approvalNote")));
        register(new McpToolDefinition(
                TOOL_MARK_PAID,
                "Register an offline bank transfer against an APPROVED settlement (requires two-phase human confirmation).",
                "settlement:approve",
                true,
                List.of("settlementId", "expectedVersion", "bankReference")));
    }

    private void register(McpToolDefinition definition) {
        definitions.put(definition.name(), definition);
    }

    public List<McpToolDefinition> discoverFor(AuthenticatedActor actor) {
        return definitions.values().stream()
                .filter(tool -> actor.hasPermission(tool.requiredPermission()))
                .toList();
    }

    public Optional<McpToolDefinition> find(String toolName) {
        return Optional.ofNullable(definitions.get(toolName));
    }
}
