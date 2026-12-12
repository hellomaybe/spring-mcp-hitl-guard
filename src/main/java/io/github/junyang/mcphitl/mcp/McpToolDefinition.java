package io.github.junyang.mcphitl.mcp;

import java.util.List;

/**
 * Declarative contract exposed to an MCP client / LLM planner.
 */
public record McpToolDefinition(
        String name,
        String description,
        String requiredPermission,
        boolean mutating,
        List<String> requiredParameters) {}
