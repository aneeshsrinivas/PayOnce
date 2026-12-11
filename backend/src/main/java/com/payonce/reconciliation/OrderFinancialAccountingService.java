package com.payonce.reconciliation;

import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OrderFinancialAccountingService {

    public record OrderSummary(
            UUID orderId,
            long expectedAmountPaise,
            int distinctCollectionsCount,
            long grossCollectedPaise,
            int successfulRefundsCount,
            long refundedPaise,
            long netCollectedPaise,
            String classification,
            UUID acceptedAttemptId) {}

    private final JdbcTemplate jdbc;

    public OrderFinancialAccountingService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public OrderSummary computeAndPersist(UUID orderId) {
        Map<String, Object> order = jdbc.queryForMap(
                "SELECT id, amount_paise, status, accepted_attempt_id FROM orders WHERE id = ?", orderId);
        long expected = ((Number) order.get("amount_paise")).longValue();
        String orderStatus = (String) order.get("status");
        UUID acceptedAttemptId = (UUID) order.get("accepted_attempt_id");

        Map<String, Object> col = jdbc.queryForMap("""
                SELECT COUNT(DISTINCT COALESCE(external_operation_id, id::text)) AS cnt,
                       COALESCE(SUM(amount_paise), 0) AS gross
                FROM (
                    SELECT DISTINCT ON (COALESCE(external_operation_id, id::text))
                           id, external_operation_id, amount_paise
                    FROM payment_attempts
                    WHERE order_id = ? AND status = 'SUCCEEDED'
                ) d
                """, orderId);
        int colCount = ((Number) col.get("cnt")).intValue();
        long gross = ((Number) col.get("gross")).longValue();

        Map<String, Object> ref = jdbc.queryForMap("""
                SELECT COUNT(*) AS cnt, COALESCE(SUM(amount_paise), 0) AS total
                FROM refunds
                WHERE order_id = ? AND status = 'SUCCEEDED'
                """, orderId);
        int refCount = ((Number) ref.get("cnt")).intValue();
        long refunded = ((Number) ref.get("total")).longValue();

        Integer outstandingRefunds = jdbc.queryForObject(
                "SELECT COUNT(*) FROM refunds WHERE order_id = ? AND status NOT IN ('SUCCEEDED', 'CANCELLED')",
                Integer.class, orderId);
        Integer conflictFindings = jdbc.queryForObject(
                "SELECT COUNT(*) FROM financial_reconciliation_findings WHERE order_id = ? AND status IN ('OPEN', 'RECOVERING', 'MANUAL_REVIEW') AND classification IN ('LOCAL_SUCCESS_CONFLICT', 'EVIDENCE_MISMATCH', 'OPERATION_ID_MISMATCH')",
                Integer.class, orderId);
        Integer openFindings = jdbc.queryForObject(
                "SELECT COUNT(*) FROM financial_reconciliation_findings WHERE order_id = ? AND status IN ('OPEN', 'RECOVERING', 'MANUAL_REVIEW')",
                Integer.class, orderId);
        Integer relevantEntities = jdbc.queryForObject(
                "SELECT (SELECT COUNT(*) FROM payment_attempts WHERE order_id = ? AND status IN ('SUCCEEDED','PENDING','UNKNOWN','SUBMITTING')) + (SELECT COUNT(*) FROM refunds WHERE order_id = ?)",
                Integer.class, orderId, orderId);
        Integer unverifiedPayments = jdbc.queryForObject("""
                SELECT COUNT(*) FROM payment_attempts p
                WHERE p.order_id = ? AND p.status IN ('SUCCEEDED','PENDING','UNKNOWN','SUBMITTING')
                  AND NOT EXISTS (
                      SELECT 1 FROM financial_reconciliation_checks c
                      WHERE c.entity_type = 'PAYMENT' AND c.entity_id = p.id AND c.order_id = p.order_id
                        AND c.outcome = 'CONSISTENT' AND c.last_checked_at >= NOW() - INTERVAL '24 hours'
                  )
                """, Integer.class, orderId);
        Integer unverifiedRefunds = jdbc.queryForObject("""
                SELECT COUNT(*) FROM refunds r
                WHERE r.order_id = ?
                  AND NOT EXISTS (
                      SELECT 1 FROM financial_reconciliation_checks c
                      WHERE c.entity_type = 'REFUND' AND c.entity_id = r.id AND c.order_id = r.order_id
                        AND c.outcome = 'CONSISTENT' AND c.last_checked_at >= NOW() - INTERVAL '24 hours'
                  )
                """, Integer.class, orderId);
        boolean allEntitiesFreshlyVerified = relevantEntities != null && relevantEntities > 0
                && (unverifiedPayments == null || unverifiedPayments == 0)
                && (unverifiedRefunds == null || unverifiedRefunds == 0);

        long net = gross - refunded;
        String classification;
        if (conflictFindings != null && conflictFindings > 0) {
            classification = "IDENTITY_CONFLICT";
        } else if (outstandingRefunds != null && outstandingRefunds > 0) {
            classification = "REFUND_OUTSTANDING";
        } else if (openFindings != null && openFindings > 0) {
            classification = "EVIDENCE_INCOMPLETE";
        } else if ("PENDING".equals(orderStatus) || "NEEDS_RECONCILIATION".equals(orderStatus)) {
            classification = "EVIDENCE_INCOMPLETE";
        } else if ("PAID".equals(orderStatus) && !allEntitiesFreshlyVerified) {
            classification = "EVIDENCE_INCOMPLETE";
        } else if (net > expected) {
            classification = "OVERCOLLECTED";
        } else if ("PAID".equals(orderStatus) && net < expected) {
            classification = "UNDERCOLLECTED";
        } else {
            classification = "CONSISTENT";
        }

        jdbc.update("""
                INSERT INTO order_financial_summaries (
                    order_id, expected_amount_paise, distinct_collections_count,
                    gross_collected_paise, successful_refunds_count, refunded_paise,
                    net_collected_paise, classification, accepted_attempt_id, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NOW())
                ON CONFLICT (order_id) DO UPDATE SET
                    expected_amount_paise = EXCLUDED.expected_amount_paise,
                    distinct_collections_count = EXCLUDED.distinct_collections_count,
                    gross_collected_paise = EXCLUDED.gross_collected_paise,
                    successful_refunds_count = EXCLUDED.successful_refunds_count,
                    refunded_paise = EXCLUDED.refunded_paise,
                    net_collected_paise = EXCLUDED.net_collected_paise,
                    classification = EXCLUDED.classification,
                    accepted_attempt_id = EXCLUDED.accepted_attempt_id,
                    updated_at = NOW()
                """, orderId, expected, colCount, gross, refCount, refunded, net, classification, acceptedAttemptId);

        return new OrderSummary(orderId, expected, colCount, gross, refCount, refunded, net, classification, acceptedAttemptId);
    }
}
