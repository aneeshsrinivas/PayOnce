package com.payonce.poller;

import com.payonce.attempts.PaymentAttemptEntity;
import com.payonce.attempts.PaymentAttemptRepository;
import com.payonce.processor.PaymentProcessor;
import com.payonce.transitions.TransitionEngine;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Independent server-side status polling worker for unresolved payment attempts.
 * Uses exponential backoff (2s, 4s, 8s, 16s, max 30s) with bounded jitter.
 */
@Component
public class StatusPollingWorker {

    private static final int[] BACKOFF_SECONDS = {2, 4, 8, 16, 30};
    private final JdbcTemplate jdbcTemplate;
    private final PaymentAttemptRepository attemptRepository;
    private final PaymentProcessor processor;
    private final TransitionEngine transitionEngine;

    public StatusPollingWorker(
            JdbcTemplate jdbcTemplate,
            PaymentAttemptRepository attemptRepository,
            PaymentProcessor processor,
            TransitionEngine transitionEngine) {
        this.jdbcTemplate = jdbcTemplate;
        this.attemptRepository = attemptRepository;
        this.processor = processor;
        this.transitionEngine = transitionEngine;
    }

    @Scheduled(fixedDelay = 2000)
    public void pollPendingAttempts() {
        List<UUID> due = jdbcTemplate.queryForList("""
                SELECT id FROM payment_attempts
                WHERE status IN ('PENDING', 'UNKNOWN')
                  AND (next_poll_at IS NULL OR next_poll_at <= NOW())
                ORDER BY updated_at
                LIMIT 20
                """, UUID.class);

        for (UUID attemptId : due) {
            pollSingle(attemptId);
        }
    }

    public void pollSingle(UUID attemptId) {
        PaymentAttemptEntity attempt = attemptRepository.findById(attemptId).orElse(null);
        if (attempt == null) {
            return;
        }
        var resp = processor.retrievePaymentStatus(attemptId);
        if (resp.status() == PaymentProcessor.NormalizedStatus.SUCCEEDED) {
            attempt.setStatus("SUCCEEDED");
            attempt.setProcessorRef(resp.processorRef());
            attempt.setUpdatedAt(Instant.now());
            attemptRepository.save(attempt);
            transitionEngine.transition(attempt.getOrderId(), "PAID");
        } else if (resp.status() == PaymentProcessor.NormalizedStatus.FAILED) {
            attempt.setStatus("FAILED");
            attempt.setUpdatedAt(Instant.now());
            attemptRepository.save(attempt);
            transitionEngine.transition(attempt.getOrderId(), "FAILED");
        } else {
            int count = jdbcTemplate.queryForObject(
                    "SELECT poll_count FROM payment_attempts WHERE id = ?", Integer.class, attemptId);
            int baseSec = BACKOFF_SECONDS[Math.min(count, BACKOFF_SECONDS.length - 1)];
            int jitterMs = ThreadLocalRandom.current().nextInt(0, 500);
            jdbcTemplate.update("""
                    UPDATE payment_attempts
                    SET poll_count = poll_count + 1,
                        next_poll_at = NOW() + (? * INTERVAL '1 second') + (? * INTERVAL '1 millisecond'),
                        updated_at = NOW()
                    WHERE id = ?
                    """, baseSec, jitterMs, attemptId);
        }
    }
}
