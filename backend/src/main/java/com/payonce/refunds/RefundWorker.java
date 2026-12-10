package com.payonce.refunds;

import com.payonce.processor.PaymentProcessor;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class RefundWorker {

    private final JdbcTemplate jdbcTemplate;
    private final PaymentProcessor processor;
    private final String workerId = "refund-worker-" + UUID.randomUUID().toString().substring(0, 8);

    public RefundWorker(JdbcTemplate jdbcTemplate, PaymentProcessor processor) {
        this.jdbcTemplate = jdbcTemplate;
        this.processor = processor;
    }

    @Scheduled(fixedDelay = 1000)
    public void processRefunds() {
        List<UUID> claimed = jdbcTemplate.queryForList("""
                WITH cte AS (
                    SELECT id FROM outbox_tasks
                    WHERE status = 'PENDING'
                      AND task_type = 'SUBMIT_REFUND'
                      AND next_retry_at <= NOW()
                      AND (locked_until IS NULL OR locked_until < NOW())
                    ORDER BY created_at
                    LIMIT 10
                    FOR UPDATE SKIP LOCKED
                )
                UPDATE outbox_tasks t
                SET locked_by = ?, locked_until = NOW() + INTERVAL '30 seconds', updated_at = NOW()
                FROM cte WHERE t.id = cte.id
                RETURNING t.aggregate_id
                """, UUID.class, workerId);

        for (UUID refundId : claimed) {
            processSingleRefund(refundId);
        }
    }

    private void processSingleRefund(UUID refundId) {
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT payment_attempt_id, amount_paise, status FROM refunds WHERE id = ?", refundId);
        if ("SUCCEEDED".equals(row.get("status"))) {
            markDone(refundId);
            return;
        }
        UUID paymentId = (UUID) row.get("payment_attempt_id");
        long amountPaise = ((Number) row.get("amount_paise")).longValue();

        var resp = processor.submitRefund(refundId, paymentId, amountPaise, "SUCCESS");
        if (resp.status() == PaymentProcessor.NormalizedStatus.SUCCEEDED) {
            jdbcTemplate.update("UPDATE refunds SET status = 'SUCCEEDED', updated_at = NOW() WHERE id = ?", refundId);
            markDone(refundId);
        } else if (resp.status() == PaymentProcessor.NormalizedStatus.FAILED) {
            jdbcTemplate.update("UPDATE refunds SET status = 'FAILED', updated_at = NOW() WHERE id = ?", refundId);
            markDone(refundId);
        } else {
            jdbcTemplate.update("""
                    UPDATE outbox_tasks
                    SET retry_count = retry_count + 1, next_retry_at = NOW() + INTERVAL '2 seconds',
                        locked_by = NULL, locked_until = NULL, updated_at = NOW()
                    WHERE aggregate_id = ? AND locked_by = ?
                    """, refundId, workerId);
        }
    }

    private void markDone(UUID refundId) {
        jdbcTemplate.update(
                "UPDATE outbox_tasks SET status = 'COMPLETED', locked_by = NULL, locked_until = NULL, updated_at = NOW() WHERE aggregate_id = ?",
                refundId);
    }
}
