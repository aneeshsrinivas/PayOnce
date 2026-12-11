package com.payonce.security;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/v1/merchant")
public class MerchantController {
    private final JdbcTemplate jdbc;
    private final MerchantContext merchantContext;

    public MerchantController(JdbcTemplate jdbc, MerchantContext merchantContext) {
        this.jdbc = jdbc;
        this.merchantContext = merchantContext;
    }

    @GetMapping("/overview")
    public Map<String, Object> overview(Authentication auth) {
        UUID merchantId = merchantContext.requireMerchantId(auth);
        Map<String, Object> counts = jdbc.queryForMap("""
                SELECT COUNT(*) AS total_orders,
                       COUNT(*) FILTER (WHERE status = 'PAID') AS paid_orders,
                       COUNT(*) FILTER (WHERE status IN ('PENDING', 'INITIATED', 'SUBMITTING', 'NEEDS_RECONCILIATION')) AS pending_orders,
                       COUNT(*) FILTER (WHERE status = 'FAILED') AS failed_orders
                FROM orders WHERE merchant_id = ?
                """, merchantId);
        Map<String, Object> totals = jdbc.queryForMap("""
                SELECT COALESCE(SUM(s.gross_collected_paise), 0) AS gross_paise,
                       COALESCE(SUM(s.refunded_paise), 0) AS refunded_paise,
                       COALESCE(SUM(s.net_collected_paise), 0) AS net_paise
                FROM order_financial_summaries s
                JOIN orders o ON o.id = s.order_id
                WHERE o.merchant_id = ?
                """, merchantId);
        Integer openFindings = jdbc.queryForObject("""
                SELECT COUNT(*) FROM financial_reconciliation_findings f
                JOIN orders o ON o.id = f.order_id
                WHERE o.merchant_id = ? AND f.status IN ('OPEN', 'RECOVERING', 'MANUAL_REVIEW')
                """, Integer.class, merchantId);
        return Map.of(
                "totalOrders", ((Number) counts.get("total_orders")).longValue(),
                "paidOrders", ((Number) counts.get("paid_orders")).longValue(),
                "pendingOrders", ((Number) counts.get("pending_orders")).longValue(),
                "failedOrders", ((Number) counts.get("failed_orders")).longValue(),
                "recordedGrossPaise", ((Number) totals.get("gross_paise")).longValue(),
                "recordedRefundedPaise", ((Number) totals.get("refunded_paise")).longValue(),
                "recordedNetPaise", ((Number) totals.get("net_paise")).longValue(),
                "openFindingsCount", openFindings != null ? openFindings : 0,
                "evidenceNote", "Recorded totals are derived from local records."
        );
    }

    @GetMapping("/transactions")
    public List<Map<String, Object>> listTransactions(Authentication auth) {
        UUID merchantId = merchantContext.requireMerchantId(auth);
        return jdbc.queryForList("""
                SELECT p.id, p.order_id, p.amount_paise, o.currency, p.status,
                       p.processor_ref, p.external_operation_id, p.created_at, p.updated_at
                FROM payment_attempts p
                JOIN orders o ON o.id = p.order_id
                WHERE o.merchant_id = ?
                ORDER BY p.created_at DESC
                LIMIT 100
                """, merchantId);
    }

    @GetMapping("/refunds")
    public List<Map<String, Object>> listRefunds(Authentication auth) {
        UUID merchantId = merchantContext.requireMerchantId(auth);
        return jdbc.queryForList("""
                SELECT r.id, r.order_id, r.payment_attempt_id, r.amount_paise, r.currency,
                       r.status, r.processor_ref, r.created_at, r.updated_at
                FROM refunds r
                JOIN orders o ON o.id = r.order_id
                WHERE o.merchant_id = ?
                ORDER BY r.created_at DESC
                LIMIT 100
                """, merchantId);
    }

    @GetMapping("/orders")
    public List<Map<String, Object>> listOrders(Authentication auth) {
        UUID merchantId = merchantContext.requireMerchantId(auth);
        return jdbc.queryForList("""
                SELECT id, stall_id, amount_paise, currency, status, created_at, expires_at
                FROM orders
                WHERE merchant_id = ?
                ORDER BY created_at DESC
                LIMIT 100
                """, merchantId);
    }

    @GetMapping("/orders/{orderId}")
    public Map<String, Object> getOrder(@PathVariable UUID orderId, Authentication auth) {
        UUID merchantId = merchantContext.requireMerchantId(auth);
        var rows = jdbc.queryForList("""
                SELECT id, stall_id, amount_paise, currency, status, created_at, expires_at
                FROM orders
                WHERE id = ? AND merchant_id = ?
                """, orderId, merchantId);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found");
        }
        return rows.getFirst();
    }

    @GetMapping("/reconciliation/findings")
    public List<Map<String, Object>> listFindings(Authentication auth) {
        UUID merchantId = merchantContext.requireMerchantId(auth);
        return jdbc.queryForList("""
                SELECT f.id, f.entity_type, f.entity_id, f.order_id, f.classification, f.severity, f.status, f.evidence_summary, f.last_detected_at
                FROM financial_reconciliation_findings f
                JOIN orders o ON o.id = f.order_id
                WHERE o.merchant_id = ?
                ORDER BY f.last_detected_at DESC
                LIMIT 100
                """, merchantId);
    }

    @GetMapping("/accounting/summaries")
    public List<Map<String, Object>> listAccountingSummaries(Authentication auth) {
        UUID merchantId = merchantContext.requireMerchantId(auth);
        return jdbc.query("""
                SELECT s.order_id, s.expected_amount_paise, s.distinct_collections_count,
                       s.gross_collected_paise, s.successful_refunds_count, s.refunded_paise,
                       s.net_collected_paise, s.classification, s.updated_at
                FROM order_financial_summaries s
                JOIN orders o ON o.id = s.order_id
                WHERE o.merchant_id = ?
                ORDER BY s.updated_at DESC
                LIMIT 100
                """, (rs, i) -> Map.of(
                "orderId", rs.getObject("order_id", UUID.class),
                "expectedAmountPaise", rs.getLong("expected_amount_paise"),
                "recordedCollectionsCount", rs.getInt("distinct_collections_count"),
                "recordedGrossPaise", rs.getLong("gross_collected_paise"),
                "recordedRefundsCount", rs.getInt("successful_refunds_count"),
                "recordedRefundedPaise", rs.getLong("refunded_paise"),
                "recordedNetPaise", rs.getLong("net_collected_paise"),
                "classification", rs.getString("classification"),
                "evidenceNote", "Recorded totals are derived from local records; see classification for independent processor verification status",
                "updatedAt", rs.getTimestamp("updated_at").toInstant()
        ), merchantId);
    }
}
