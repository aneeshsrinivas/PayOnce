package com.payonce.risk;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class RiskFeatureExtractor {

    private final JdbcTemplate jdbcTemplate;

    public RiskFeatureExtractor(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Extracts merchant-scoped pre-payment features strictly before {@code assessedAt}.
     * Uncertain (UNKNOWN) attempts are excluded from authoritative failed counts.
     */
    public RiskFeatureSnapshot extract(UUID merchantId, UUID currentAttemptId, long amountPaise, Instant assessedAt) {
        Timestamp cutoff = Timestamp.from(assessedAt);
        Timestamp fiveMinAgo = Timestamp.from(assessedAt.minusSeconds(300));
        Timestamp oneHourAgo = Timestamp.from(assessedAt.minusSeconds(3600));

        Integer count5m = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM payment_attempts pa " +
                        "JOIN orders o ON o.id = pa.order_id " +
                        "WHERE o.merchant_id = ? AND pa.id <> ? AND pa.created_at >= ? AND pa.created_at < ?",
                Integer.class, merchantId, currentAttemptId, fiveMinAgo, cutoff);

        Integer count1h = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM payment_attempts pa " +
                        "JOIN orders o ON o.id = pa.order_id " +
                        "WHERE o.merchant_id = ? AND pa.id <> ? AND pa.created_at >= ? AND pa.created_at < ?",
                Integer.class, merchantId, currentAttemptId, oneHourAgo, cutoff);

        Integer failed1h = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM payment_attempts pa " +
                        "JOIN orders o ON o.id = pa.order_id " +
                        "WHERE o.merchant_id = ? AND pa.id <> ? AND pa.status = 'FAILED' " +
                        "AND pa.created_at >= ? AND pa.created_at < ?",
                Integer.class, merchantId, currentAttemptId, oneHourAgo, cutoff);

        Double avgAmount = jdbcTemplate.queryForObject(
                "SELECT AVG(pa.amount_paise) FROM payment_attempts pa " +
                        "JOIN orders o ON o.id = pa.order_id " +
                        "WHERE o.merchant_id = ? AND pa.id <> ? AND pa.created_at < ?",
                Double.class, merchantId, currentAttemptId, cutoff);

        Timestamp prevTs = jdbcTemplate.queryForObject(
                "SELECT MAX(pa.created_at) FROM payment_attempts pa " +
                        "JOIN orders o ON o.id = pa.order_id " +
                        "WHERE o.merchant_id = ? AND pa.id <> ? AND pa.created_at < ?",
                Timestamp.class, merchantId, currentAttemptId, cutoff);

        int c5m = count5m != null ? count5m : 0;
        int c1h = count1h != null ? count1h : 0;
        int f1h = failed1h != null ? failed1h : 0;
        double failureRatio = c1h > 0 ? Math.min(1.0, Math.max(0.0, (double) f1h / c1h)) : 0.0;

        boolean historyAvailable = avgAmount != null && avgAmount > 0.0 && prevTs != null;
        double amountRatio = historyAvailable ? Math.min(1000.0, amountPaise / avgAmount) : 1.0;
        double secondsSincePrev = prevTs != null
                ? Math.min(86400.0, Math.max(0.0, (assessedAt.toEpochMilli() - prevTs.toInstant().toEpochMilli()) / 1000.0))
                : 86400.0;

        return new RiskFeatureSnapshot(
                amountPaise,
                c5m,
                f1h,
                failureRatio,
                amountRatio,
                secondsSincePrev,
                historyAvailable
        );
    }
}
