package io.github.junyang.mcphitl.security;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * Live permission lookup store.
 * Re-querying live permissions at Phase-2 confirmation ensures that a user whose role was
 * revoked after generating a preview cannot still execute the frozen write.
 */
@Component
public class PermissionDirectory {

    private final Map<String, AuthenticatedActor> actors = new ConcurrentHashMap<>();

    public PermissionDirectory() {
        resetDefaults();
    }

    public final void resetDefaults() {
        actors.clear();
        register(new AuthenticatedActor(
                "alice.finance",
                "tenant-de-01",
                Set.of("settlement:read", "settlement:approve", "audit:read")));
        register(new AuthenticatedActor(
                "bob.viewer",
                "tenant-de-01",
                Set.of("settlement:read")));
        register(new AuthenticatedActor(
                "clara.other-tenant",
                "tenant-de-02",
                Set.of("settlement:read", "settlement:approve", "audit:read")));
    }

    public void register(AuthenticatedActor actor) {
        actors.put(actor.actorId(), actor);
    }

    public void revokePermission(String actorId, String permission) {
        actors.computeIfPresent(actorId, (id, current) -> {
            Set<String> updated = current.permissions().stream()
                    .filter(p -> !p.equals(permission))
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());
            return new AuthenticatedActor(current.actorId(), current.tenantId(), updated);
        });
    }

    public Optional<AuthenticatedActor> findById(String actorId) {
        if (actorId == null || actorId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(actors.get(actorId.trim()));
    }
}
