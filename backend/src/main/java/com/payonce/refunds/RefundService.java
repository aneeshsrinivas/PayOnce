package com.payonce.refunds;

import com.payonce.observability.PayOnceMetrics;
import com.payonce.outbox.OutboxTaskEntity;
import com.payonce.outbox.OutboxTaskRepository;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class RefundService {

    private final JdbcTemplate jdbcTemplate;
    private final OutboxTaskRepository outboxRepository;
    private final PayOnceMetrics metrics;

    public RefundService(JdbcTemplate jdbcTemplate, OutboxTaskRepository outboxRepository) {
        this(jdbcTemplate, outboxRepository, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public RefundService(
            JdbcTemplate jdbcTemplate,
            OutboxTaskRepository outboxRepository,
            org.springframework.beans.factory.ObjectProvider<PayOnceMetrics> metricsProvider) {
        this.jdbcTemplate = jdbcTemplate;
        this.outboxRepository = outboxRepository;
        this.metrics = metricsProvider != null ? metricsProvider.getIfAvailable() : null;
    }

    @Transactional
    public UUID createCorrectiveRefundIfAbsent(UUID orderId, UUID duplicateAttemptId, long amountPaise) {
        List<Map<String, Object>> orders = jdbcTemplate.queryForList(
                "SELECT id, status, accepted_attempt_id, currency, amount_paise FROM orders WHERE id = ? FOR UPDATE",
                orderId);
        if (orders.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found for refund");
        }
        Map<String, Object> order = orders.getFirst();
        if (!"PAID".equals(order.get("status")) || order.get("accepted_attempt_id") == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Order must be PAID with accepted attempt");
        }
        UUID acceptedAttemptId = (UUID) order.get("accepted_attempt_id");
        if (acceptedAttemptId.equals(duplicateAttemptId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Cannot create corrective refund for accepted payment");
        }

        List<Map<String, Object>> attempts = jdbcTemplate.queryForList(
                "SELECT id, order_id, status, amount_paise, external_operation_id, processor_ref FROM payment_attempts WHERE id = ?",
                duplicateAttemptId);
        if (attempts.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Duplicate attempt not found");
        }
        Map<String, Object> att = attempts.getFirst();
        if (!orderId.equals(att.get("order_id"))
                || !"SUCCEEDED".equals(att.get("status"))
                || ((Number) att.get("amount_paise")).longValue() != amountPaise
                || att.get("external_operation_id") == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Attempt is not eligible for corrective refund");
        }

        Map<String, Object> accepted = jdbcTemplate.queryForMap(
                "SELECT order_id, status, amount_paise, external_operation_id, processor_ref FROM payment_attempts WHERE id = ?",
                acceptedAttemptId);
        if (!orderId.equals(accepted.get("order_id")) || !"SUCCEEDED".equals(accepted.get("status"))
                || amountPaise != ((Number) order.get("amount_paise")).longValue()
                || amountPaise != ((Number) accepted.get("amount_paise")).longValue()
                || !"INR".equals(order.get("currency"))
                || accepted.get("external_operation_id") == null
                || accepted.get("external_operation_id").equals(att.get("external_operation_id"))
                || (accepted.get("processor_ref") != null && accepted.get("processor_ref").equals(att.get("processor_ref")))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Distinct corrective collection not established");
        }

        UUID refundId = UUID.randomUUID();
        String opId = "refund_op_" + refundId;
        int inserted = jdbcTemplate.update("""
                INSERT INTO refunds (id, order_id, payment_attempt_id, amount_paise, reason, status, external_operation_id, provider, currency, simulate_mode)
                VALUES (?, ?, ?, ?, 'DUPLICATE_SUCCESS', 'REQUESTED', ?, 'MOCK', 'INR', 'SUCCESS')
                ON CONFLICT (payment_attempt_id, reason) DO NOTHING
                """, refundId, orderId, duplicateAttemptId, amountPaise, opId);

        if (inserted == 0) {
            Map<String, Object> existing = jdbcTemplate.queryForMap(
                    "SELECT id, status FROM refunds WHERE payment_attempt_id = ? AND reason = 'DUPLICATE_SUCCESS'",
                    duplicateAttemptId);
            UUID existingId = (UUID) existing.get("id");
            String existingStatus = (String) existing.get("status");
            if (!"SUCCEEDED".equals(existingStatus)) {
                Integer activeTasks = jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM outbox_tasks WHERE aggregate_type = 'REFUND' AND aggregate_id = ? AND status IN ('PENDING', 'ESCALATED')",
                        Integer.class, existingId);
                if (activeTasks == null || activeTasks == 0) {
                    enqueueRefundTask(existingId, duplicateAttemptId, amountPaise);
                }
            }
            return existingId;
        }

        enqueueRefundTask(refundId, duplicateAttemptId, amountPaise);
        if (metrics != null) {
            try { metrics.recordRefundObligationCreated(); } catch (Exception ignored) {}
        }
        return refundId;
    }

    private void enqueueRefundTask(UUID refundId, UUID duplicateAttemptId, long amountPaise) {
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
    }
}
