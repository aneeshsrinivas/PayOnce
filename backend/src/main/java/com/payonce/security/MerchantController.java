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
