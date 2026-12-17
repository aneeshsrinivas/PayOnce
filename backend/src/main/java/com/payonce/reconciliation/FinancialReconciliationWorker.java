package com.payonce.reconciliation;

import com.payonce.observability.PayOnceMetrics;
import com.payonce.processor.PaymentProcessor;
import com.payonce.processor.PaymentProcessor.ProcessorResponse;
import com.payonce.processor.PaymentProcessor.NormalizedStatus;
import com.payonce.refunds.RefundWorker;
import com.payonce.transitions.PaymentObservation;
import com.payonce.transitions.PaymentObservation.ObservationSource;
import com.payonce.transitions.TransitionEngine;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Observation-only audit. Never submits money operations or changes financial states. */
@Component
@ConditionalOnProperty(name = "payonce.financial-audit.enabled", havingValue = "true")
public class FinancialReconciliationWorker {
    private final JdbcTemplate jdbc;
    private final PaymentProcessor processor;
    private final TransitionEngine transitionEngine;
    private final OrderFinancialAccountingService accountingService;
    private final RefundWorker refundWorker;
    private final TransactionTemplate txTemplate;
    private final PayOnceMetrics metrics;
    private final String workerId = "recon-worker-" + UUID.randomUUID().toString().substring(0, 8);

    @org.springframework.beans.factory.annotation.Autowired
    public FinancialReconciliationWorker(
            JdbcTemplate jdbc,
            PaymentProcessor processor,
            TransitionEngine transitionEngine,
            OrderFinancialAccountingService accountingService,
            RefundWorker refundWorker,
            TransactionTemplate txTemplate,
            org.springframework.beans.factory.ObjectProvider<PayOnceMetrics> metricsProvider) {
        this.jdbc = jdbc;
        this.processor = processor;
        this.transitionEngine = transitionEngine;
        this.accountingService = accountingService;
        this.refundWorker = refundWorker;
        this.txTemplate = txTemplate;
        this.metrics = metricsProvider != null ? metricsProvider.getIfAvailable() : null;
    }

    public FinancialReconciliationWorker(
            JdbcTemplate jdbc,
            PaymentProcessor processor,
            TransitionEngine transitionEngine,
            OrderFinancialAccountingService accountingService,
            RefundWorker refundWorker,
            TransactionTemplate txTemplate) {
        this(jdbc, processor, transitionEngine, accountingService, refundWorker, txTemplate, null);
    }

    public FinancialReconciliationWorker(
            JdbcTemplate jdbc,
            PaymentProcessor processor,
            TransitionEngine transitionEngine,
            OrderFinancialAccountingService accountingService,
            RefundWorker refundWorker) {
        this(jdbc, processor, transitionEngine, accountingService, refundWorker, null);
    }

    public FinancialReconciliationWorker(
            JdbcTemplate jdbc,
            PaymentProcessor processor,
            TransitionEngine transitionEngine,
            OrderFinancialAccountingService accountingService) {
        this(jdbc, processor, transitionEngine, accountingService, null, null);
    }

    public record ClaimedCheck(String entityType, UUID entityId, long fencingToken) {}

    public List<ClaimedCheck> claimChecks(String ownerId, String entityType, int limit) {
        return jdbc.query("""
                WITH cte AS (
                    SELECT entity_type, entity_id FROM financial_reconciliation_checks
                    WHERE entity_type = ?
                      AND (locked_until IS NULL OR locked_until < NOW())
                    ORDER BY last_checked_at ASC
                    LIMIT ?
                    FOR UPDATE SKIP LOCKED
                )
                UPDATE financial_reconciliation_checks c
                SET locked_by = ?,
                    locked_until = NOW() + INTERVAL '30 seconds',
                    fencing_token = fencing_token + 1
                FROM cte WHERE c.entity_type = cte.entity_type AND c.entity_id = cte.entity_id
                RETURNING c.entity_type, c.entity_id, c.fencing_token
                """,
                (rs, i) -> new ClaimedCheck(rs.getString("entity_type"), rs.getObject("entity_id", UUID.class), rs.getLong("fencing_token")),
                entityType, limit, ownerId);
    }

    public int completeCheckFenced(String entityType, UUID entityId, String outcome, String ownerId, long fencingToken) {
        return jdbc.update("""
                UPDATE financial_reconciliation_checks
                SET outcome = ?, last_checked_at = NOW(), check_count = check_count + 1,
                    locked_by = NULL, locked_until = NULL
                WHERE entity_type = ? AND entity_id = ? AND locked_by = ? AND fencing_token = ? AND locked_until > NOW()
                """, outcome, entityType, entityId, ownerId, fencingToken);
    }

    record Candidate(UUID id, UUID orderId, UUID paymentId, String status,
                     String operation, String reference, long amount, String currency) {}

    @Scheduled(fixedDelayString = "${payonce.financial-audit.interval-ms:60000}")
    public void audit() {
        scan(false);
        scan(true);
        discoverUnknownProcessorTransactions();
    }

    public void discoverUnknownProcessorTransactions() {
        discoverLedgerPages(false);
        discoverLedgerPages(true);
    }

    private void discoverLedgerPages(boolean refund) {
        String entityType = refund ? "REFUND" : "PAYMENT";
        String cursor = jdbc.query(
                "SELECT next_cursor FROM reconciliation_discovery_state WHERE entity_type = ?",
                rs -> rs.next() ? rs.getString("next_cursor") : "0",
                entityType);
        if (cursor == null || cursor.isBlank()) cursor = "0";
        int maxPages = 10;
        for (int page = 0; page < maxPages; page++) {
            var res = refund ? processor.discoverRefunds(cursor, 50) : processor.discoverPayments(cursor, 50);
            for (var item : res.items()) {
                String entityId = refund ? item.refundId() : item.paymentId();
                if (entityId == null) continue;
                String checkSql = refund
                        ? "SELECT COUNT(*) FROM refunds WHERE id::text = ?"
                        : "SELECT COUNT(*) FROM payment_attempts WHERE id::text = ?";
                Integer exists = jdbc.queryForObject(checkSql, Integer.class, entityId);
                if (exists == null || exists == 0) {
                    String classification = refund ? "UNKNOWN_PROCESSOR_REFUND" : "UNKNOWN_PROCESSOR_PAYMENT";
                    jdbc.update("""
                            INSERT INTO financial_reconciliation_findings (id, entity_type, entity_id, classification, severity, evidence_summary)
                            VALUES (?, ?, ?, ?, 'HIGH', ?)
                            ON CONFLICT (entity_type, entity_id, classification) WHERE status IN ('OPEN', 'RECOVERING', 'MANUAL_REVIEW')
                            DO UPDATE SET last_detected_at = NOW(), detection_count = financial_reconciliation_findings.detection_count + 1
                            """, UUID.randomUUID(), entityType, entityId, classification, "op=" + item.operationId());
                }
            }
            if (!res.hasMore() || res.nextCursor() == null || res.nextCursor().equals(cursor)) {
                jdbc.update("""
                        INSERT INTO reconciliation_discovery_state (entity_type, next_cursor, updated_at)
                        VALUES (?, '0', NOW())
                        ON CONFLICT (entity_type) DO UPDATE SET next_cursor = '0', updated_at = NOW()
                        """, entityType);
                break;
            }
            cursor = res.nextCursor();
            jdbc.update("""
                    INSERT INTO reconciliation_discovery_state (entity_type, next_cursor, updated_at)
                    VALUES (?, ?, NOW())
                    ON CONFLICT (entity_type) DO UPDATE SET next_cursor = EXCLUDED.next_cursor, updated_at = NOW()
                    """, entityType, cursor);
        }
    }

    private void scan(boolean refund) {
        String type = refund ? "REFUND" : "PAYMENT";
        if (refund) {
            jdbc.update("""
                    INSERT INTO financial_reconciliation_checks (entity_type, entity_id, order_id, outcome, last_checked_at)
                    SELECT 'REFUND', r.id, r.order_id, 'PENDING', '1970-01-01T00:00:00Z'::timestamptz
                    FROM refunds r
                    WHERE r.updated_at < NOW() - INTERVAL '30 seconds'
                    ON CONFLICT (entity_type, entity_id) DO NOTHING
                    """);
        } else {
            jdbc.update("""
                    INSERT INTO financial_reconciliation_checks (entity_type, entity_id, order_id, outcome, last_checked_at)
                    SELECT 'PAYMENT', p.id, p.order_id, 'PENDING', '1970-01-01T00:00:00Z'::timestamptz
                    FROM payment_attempts p
                    WHERE p.updated_at < NOW() - INTERVAL '30 seconds'
                    ON CONFLICT (entity_type, entity_id) DO NOTHING
                    """);
        }

        List<ClaimedCheck> claims = claimChecks(workerId, type, 10);
        for (ClaimedCheck claim : claims) {
            String candidateSql = refund ? """
                    SELECT r.id, r.order_id, r.payment_attempt_id AS payment_id, r.status,
                           r.external_operation_id, r.processor_ref, r.amount_paise, r.currency
                    FROM refunds r WHERE r.id = ?
                    """ : """
                    SELECT p.id, p.order_id, p.id AS payment_id, p.status,
                           p.external_operation_id, p.processor_ref, p.amount_paise, o.currency
                    FROM payment_attempts p JOIN orders o ON o.id = p.order_id
                    WHERE p.id = ?
                    """;
            var rows = jdbc.query(candidateSql, (rs, n) -> new Candidate(
                    rs.getObject("id", UUID.class), rs.getObject("order_id", UUID.class),
                    rs.getObject("payment_id", UUID.class), rs.getString("status"),
                    rs.getString("external_operation_id"), rs.getString("processor_ref"),
                    rs.getLong("amount_paise"), rs.getString("currency")), claim.entityId());
            if (rows.isEmpty()) continue;
            Candidate c = rows.getFirst();

            ProcessorResponse response = refund ? processor.retrieveRefundStatus(c.id())
                    : processor.retrievePaymentStatus(c.id());
            String initialOutcome = classify(c, response, refund);

            Runnable persist = () -> {
                Integer owned = jdbc.queryForObject("""
                        SELECT COUNT(*) FROM financial_reconciliation_checks
                        WHERE entity_type = ? AND entity_id = ? AND locked_by = ? AND fencing_token = ? AND locked_until > NOW()
                        """, Integer.class, type, c.id(), workerId, claim.fencingToken());
                if (owned == null || owned == 0) {
                    return;
                }

                String finalOutcome = initialOutcome;
                if ("PROCESSOR_SUCCESS_LOCAL_UNRESOLVED".equals(finalOutcome) && refund && refundWorker != null) {
                    var claimedOpt = refundWorker.claimRefundTaskById(workerId, c.id());
                    if (claimedOpt.isPresent()) {
                        boolean completed = refundWorker.applyTerminalRefundAndCompleteFenced(
                                claimedOpt.get(), workerId, "SUCCEEDED", response.processorRef());
                        if (completed) {
                            finalOutcome = "CONSISTENT";
                        }
                    }
                } else if ("PROCESSOR_SUCCESS_LOCAL_UNRESOLVED".equals(finalOutcome) && !refund) {
                    var res = transitionEngine.applyPaymentObservation(new PaymentObservation(
                            response.provider(), c.orderId(), c.id(), response.operationId(), response.processorRef(),
                            response.status(), response.amountPaise(), response.currency(),
                            ObservationSource.RECONCILIATION, null, Instant.now(), "reconcile-" + c.id()));
                    finalOutcome = switch (res.outcome()) {
                        case APPLIED, IDEMPOTENT_NOOP -> "CONSISTENT";
                        case DUPLICATE_COLLECTION_DETECTED -> "DUPLICATE_COLLECTION_DETECTED";
                        case REJECTED_EVIDENCE -> "EVIDENCE_MISMATCH";
                        case STALE_IGNORED -> "STATUS_DIFFERENCE_REVIEW";
                    };
                }

                int updated = completeCheckFenced(type, c.id(), finalOutcome, workerId, claim.fencingToken());
                if (updated == 0) {
                    return;
                }
                if (metrics != null) {
                    try { metrics.recordReconciliationCheck(finalOutcome); } catch (Exception ignored) {}
                }
                if ("CONSISTENT".equals(finalOutcome)) {
                    jdbc.update("""
                            UPDATE financial_reconciliation_findings
                            SET status = 'RESOLVED', resolved_at = NOW(), resolution_reason = 'Reconciled consistent'
                            WHERE entity_type = ? AND entity_id = ? AND status IN ('OPEN', 'RECOVERING', 'MANUAL_REVIEW')
                            """, type, c.id().toString());
                } else {
                    String severity = ("LOCAL_SUCCESS_CONFLICT".equals(finalOutcome) || "EVIDENCE_MISMATCH".equals(finalOutcome)
                            || ("PROCESSOR_NOT_FOUND_REVIEW".equals(finalOutcome) && "SUCCEEDED".equals(c.status()))) ? "HIGH" : "MEDIUM";
                    jdbc.update("""
                            INSERT INTO financial_reconciliation_findings (id, entity_type, entity_id, order_id, classification, severity, evidence_summary)
                            VALUES (?, ?, ?, ?, ?, ?, ?)
                            ON CONFLICT (entity_type, entity_id, classification) WHERE status IN ('OPEN', 'RECOVERING', 'MANUAL_REVIEW')
                            DO UPDATE SET last_detected_at = NOW(), detection_count = financial_reconciliation_findings.detection_count + 1, severity = EXCLUDED.severity, evidence_summary = EXCLUDED.evidence_summary
                            """, UUID.randomUUID(), type, c.id().toString(), c.orderId(), finalOutcome, severity, "outcome=" + finalOutcome);
                }
                if (c.orderId() != null) {
                    accountingService.computeAndPersist(c.orderId());
                }
            };
            if (txTemplate != null) {
                txTemplate.executeWithoutResult(status -> persist.run());
            } else {
                persist.run();
            }
        }
    }

    static String classify(Candidate c, ProcessorResponse r, boolean refund) {
        if (r == null) return "PROCESSOR_UNAVAILABLE";
        if (r.status() == NormalizedStatus.UNKNOWN || r.status() == NormalizedStatus.TEMPORARY_UNAVAILABLE) {
            return "HTTP_404".equals(r.rawDetail()) ? "PROCESSOR_NOT_FOUND_REVIEW" : "PROCESSOR_UNAVAILABLE";
        }
        if (!"MOCK".equals(r.provider()) || !c.paymentId().toString().equals(r.paymentId())
                || (refund && !c.id().toString().equals(r.refundId()))
                || c.amount() != r.amountPaise() || !Objects.equals(c.currency(), r.currency())) {
            return "EVIDENCE_MISMATCH";
        }
        if (c.operation() == null || c.operation().isBlank() || !c.operation().equals(r.operationId())) {
            return "OPERATION_ID_MISMATCH";
        }
        if (r.status() == NormalizedStatus.SUCCEEDED && (r.processorRef() == null || r.processorRef().isBlank())) {
            return "EVIDENCE_MISMATCH";
        }
        if (c.reference() != null && !c.reference().equals(r.processorRef())) return "EVIDENCE_MISMATCH";
        if ("SUCCEEDED".equals(c.status()) && r.status() != NormalizedStatus.SUCCEEDED) return "LOCAL_SUCCESS_CONFLICT";
        if (r.status() == NormalizedStatus.SUCCEEDED && !"SUCCEEDED".equals(c.status())) return "PROCESSOR_SUCCESS_LOCAL_UNRESOLVED";
        if (r.status().name().equals(c.status())) return "CONSISTENT";
        return "STATUS_DIFFERENCE_REVIEW";
    }
}
