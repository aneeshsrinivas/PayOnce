package com.payonce.reconciliation;

import com.payonce.transitions.TransitionEngine;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 30-second background reconciliation worker:
 * - Expires abandoned CREATED orders (>15m) -> EXPIRED
 * - Moves expired unresolved PENDING orders (>15m) -> NEEDS_RECONCILIATION
 * - Escalates unresolved orders (>60m) -> reconciliation_alerts (deduplicated)
 */
@Component
public class ReconciliationWorker {

    private final JdbcTemplate jdbcTemplate;
    private final TransitionEngine transitionEngine;

    public ReconciliationWorker(JdbcTemplate jdbcTemplate, TransitionEngine transitionEngine) {
        this.jdbcTemplate = jdbcTemplate;
        this.transitionEngine = transitionEngine;
    }

    @Scheduled(fixedDelayString = "${RECONCILIATION_INTERVAL_MS:30000}")
    public void runReconciliation() {
        reconcileAt(Instant.now());
    }

    public void reconcileAt(Instant now) {
        // 1. Expire abandoned CREATED orders
        List<UUID> abandoned = jdbcTemplate.queryForList("""
                SELECT id FROM orders
                WHERE status = 'CREATED' AND expires_at < ?
                LIMIT 50
                """, UUID.class, java.sql.Timestamp.from(now));
        for (UUID oid : abandoned) {
            transitionEngine.transition(oid, "EXPIRED");
        }

        // 2. Move expired unresolved PENDING orders to NEEDS_RECONCILIATION (never FAILED)
        List<UUID> unresolvedExpired = jdbcTemplate.queryForList("""
                SELECT id FROM orders
                WHERE status = 'PENDING' AND expires_at < ?
                LIMIT 50
                """, UUID.class, java.sql.Timestamp.from(now));
        for (UUID oid : unresolvedExpired) {
            transitionEngine.transition(oid, "NEEDS_RECONCILIATION");
        }

        // 3. Escalate orders unresolved > 60 minutes into reconciliation_alerts (deduplicated)
        Instant escalationCutoff = now.minus(60, ChronoUnit.MINUTES);
        List<UUID> toEscalate = jdbcTemplate.queryForList("""
                SELECT id FROM orders
                WHERE status IN ('PENDING', 'NEEDS_RECONCILIATION')
                  AND created_at < ?
                LIMIT 50
                """, UUID.class, java.sql.Timestamp.from(escalationCutoff));
        for (UUID oid : toEscalate) {
            jdbcTemplate.update("""
                    INSERT INTO reconciliation_alerts (id, order_id, alert_type, severity, reason, status)
                    VALUES (?, ?, 'UNRESOLVED_60M', 'HIGH', 'Order unresolved past 60 minutes', 'OPEN')
                    ON CONFLICT (order_id, alert_type) DO UPDATE
                    SET last_checked_at = NOW()
                    """, UUID.randomUUID(), oid);
        }
    }
}
