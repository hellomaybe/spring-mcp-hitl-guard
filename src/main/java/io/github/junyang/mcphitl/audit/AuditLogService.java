package io.github.junyang.mcphitl.audit;

import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.stereotype.Service;

/**
 * Append-only audit trail supporting post-interruption read-only outcome inspection.
 */
@Service
public class AuditLogService {

    private final Clock clock;
    private final CopyOnWriteArrayList<AuditEvent> events = new CopyOnWriteArrayList<>();

    public AuditLogService(Clock clock) {
        this.clock = clock;
    }

    public AuditEvent record(
            String tenantId,
            String actorId,
            String eventType,
            String toolName,
            String targetId,
            String outcome,
            String detail) {
        AuditEvent event = new AuditEvent(
                UUID.randomUUID().toString(),
                clock.instant(),
                tenantId,
                actorId,
                eventType,
                toolName,
                targetId,
                outcome,
                detail);
        events.add(event);
        return event;
    }

    public List<AuditEvent> findByTenant(String tenantId) {
        return events.stream()
                .filter(e -> e.tenantId().equals(tenantId))
                .toList();
    }

    public void clear() {
        events.clear();
    }
}
