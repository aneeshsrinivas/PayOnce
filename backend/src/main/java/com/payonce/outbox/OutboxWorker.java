package com.payonce.outbox;

import com.payonce.attempts.PaymentAttemptEntity;
import com.payonce.attempts.PaymentAttemptRepository;
import com.payonce.processor.PaymentProcessor;
import com.payonce.transitions.PaymentObservation;
import com.payonce.transitions.TransitionEngine;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class OutboxWorker {

    private final JdbcTemplate jdbcTemplate;
    private final PaymentAttemptRepository attemptRepository;
    private final PaymentProcessor processor;
    private final TransitionEngine transitionEngine;
    private final String workerId = "worker-" + UUID.randomUUID().toString().substring(0, 8);

    public OutboxWorker(
            JdbcTemplate jdbcTemplate,
            PaymentAttemptRepository attemptRepository,
            PaymentProcessor processor,
            TransitionEngine transitionEngine) {
        this.jdbcTemplate = jdbcTemplate;
        this.attemptRepository = attemptRepository;
        this.processor = processor;
        this.transitionEngine = transitionEngine;
    }

    @Scheduled(fixedDelay = 1000)
    public void processOutbox() {
        List<UUID> claimed = jdbcTemplate.queryForList("""
                WITH cte AS (
                    SELECT id FROM outbox_tasks
                    WHERE status = 'PENDING'
                      AND task_type = 'SUBMIT_PAYMENT'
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

        for (UUID attemptId : claimed) {
            processAttempt(attemptId);
        }
    }

    private void processAttempt(UUID attemptId) {
        PaymentAttemptEntity attempt = attemptRepository.findById(attemptId).orElse(null);
        if (attempt == null) {
            return;
        }
        PaymentProcessor.ProcessorResponse resp;
        if ("INITIATED".equals(attempt.getStatus())) {
            resp = processor.submitPayment(
                    attempt.getId(),
                    attempt.getOrderId(),
                    attempt.getAmountPaise(),
                    attempt.getExternalOperationId(),
                    attempt.getSimulateMode());
        } else {
            resp = processor.retrievePaymentStatus(attempt.getId());
        }

        PaymentObservation obs = new PaymentObservation(
                "MOCK",
                attempt.getOrderId(),
                attempt.getId(),
                attempt.getExternalOperationId(),
                resp.processorRef(),
                resp.status(),
                attempt.getAmountPaise(),
                "INR",
                PaymentObservation.ObservationSource.PAYMENT_SUBMISSION,
                null,
                Instant.now(),
                workerId
        );
        transitionEngine.applyPaymentObservation(obs);

        if (resp.status() == PaymentProcessor.NormalizedStatus.SUCCEEDED
                || resp.status() == PaymentProcessor.NormalizedStatus.FAILED) {
            jdbcTemplate.update("""
                    UPDATE outbox_tasks
                    SET status = 'COMPLETED', locked_by = NULL, locked_until = NULL, updated_at = NOW()
                    WHERE aggregate_id = ?
                    """, attemptId);
        } else {
            jdbcTemplate.update("""
                    UPDATE outbox_tasks
                    SET retry_count = retry_count + 1,
                        next_retry_at = NOW() + INTERVAL '2 seconds',
                        locked_by = NULL,
                        locked_until = NULL,
                        updated_at = NOW()
                    WHERE aggregate_id = ? AND locked_by = ?
                    """, attemptId, workerId);
        }
    }
}
