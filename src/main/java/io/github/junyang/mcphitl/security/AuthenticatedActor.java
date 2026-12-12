package io.github.junyang.mcphitl.security;

import java.util.Set;

/**
 * Immutable authenticated identity scoped to a single tenant and permission set.
 * In production this is populated from Spring Security JWT / OIDC claims.
 */
public record AuthenticatedActor(
        String actorId,
        String tenantId,
        Set<String> permissions) {

    public boolean hasPermission(String permission) {
        return permissions != null && permissions.contains(permission);
    }
}
