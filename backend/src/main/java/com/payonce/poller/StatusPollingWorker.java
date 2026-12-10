package com.payonce.poller;

import com.payonce.attempts.PaymentAttemptEntity;
import com.payonce.attempts.PaymentAttemptRepository;
import com.payonce.processor.PaymentProcessor;
import com.payonce.transitions.PaymentObservation;
import com.payonce.transitions.TransitionEngine;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class StatusPollingWorker {

    private static final int[] BACKOFF_SECONDS = {2, 4, 8, 16, 30};
    private final JdbcTemplate jdbcTemplate;
    private final PaymentAttemptRepository attemptRepository;
    private final PaymentProcessor processor;
    private final TransitionEngine transitionEngine;
    private final String pollerId = "poller-" + UUID.randomUUID().toString().substring(0, 8);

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
        List<UUID> claimed = claimDueAttempts(pollerId, 20);
        for (UUID attemptId : claimed) {
            pollSingle(attemptId, pollerId);
        }
    }

    public record ClaimedPoll(UUID attemptId, long pollFencingToken) {}

    public List<UUID> claimDueAttempts(String ownerId, int limit) {
        return claimDueAttemptsFenced(ownerId, limit).stream().map(ClaimedPoll::attemptId).toList();
    }

    public List<ClaimedPoll> claimDueAttemptsFenced(String ownerId, int limit) {
        return jdbcTemplate.query("""
                WITH cte AS (
                    SELECT id FROM payment_attempts
                    WHERE status IN ('PENDING', 'UNKNOWN')
                      AND (next_poll_at IS NULL OR next_poll_at <= NOW())
                      AND (poll_locked_until IS NULL OR poll_locked_until < NOW())
                    ORDER BY updated_at
                    LIMIT ?
                    FOR UPDATE SKIP LOCKED
                )
                UPDATE payment_attempts pa
                SET poll_locked_by = ?,
                    poll_locked_until = NOW() + INTERVAL '15 seconds',
                    poll_fencing_token = poll_fencing_token + 1,
                    updated_at = NOW()
                FROM cte WHERE pa.id = cte.id
                RETURNING pa.id, pa.poll_fencing_token
                """, (rs, i) -> new ClaimedPoll(UUID.fromString(rs.getString("id")), rs.getLong("poll_fencing_token")),
                limit, ownerId);
    }

    public void pollSingle(UUID attemptId, String ownerId) {
        PaymentAttemptEntity attempt = attemptRepository.findById(attemptId).orElse(null);
        if (attempt == null) {
            return;
        }
        var resp = processor.retrievePaymentStatus(attemptId);
        PaymentObservation obs = new PaymentObservation(
                resp.provider(),
                attempt.getOrderId(),
                attempt.getId(),
                resp.operationId(),
                resp.processorRef(),
                resp.status(),
                resp.amountPaise(),
                resp.currency(),
                PaymentObservation.ObservationSource.STATUS_POLLING,
                null,
                Instant.now(),
                ownerId
        );
        var result = transitionEngine.applyPaymentObservation(obs);

        if ((resp.status() == PaymentProcessor.NormalizedStatus.SUCCEEDED
                || resp.status() == PaymentProcessor.NormalizedStatus.FAILED)
                && result.outcome() != TransitionEngine.ObservationOutcome.REJECTED_EVIDENCE
                && result.outcome() != TransitionEngine.ObservationOutcome.STALE_IGNORED) {
            jdbcTemplate.update(
                    "UPDATE payment_attempts SET poll_locked_by = NULL, poll_locked_until = NULL WHERE id = ? AND poll_locked_by = ? AND poll_fencing_token = ?",
                    attemptId, ownerId, attempt.getPollFencingToken());
        } else {
            int count = jdbcTemplate.queryForObject(
                    "SELECT poll_count FROM payment_attempts WHERE id = ?", Integer.class, attemptId);
            int baseSec = BACKOFF_SECONDS[Math.min(count, BACKOFF_SECONDS.length - 1)];
            int jitterMs = ThreadLocalRandom.current().nextInt(0, Math.max(1, (30 - baseSec) * 1000 + 1));
            int boundedJitterMs = Math.min(jitterMs, 500);
            jdbcTemplate.update("""
                    UPDATE payment_attempts
                    SET poll_count = poll_count + 1,
                        next_poll_at = NOW() + LEAST(30000, (? * 1000 + ?)) * INTERVAL '1 millisecond',
                        poll_locked_by = NULL,
                        poll_locked_until = NULL,
                        updated_at = NOW()
                    WHERE id = ? AND poll_locked_by = ? AND poll_fencing_token = ?
                    """, baseSec, boundedJitterMs, attemptId, ownerId, attempt.getPollFencingToken());
        }
    }
}
