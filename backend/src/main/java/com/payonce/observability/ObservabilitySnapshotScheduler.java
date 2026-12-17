package com.payonce.observability;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class ObservabilitySnapshotScheduler {
    private final JdbcTemplate jdbc;
    private final PayOnceMetrics metrics;

    public ObservabilitySnapshotScheduler(JdbcTemplate jdbc, PayOnceMetrics metrics) {
        this.jdbc = jdbc;
        this.metrics = metrics;
    }

    @Scheduled(fixedDelayString = "${payonce.observability.snapshot-interval-ms:15000}")
    public void refreshSnapshots() {
        try {
            Long pending = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM outbox_tasks WHERE status IN ('PENDING', 'ESCALATED')", Long.class);
            Long openFindings = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM financial_reconciliation_findings WHERE status IN ('OPEN', 'RECOVERING', 'MANUAL_REVIEW')", Long.class);
            if (pending != null) metrics.setPendingOutboxCount(pending);
            if (openFindings != null) metrics.setOpenFindingsCount(openFindings);
        } catch (Exception ignored) {
            // Never fail or block financial processing on snapshot refresh
        }
    }
}
