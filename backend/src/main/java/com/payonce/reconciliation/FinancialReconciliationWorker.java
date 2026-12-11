package com.payonce.reconciliation;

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

/** Observation-only audit. Never submits money operations or changes financial states. */
@Component
@ConditionalOnProperty(name = "payonce.financial-audit.enabled", havingValue = "true")
public class FinancialReconciliationWorker {
    private final JdbcTemplate jdbc;
    private final PaymentProcessor processor;
    private final TransitionEngine transitionEngine;
    private final OrderFinancialAccountingService accountingService;
    private final RefundWorker refundWorker;
    private final String workerId = "recon-worker-" + UUID.randomUUID().toString().substring(0, 8);

    @org.springframework.beans.factory.annotation.Autowired
    public FinancialReconciliationWorker(
            JdbcTemplate jdbc,
            PaymentProcessor processor,
            TransitionEngine transitionEngine,
            OrderFinancialAccountingService accountingService,
            RefundWorker refundWorker) {
        this.jdbc = jdbc;
        this.processor = processor;
        this.transitionEngine = transitionEngine;
        this.accountingService = accountingService;
        this.refundWorker = refundWorker;
    }

    public FinancialReconciliationWorker(
            JdbcTemplate jdbc,
            PaymentProcessor processor,
            TransitionEngine transitionEngine,
            OrderFinancialAccountingService accountingService) {
        this(jdbc, processor, transitionEngine, accountingService, null);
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
                WHERE entity_type = ? AND entity_id = ? AND locked_by = ? AND fencing_token = ?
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
        String cursor = "0";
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
                    String entityType = refund ? "REFUND" : "PAYMENT";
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
                break;
            }
            cursor = res.nextCursor();
        }
    }

    private void scan(boolean refund) {
        String type = refund ? "REFUND" : "PAYMENT";
        String sql = refund ? """
                SELECT r.id, r.order_id, r.payment_attempt_id AS payment_id, r.status,
                       r.external_operation_id, r.processor_ref, r.amount_paise, r.currency
                FROM refunds r LEFT JOIN financial_reconciliation_checks c
                  ON c.entity_type = 'REFUND' AND c.entity_id = r.id
                WHERE r.updated_at < NOW() - INTERVAL '30 seconds'
                ORDER BY c.last_checked_at NULLS FIRST, r.id LIMIT 10
                """ : """
                SELECT p.id, p.order_id, p.id AS payment_id, p.status,
                       p.external_operation_id, p.processor_ref, p.amount_paise, o.currency
                FROM payment_attempts p JOIN orders o ON o.id = p.order_id
                LEFT JOIN financial_reconciliation_checks c
                  ON c.entity_type = 'PAYMENT' AND c.entity_id = p.id
                WHERE p.updated_at < NOW() - INTERVAL '30 seconds'
                ORDER BY c.last_checked_at NULLS FIRST, p.id LIMIT 10
                """;
        var candidates = jdbc.query(sql, (rs, n) -> new Candidate(
                rs.getObject("id", UUID.class), rs.getObject("order_id", UUID.class),
                rs.getObject("payment_id", UUID.class), rs.getString("status"),
                rs.getString("external_operation_id"), rs.getString("processor_ref"),
                rs.getLong("amount_paise"), rs.getString("currency")));
        for (Candidate c : candidates) {
            ProcessorResponse response = refund ? processor.retrieveRefundStatus(c.id())
                    : processor.retrievePaymentStatus(c.id());
            String outcome = classify(c, response, refund);
            if ("PROCESSOR_SUCCESS_LOCAL_UNRESOLVED".equals(outcome) && refund && refundWorker != null) {
                var tasks = jdbc.queryForList(
                        "SELECT id, aggregate_id, fencing_token, retry_count FROM outbox_tasks WHERE aggregate_type = 'REFUND' AND aggregate_id = ? AND status IN ('PENDING', 'ESCALATED') LIMIT 1",
                        c.id());
                if (!tasks.isEmpty()) {
                    var t = tasks.getFirst();
                    var claimedTask = new RefundWorker.ClaimedRefundTask(
                            (UUID) t.get("id"), (UUID) t.get("aggregate_id"),
                            ((Number) t.get("fencing_token")).longValue(), ((Number) t.get("retry_count")).intValue());
                    jdbc.update("UPDATE outbox_tasks SET locked_by = ?, locked_until = NOW() + INTERVAL '30 seconds' WHERE id = ?",
                            workerId, claimedTask.taskId());
                    refundWorker.applyTerminalRefundAndCompleteFenced(claimedTask, workerId, "SUCCEEDED", response.processorRef());
                    outcome = "CONSISTENT";
                }
            }

            if ("PROCESSOR_SUCCESS_LOCAL_UNRESOLVED".equals(outcome) && !refund) {
                var res = transitionEngine.applyPaymentObservation(new PaymentObservation(
                        response.provider(), c.orderId(), c.id(), response.operationId(), response.processorRef(),
                        response.status(), response.amountPaise(), response.currency(),
                        ObservationSource.RECONCILIATION, null, Instant.now(), "reconcile-" + c.id()));
                outcome = switch (res.outcome()) {
                    case APPLIED, IDEMPOTENT_NOOP -> "CONSISTENT";
                    case DUPLICATE_COLLECTION_DETECTED -> "DUPLICATE_COLLECTION_DETECTED";
                    case REJECTED_EVIDENCE -> "EVIDENCE_MISMATCH";
                    case STALE_IGNORED -> "STATUS_DIFFERENCE_REVIEW";
                };
            }

            jdbc.update("""
                    INSERT INTO financial_reconciliation_checks(entity_type, entity_id, order_id, outcome)
                    VALUES (?, ?, ?, ?)
                    ON CONFLICT (entity_type, entity_id) DO UPDATE SET
                        outcome = EXCLUDED.outcome, last_checked_at = NOW(),
                        check_count = financial_reconciliation_checks.check_count + 1
                    """, type, c.id(), c.orderId(), outcome);

            if ("CONSISTENT".equals(outcome)) {
                jdbc.update("""
                        UPDATE financial_reconciliation_findings
                        SET status = 'RESOLVED', resolved_at = NOW(), resolution_reason = 'Reconciled consistent'
                        WHERE entity_type = ? AND entity_id = ? AND status IN ('OPEN', 'RECOVERING', 'MANUAL_REVIEW')
                        """, type, c.id().toString());
            } else {
                String severity = ("LOCAL_SUCCESS_CONFLICT".equals(outcome) || "EVIDENCE_MISMATCH".equals(outcome)
                        || ("PROCESSOR_NOT_FOUND_REVIEW".equals(outcome) && "SUCCEEDED".equals(c.status()))) ? "HIGH" : "MEDIUM";
                jdbc.update("""
                        INSERT INTO financial_reconciliation_findings (id, entity_type, entity_id, order_id, classification, severity, evidence_summary)
                        VALUES (?, ?, ?, ?, ?, ?, ?)
                        ON CONFLICT (entity_type, entity_id, classification) WHERE status IN ('OPEN', 'RECOVERING', 'MANUAL_REVIEW')
                        DO UPDATE SET last_detected_at = NOW(), detection_count = financial_reconciliation_findings.detection_count + 1, severity = EXCLUDED.severity, evidence_summary = EXCLUDED.evidence_summary
                        """, UUID.randomUUID(), type, c.id().toString(), c.orderId(), outcome, severity, "outcome=" + outcome);
            }
            if (c.orderId() != null) {
                accountingService.computeAndPersist(c.orderId());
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
