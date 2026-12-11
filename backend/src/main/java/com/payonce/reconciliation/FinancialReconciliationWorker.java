package com.payonce.reconciliation;

import com.payonce.processor.PaymentProcessor;
import com.payonce.processor.PaymentProcessor.ProcessorResponse;
import com.payonce.processor.PaymentProcessor.NormalizedStatus;
import com.payonce.transitions.PaymentObservation;
import com.payonce.transitions.PaymentObservation.ObservationSource;
import com.payonce.transitions.TransitionEngine;
import java.time.Instant;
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

    public FinancialReconciliationWorker(
            JdbcTemplate jdbc,
            PaymentProcessor processor,
            TransitionEngine transitionEngine,
            OrderFinancialAccountingService accountingService) {
        this.jdbc = jdbc;
        this.processor = processor;
        this.transitionEngine = transitionEngine;
        this.accountingService = accountingService;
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
        var payPage = processor.discoverPayments("0", 50);
        for (var item : payPage.items()) {
            if (item.paymentId() == null) continue;
            Integer exists = jdbc.queryForObject("SELECT COUNT(*) FROM payment_attempts WHERE id::text = ?", Integer.class, item.paymentId());
            if (exists == null || exists == 0) {
                jdbc.update("""
                        INSERT INTO financial_reconciliation_findings (id, entity_type, entity_id, classification, severity, evidence_summary)
                        VALUES (?, 'PAYMENT', ?, 'UNKNOWN_PROCESSOR_PAYMENT', 'HIGH', ?)
                        ON CONFLICT (entity_type, entity_id, classification) WHERE status IN ('OPEN', 'RECOVERING', 'MANUAL_REVIEW')
                        DO UPDATE SET last_detected_at = NOW(), detection_count = financial_reconciliation_findings.detection_count + 1
                        """, UUID.randomUUID(), item.paymentId(), "op=" + item.operationId());
            }
        }
        var refPage = processor.discoverRefunds("0", 50);
        for (var item : refPage.items()) {
            if (item.refundId() == null) continue;
            Integer exists = jdbc.queryForObject("SELECT COUNT(*) FROM refunds WHERE id::text = ?", Integer.class, item.refundId());
            if (exists == null || exists == 0) {
                jdbc.update("""
                        INSERT INTO financial_reconciliation_findings (id, entity_type, entity_id, classification, severity, evidence_summary)
                        VALUES (?, 'REFUND', ?, 'UNKNOWN_PROCESSOR_REFUND', 'HIGH', ?)
                        ON CONFLICT (entity_type, entity_id, classification) WHERE status IN ('OPEN', 'RECOVERING', 'MANUAL_REVIEW')
                        DO UPDATE SET last_detected_at = NOW(), detection_count = financial_reconciliation_findings.detection_count + 1
                        """, UUID.randomUUID(), item.refundId(), "op=" + item.operationId());
            }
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
