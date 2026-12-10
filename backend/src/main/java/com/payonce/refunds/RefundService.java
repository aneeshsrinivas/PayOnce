package com.payonce.refunds;

import com.payonce.outbox.OutboxTaskEntity;
import com.payonce.outbox.OutboxTaskRepository;
import java.time.Instant;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RefundService {

    private final JdbcTemplate jdbcTemplate;
    private final OutboxTaskRepository outboxRepository;

    public RefundService(JdbcTemplate jdbcTemplate, OutboxTaskRepository outboxRepository) {
        this.jdbcTemplate = jdbcTemplate;
        this.outboxRepository = outboxRepository;
    }

    @Transactional
    public UUID createCorrectiveRefundIfAbsent(UUID orderId, UUID duplicateAttemptId, long amountPaise) {
        UUID refundId = UUID.randomUUID();
        int inserted = jdbcTemplate.update("""
                INSERT INTO refunds (id, order_id, payment_attempt_id, amount_paise, reason, status)
                VALUES (?, ?, ?, ?, 'DUPLICATE_SUCCESS', 'REQUESTED')
                ON CONFLICT (payment_attempt_id, reason) DO NOTHING
                """, refundId, orderId, duplicateAttemptId, amountPaise);
        if (inserted == 0) {
            return jdbcTemplate.queryForObject(
                    "SELECT id FROM refunds WHERE payment_attempt_id = ? AND reason = 'DUPLICATE_SUCCESS'",
                    UUID.class, duplicateAttemptId);
        }

        Instant now = Instant.now();
        OutboxTaskEntity task = new OutboxTaskEntity();
        task.setId(UUID.randomUUID());
        task.setAggregateType("REFUND");
        task.setAggregateId(refundId);
        task.setTaskType("SUBMIT_REFUND");
        task.setPayload("{\"refundId\":\"" + refundId + "\",\"paymentId\":\"" + duplicateAttemptId + "\",\"amountPaise\":" + amountPaise + "}");
        task.setStatus("PENDING");
        task.setNextRetryAt(now);
        task.setCreatedAt(now);
        task.setUpdatedAt(now);
        outboxRepository.save(task);
        return refundId;
    }
}
