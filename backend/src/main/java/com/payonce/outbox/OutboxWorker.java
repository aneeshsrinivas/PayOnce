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

    public record ClaimedTask(UUID taskId, UUID aggregateId, long fencingToken, int retryCount) {}

    private static final int MAX_RETRIES = 10;
    private static final int[] BACKOFF_SECONDS = {2, 4, 8, 16, 30};
    private final JdbcTemplate jdbcTemplate;
    private final PaymentAttemptRepository attemptRepository;
    private final PaymentProcessor processor;
    private final TransitionEngine transitionEngine;
    private final org.springframework.transaction.support.TransactionTemplate txTemplate;
    private final String workerId = "worker-" + UUID.randomUUID().toString().substring(0, 8);

    public OutboxWorker(
            JdbcTemplate jdbcTemplate,
            PaymentAttemptRepository attemptRepository,
            PaymentProcessor processor,
            TransitionEngine transitionEngine,
            org.springframework.transaction.PlatformTransactionManager txManager) {
        this.jdbcTemplate = jdbcTemplate;
        this.attemptRepository = attemptRepository;
        this.processor = processor;
        this.transitionEngine = transitionEngine;
        this.txTemplate = new org.springframework.transaction.support.TransactionTemplate(txManager);
    }

    @Scheduled(fixedDelay = 1000)
    public void processOutbox() {
        List<ClaimedTask> claimed = claimDueTasks(workerId, 10);
        for (ClaimedTask task : claimed) {
            processClaimedTask(task, workerId);
        }
    }

    public List<ClaimedTask> claimDueTasks(String ownerId, int limit) {
        return jdbcTemplate.query("""
                WITH cte AS (
                    SELECT id FROM outbox_tasks
                    WHERE status = 'PENDING'
                      AND task_type = 'SUBMIT_PAYMENT'
                      AND next_retry_at <= NOW()
                      AND (locked_until IS NULL OR locked_until < NOW())
                    ORDER BY created_at
                    LIMIT ?
                    FOR UPDATE SKIP LOCKED
                )
                UPDATE outbox_tasks t
                SET locked_by = ?,
                    locked_until = NOW() + INTERVAL '30 seconds',
                    fencing_token = t.fencing_token + 1,
                    updated_at = NOW()
                FROM cte WHERE t.id = cte.id
                RETURNING t.id, t.aggregate_id, t.fencing_token, t.retry_count
                """,
                (rs, rowNum) -> new ClaimedTask(
                        UUID.fromString(rs.getString("id")),
                        UUID.fromString(rs.getString("aggregate_id")),
                        rs.getLong("fencing_token"),
                        rs.getInt("retry_count")),
                limit, ownerId);
    }

    public void processClaimedTask(ClaimedTask task, String ownerId) {
        PaymentAttemptEntity attempt = attemptRepository.findById(task.aggregateId()).orElse(null);
        if (attempt == null) {
            return;
        }

        // Durable submission-started marker: fenced by outbox task ownership & lease
        int marked = jdbcTemplate.update("""
                UPDATE payment_attempts pa
                SET submission_started_at = NOW(), status = 'SUBMITTING', updated_at = NOW()
                WHERE pa.id = ? AND pa.status = 'INITIATED' AND pa.submission_started_at IS NULL
                  AND EXISTS (
                      SELECT 1 FROM outbox_tasks ot
                      WHERE ot.id = ? AND ot.aggregate_id = pa.id
                        AND ot.locked_by = ? AND ot.fencing_token = ?
                        AND ot.locked_until > NOW() AND ot.status = 'PENDING'
                  )
                """, attempt.getId(), task.taskId(), ownerId, task.fencingToken());

        if (marked == 0 && attempt.getSubmissionStartedAt() == null) {
            return; // Lost ownership before submission started; do not call processor
        }

        PaymentProcessor.ProcessorResponse resp;
        if (marked == 1) {
            resp = processor.submitPayment(attempt.getId(), attempt.getOrderId(), attempt.getAmountPaise(),
                    attempt.getExternalOperationId(), attempt.getSimulateMode());
        } else {
            resp = processor.retrievePaymentStatus(attempt.getId());
            if (resp.status() == PaymentProcessor.NormalizedStatus.UNKNOWN
                    && "HTTP_404".equals(resp.rawDetail())
                    && !"SUCCEEDED".equals(attempt.getStatus())
                    && !"FAILED".equals(attempt.getStatus())
                    && processor.capabilities().contains(PaymentProcessor.Capability.IDEMPOTENT_SUBMIT)) {
                Integer stillOwned = jdbcTemplate.queryForObject("""
                        SELECT COUNT(*) FROM outbox_tasks
                        WHERE id = ? AND locked_by = ? AND fencing_token = ? AND locked_until > NOW() AND status = 'PENDING'
                        """, Integer.class, task.taskId(), ownerId, task.fencingToken());
                if (stillOwned != null && stillOwned == 1) {
                    resp = processor.submitPayment(attempt.getId(), attempt.getOrderId(), attempt.getAmountPaise(),
                            attempt.getExternalOperationId(), attempt.getSimulateMode());
                }
            }
        }

        PaymentObservation obs = new PaymentObservation(
                resp.provider(),
                attempt.getOrderId(),
                attempt.getId(),
                resp.operationId(),
                resp.processorRef(),
                resp.status(),
                resp.amountPaise(),
                resp.currency(),
                PaymentObservation.ObservationSource.PAYMENT_SUBMISSION,
                null,
                Instant.now(),
                ownerId + ":fence=" + task.fencingToken()
        );
        var result = transitionEngine.applyPaymentObservation(obs);

        boolean terminal = (resp.status() == PaymentProcessor.NormalizedStatus.SUCCEEDED
                || resp.status() == PaymentProcessor.NormalizedStatus.FAILED)
                && result.outcome() != TransitionEngine.ObservationOutcome.REJECTED_EVIDENCE
                && result.outcome() != TransitionEngine.ObservationOutcome.STALE_IGNORED;

        if (terminal) {
            completeTaskFenced(task.taskId(), ownerId, task.fencingToken());
        } else if (task.retryCount() + 1 >= MAX_RETRIES) {
            escalateTaskFenced(task.taskId(), ownerId, task.fencingToken(), attempt.getOrderId(), result.detail());
        } else {
            int backoff = BACKOFF_SECONDS[Math.min(task.retryCount(), BACKOFF_SECONDS.length - 1)];
            rescheduleTaskFenced(task.taskId(), ownerId, task.fencingToken(), backoff, resp.rawDetail());
        }
    }

    public int completeTaskFenced(UUID taskId, String ownerId, long fencingToken) {
        return jdbcTemplate.update("""
                UPDATE outbox_tasks
                SET status = 'COMPLETED', locked_by = NULL, locked_until = NULL, updated_at = NOW()
                WHERE id = ? AND locked_by = ? AND fencing_token = ?
                """, taskId, ownerId, fencingToken);
    }

    public int rescheduleTaskFenced(UUID taskId, String ownerId, long fencingToken, int backoffSec, String lastError) {
        String err = lastError != null ? lastError.substring(0, Math.min(120, lastError.length())) : "UNRESOLVED";
        return jdbcTemplate.update("""
                UPDATE outbox_tasks
                SET retry_count = retry_count + 1,
                    next_retry_at = NOW() + (? * INTERVAL '1 second'),
                    last_error = ?,
                    locked_by = NULL,
                    locked_until = NULL,
                    updated_at = NOW()
                WHERE id = ? AND locked_by = ? AND fencing_token = ?
                """, backoffSec, err, taskId, ownerId, fencingToken);
    }

    public void escalateTaskFenced(UUID taskId, String ownerId, long fencingToken, UUID orderId, String detail) {
        txTemplate.executeWithoutResult(status -> {
            int updated = jdbcTemplate.update("""
                    UPDATE outbox_tasks
                    SET status = 'ESCALATED', last_error = ?, locked_by = NULL, locked_until = NULL, updated_at = NOW()
                    WHERE id = ? AND locked_by = ? AND fencing_token = ? AND locked_until > NOW() AND status = 'PENDING'
                    """, detail, taskId, ownerId, fencingToken);
            if (updated == 1) {
                jdbcTemplate.update("""
                        INSERT INTO reconciliation_alerts (id, order_id, alert_type, severity, reason, status)
                        VALUES (?, ?, 'OUTBOX_RETRY_EXHAUSTED', 'HIGH', 'Outbox retries exhausted; manual/reconciliation check required', 'OPEN')
                        ON CONFLICT (order_id, alert_type) DO UPDATE SET last_checked_at = NOW()
                        """, UUID.randomUUID(), orderId);
            }
        });
    }
}
