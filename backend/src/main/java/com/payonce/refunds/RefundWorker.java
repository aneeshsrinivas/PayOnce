package com.payonce.refunds;

import com.payonce.observability.PayOnceMetrics;
import com.payonce.processor.PaymentProcessor;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class RefundWorker {

    public record ClaimedRefundTask(UUID taskId, UUID refundId, long fencingToken, int retryCount) {}

    private static final int MAX_RETRIES = 10;
    private static final int[] BACKOFF_SECONDS = {2, 4, 8, 16, 30};

    private final JdbcTemplate jdbcTemplate;
    private final PaymentProcessor processor;
    private final TransactionTemplate txTemplate;
    private final PayOnceMetrics metrics;
    private final String workerId = "refund-worker-" + UUID.randomUUID().toString().substring(0, 8);

    public RefundWorker(JdbcTemplate jdbcTemplate, PaymentProcessor processor, PlatformTransactionManager txManager) {
        this(jdbcTemplate, processor, txManager, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public RefundWorker(
            JdbcTemplate jdbcTemplate,
            PaymentProcessor processor,
            PlatformTransactionManager txManager,
            org.springframework.beans.factory.ObjectProvider<PayOnceMetrics> metricsProvider) {
        this.jdbcTemplate = jdbcTemplate;
        this.processor = processor;
        this.txTemplate = new TransactionTemplate(txManager);
        this.metrics = metricsProvider != null ? metricsProvider.getIfAvailable() : null;
    }

    @Scheduled(fixedDelay = 1000)
    public void processRefunds() {
        List<ClaimedRefundTask> claimed = claimDueRefundTasks(workerId, 10);
        for (ClaimedRefundTask task : claimed) {
            processClaimedRefundTask(task, workerId);
        }
        recoverEscalatedRefunds();
    }

    public void recoverEscalatedRefunds() {
        List<ClaimedRefundTask> escalated = jdbcTemplate.query("""
                WITH cte AS (
                    SELECT id FROM outbox_tasks
                    WHERE status = 'ESCALATED'
                      AND task_type = 'SUBMIT_REFUND'
                      AND (next_retry_at IS NULL OR next_retry_at <= NOW())
                      AND (locked_until IS NULL OR locked_until < NOW())
                    ORDER BY updated_at
                    LIMIT 5
                    FOR UPDATE SKIP LOCKED
                )
                UPDATE outbox_tasks t
                SET locked_by = ?,
                    locked_until = NOW() + INTERVAL '30 seconds',
                    fencing_token = fencing_token + 1,
                    updated_at = NOW()
                FROM cte WHERE t.id = cte.id
                RETURNING t.id, t.aggregate_id, t.fencing_token, t.retry_count
                """,
                (rs, i) -> new ClaimedRefundTask(
                        UUID.fromString(rs.getString("id")),
                        UUID.fromString(rs.getString("aggregate_id")),
                        rs.getLong("fencing_token"),
                        rs.getInt("retry_count")),
                workerId);
        for (ClaimedRefundTask task : escalated) {
            recoverSingleEscalatedRefund(task, workerId);
        }
    }

    public void recoverSingleEscalatedRefund(ClaimedRefundTask task, String ownerId) {
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT order_id, payment_attempt_id, amount_paise, status, provider, currency, processor_ref, external_operation_id, simulate_mode FROM refunds WHERE id = ?",
                task.refundId());
        String currentStatus = (String) row.get("status");
        if ("SUCCEEDED".equals(currentStatus) || "FAILED".equals(currentStatus)) {
            completeTaskFenced(task.taskId(), ownerId, task.fencingToken());
            return;
        }

        UUID paymentId = (UUID) row.get("payment_attempt_id");
        long amountPaise = ((Number) row.get("amount_paise")).longValue();
        String expectedProvider = (String) row.get("provider");
        String expectedCurrency = (String) row.get("currency");
        String existingRef = (String) row.get("processor_ref");
        String expectedOpId = (String) row.get("external_operation_id");
        String simulateMode = (String) row.get("simulate_mode");

        var resp = processor.retrieveRefundStatus(task.refundId());
        if (resp.status() == PaymentProcessor.NormalizedStatus.UNKNOWN
                && "HTTP_404".equals(resp.rawDetail())
                && processor.capabilities().contains(PaymentProcessor.Capability.IDEMPOTENT_REFUND)) {
            Integer stillOwned = jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM outbox_tasks
                    WHERE id = ? AND locked_by = ? AND fencing_token = ? AND locked_until > NOW() AND status = 'ESCALATED'
                    """, Integer.class, task.taskId(), ownerId, task.fencingToken());
            if (stillOwned != null && stillOwned == 1 && eligibleForSubmission(task, ownerId)) {
                resp = processor.submitRefund(task.refundId(), paymentId, amountPaise, expectedOpId, simulateMode != null ? simulateMode : "SUCCESS");
            }
        }

        boolean validEvidence = validateEvidence(resp, expectedProvider, amountPaise, expectedCurrency, existingRef, task.refundId(), paymentId, expectedOpId);
        if (validEvidence && (resp.status() == PaymentProcessor.NormalizedStatus.SUCCEEDED
                || resp.status() == PaymentProcessor.NormalizedStatus.FAILED)) {
            String targetStatus = resp.status() == PaymentProcessor.NormalizedStatus.SUCCEEDED ? "SUCCEEDED" : "FAILED";
            applyTerminalRefundAndCompleteFenced(task, ownerId, targetStatus, resp.processorRef());
        } else {
            String err = validEvidence ? resp.rawDetail() : "REJECTED_REFUND_EVIDENCE";
            jdbcTemplate.update("""
                    UPDATE outbox_tasks
                    SET next_retry_at = NOW() + INTERVAL '30 seconds',
                        last_error = ?,
                        locked_by = NULL,
                        locked_until = NULL,
                        updated_at = NOW()
                    WHERE id = ? AND locked_by = ? AND fencing_token = ? AND locked_until > NOW()
                    """, err != null ? err.substring(0, Math.min(120, err.length())) : "UNRESOLVED",
                    task.taskId(), ownerId, task.fencingToken());
        }
    }

    public List<ClaimedRefundTask> claimDueRefundTasks(String ownerId, int limit) {
        return jdbcTemplate.query("""
                WITH cte AS (
                    SELECT id FROM outbox_tasks
                    WHERE status = 'PENDING'
                      AND task_type = 'SUBMIT_REFUND'
                      AND next_retry_at <= NOW()
                      AND (locked_until IS NULL OR locked_until < NOW())
                    ORDER BY created_at
                    LIMIT ?
                    FOR UPDATE SKIP LOCKED
                )
                UPDATE outbox_tasks t
                SET locked_by = ?,
                    locked_until = NOW() + INTERVAL '30 seconds',
                    fencing_token = fencing_token + 1,
                    updated_at = NOW()
                FROM cte WHERE t.id = cte.id
                RETURNING t.id, t.aggregate_id, t.fencing_token, t.retry_count
                """,
                (rs, i) -> new ClaimedRefundTask(
                        UUID.fromString(rs.getString("id")),
                        UUID.fromString(rs.getString("aggregate_id")),
                        rs.getLong("fencing_token"),
                        rs.getInt("retry_count")),
                limit, ownerId);
    }

    public void processClaimedRefundTask(ClaimedRefundTask task, String ownerId) {
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT order_id, payment_attempt_id, amount_paise, status, provider, currency, processor_ref, external_operation_id, submission_started_at, simulate_mode FROM refunds WHERE id = ?",
                task.refundId());
        String currentStatus = (String) row.get("status");
        if ("SUCCEEDED".equals(currentStatus) || "FAILED".equals(currentStatus)) {
            completeTaskFenced(task.taskId(), ownerId, task.fencingToken());
            return;
        }

        UUID orderId = (UUID) row.get("order_id");
        UUID paymentId = (UUID) row.get("payment_attempt_id");
        long amountPaise = ((Number) row.get("amount_paise")).longValue();
        String expectedProvider = (String) row.get("provider");
        String expectedCurrency = (String) row.get("currency");
        String existingRef = (String) row.get("processor_ref");
        String simulateMode = (String) row.get("simulate_mode");

        int marked = jdbcTemplate.update("""
                UPDATE refunds r
                SET submission_started_at = NOW(), status = 'SUBMITTING', updated_at = NOW()
                WHERE r.id = ? AND r.status IN ('REQUESTED', 'PENDING', 'UNKNOWN') AND r.submission_started_at IS NULL
                  AND EXISTS (
                      SELECT 1 FROM outbox_tasks ot
                      WHERE ot.id = ? AND ot.aggregate_id = r.id
                        AND ot.locked_by = ? AND ot.fencing_token = ?
                        AND ot.locked_until > NOW() AND ot.status = 'PENDING'
                  )
                """, task.refundId(), task.taskId(), ownerId, task.fencingToken());

        if (marked == 0 && row.get("submission_started_at") == null) {
            return;
        }

        String expectedOpId = (String) row.get("external_operation_id");
        PaymentProcessor.ProcessorResponse resp;
        if (marked == 1 && eligibleForSubmission(task, ownerId)) {
            resp = processor.submitRefund(task.refundId(), paymentId, amountPaise, expectedOpId, simulateMode != null ? simulateMode : "SUCCESS");
        } else {
            resp = processor.retrieveRefundStatus(task.refundId());
            if (resp.status() == PaymentProcessor.NormalizedStatus.UNKNOWN
                    && "HTTP_404".equals(resp.rawDetail())
                    && processor.capabilities().contains(PaymentProcessor.Capability.IDEMPOTENT_REFUND)) {
                Integer stillOwned = jdbcTemplate.queryForObject("""
                        SELECT COUNT(*) FROM outbox_tasks
                        WHERE id = ? AND locked_by = ? AND fencing_token = ? AND locked_until > NOW() AND status = 'PENDING'
                        """, Integer.class, task.taskId(), ownerId, task.fencingToken());
                if (stillOwned != null && stillOwned == 1 && eligibleForSubmission(task, ownerId)) {
                    resp = processor.submitRefund(task.refundId(), paymentId, amountPaise, expectedOpId, simulateMode != null ? simulateMode : "SUCCESS");
                }
            }
        }

        final var finalResp = resp;
        boolean validEvidence = validateEvidence(finalResp, expectedProvider, amountPaise, expectedCurrency, existingRef, task.refundId(), paymentId, expectedOpId);
        if (validEvidence && (finalResp.status() == PaymentProcessor.NormalizedStatus.SUCCEEDED
                || finalResp.status() == PaymentProcessor.NormalizedStatus.FAILED)) {
            String targetStatus = finalResp.status() == PaymentProcessor.NormalizedStatus.SUCCEEDED ? "SUCCEEDED" : "FAILED";
            applyTerminalRefundAndCompleteFenced(task, ownerId, targetStatus, finalResp.processorRef());
            return;
        }

        if (task.retryCount() + 1 >= MAX_RETRIES) {
            escalateTaskFenced(task.taskId(), ownerId, task.fencingToken(), orderId,
                    validEvidence ? resp.rawDetail() : "REJECTED_REFUND_EVIDENCE");
        } else {
            int backoff = BACKOFF_SECONDS[Math.min(task.retryCount(), BACKOFF_SECONDS.length - 1)];
            rescheduleTaskFenced(task.taskId(), ownerId, task.fencingToken(), backoff,
                    validEvidence ? resp.rawDetail() : "REJECTED_REFUND_EVIDENCE");
        }
    }

    // Read-only eligibility checks; no database locks are held across processor calls.
    private boolean eligibleForSubmission(ClaimedRefundTask task, String ownerId) {
        var rows = jdbcTemplate.queryForList("""
                SELECT r.payment_attempt_id, r.amount_paise, r.currency,
                       d.external_operation_id AS duplicate_op, d.processor_ref AS duplicate_ref,
                       a.id AS accepted_id, a.external_operation_id AS accepted_op, a.processor_ref AS accepted_ref
                FROM refunds r JOIN orders o ON o.id = r.order_id
                JOIN payment_attempts d ON d.id = r.payment_attempt_id AND d.order_id = o.id
                JOIN payment_attempts a ON a.id = o.accepted_attempt_id AND a.order_id = o.id
                WHERE r.id = ? AND r.reason = 'DUPLICATE_SUCCESS' AND o.status = 'PAID'
                  AND r.status IN ('REQUESTED','SUBMITTING','PENDING','UNKNOWN')
                  AND d.id <> a.id AND d.status = 'SUCCEEDED' AND a.status = 'SUCCEEDED'
                  AND r.amount_paise = d.amount_paise AND r.amount_paise = a.amount_paise
                  AND r.amount_paise = o.amount_paise AND r.currency = o.currency
                  AND d.external_operation_id <> a.external_operation_id
                  AND d.processor_ref <> a.processor_ref
                """, task.refundId());
        if (rows.size() != 1) return false;
        var row = rows.getFirst();
        long amount = ((Number) row.get("amount_paise")).longValue();
        String currency = (String) row.get("currency");
        UUID duplicate = (UUID) row.get("payment_attempt_id");
        UUID accepted = (UUID) row.get("accepted_id");
        if (!matchesCollection(processor.retrievePaymentStatus(duplicate), duplicate, amount, currency,
                (String) row.get("duplicate_op"), (String) row.get("duplicate_ref"))
                || !matchesCollection(processor.retrievePaymentStatus(accepted), accepted, amount, currency,
                (String) row.get("accepted_op"), (String) row.get("accepted_ref"))) return false;
        Integer owned = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM outbox_tasks t JOIN refunds r ON r.id = t.aggregate_id
                WHERE t.id = ? AND r.id = ? AND t.locked_by = ? AND t.fencing_token = ?
                  AND t.locked_until > NOW() AND t.status IN ('PENDING','ESCALATED')
                  AND r.status IN ('REQUESTED','SUBMITTING','PENDING','UNKNOWN')
                """, Integer.class, task.taskId(), task.refundId(), ownerId, task.fencingToken());
        return owned != null && owned == 1;
    }

    static boolean matchesCollection(PaymentProcessor.ProcessorResponse response, UUID id, long amount,
                                     String currency, String operation, String reference) {
        return response.status() == PaymentProcessor.NormalizedStatus.SUCCEEDED
                && "MOCK".equals(response.provider()) && id.toString().equals(response.paymentId())
                && operation != null && !operation.isBlank() && operation.equals(response.operationId())
                && reference != null && !reference.isBlank() && reference.equals(response.processorRef())
                && amount == response.amountPaise() && currency != null && currency.equals(response.currency());
    }

    private boolean validateEvidence(
            PaymentProcessor.ProcessorResponse resp,
            String expectedProvider,
            long expectedAmount,
            String expectedCurrency,
            String existingRef, UUID refundId, UUID paymentId, String operationId) {
        if (resp.status() != PaymentProcessor.NormalizedStatus.SUCCEEDED
                && resp.status() != PaymentProcessor.NormalizedStatus.FAILED) {
            return true;
        }
        if (!refundId.toString().equals(resp.refundId()) || !paymentId.toString().equals(resp.paymentId())
                || operationId == null || !operationId.equals(resp.operationId())) {
            return false;
        }
        if (resp.provider() == null || !resp.provider().equalsIgnoreCase(expectedProvider)) {
            return false;
        }
        if (resp.amountPaise() != expectedAmount || resp.currency() == null || !resp.currency().equalsIgnoreCase(expectedCurrency)) {
            return false;
        }
        if (resp.status() == PaymentProcessor.NormalizedStatus.SUCCEEDED && (resp.processorRef() == null || resp.processorRef().isBlank())) {
            return false;
        }
        return existingRef == null || resp.processorRef() == null || existingRef.equals(resp.processorRef());
    }

    public java.util.Optional<ClaimedRefundTask> claimRefundTaskById(String ownerId, UUID refundId) {
        var rows = jdbcTemplate.query("""
                WITH cte AS (
                    SELECT id FROM outbox_tasks
                    WHERE aggregate_type = 'REFUND'
                      AND aggregate_id = ?
                      AND status IN ('PENDING', 'ESCALATED')
                      AND (locked_until IS NULL OR locked_until < NOW())
                    ORDER BY created_at ASC
                    LIMIT 1
                    FOR UPDATE SKIP LOCKED
                )
                UPDATE outbox_tasks t
                SET locked_by = ?,
                    locked_until = NOW() + INTERVAL '30 seconds',
                    fencing_token = fencing_token + 1,
                    updated_at = NOW()
                FROM cte WHERE t.id = cte.id
                RETURNING t.id, t.aggregate_id, t.fencing_token, t.retry_count
                """,
                (rs, i) -> new ClaimedRefundTask(
                        UUID.fromString(rs.getString("id")),
                        UUID.fromString(rs.getString("aggregate_id")),
                        rs.getLong("fencing_token"),
                        rs.getInt("retry_count")),
                refundId, ownerId);
        return rows.stream().findFirst();
    }

    public boolean applyTerminalRefundAndCompleteFenced(ClaimedRefundTask task, String ownerId, String targetStatus, String processorRef) {
        Boolean completed = txTemplate.execute(status -> {
            if (completeTaskFenced(task.taskId(), ownerId, task.fencingToken()) != 1) {
                status.setRollbackOnly();
                return false;
            }
            jdbcTemplate.update("""
                    UPDATE refunds
                    SET status = ?, processor_ref = COALESCE(?, processor_ref),
                        last_verified_status = ?, last_verified_at = NOW(), updated_at = NOW()
                    WHERE id = ? AND status <> 'SUCCEEDED'
                    """, targetStatus, processorRef, targetStatus, task.refundId());
            return true;
        });
        boolean ok = Boolean.TRUE.equals(completed);
        if (ok && metrics != null) {
            try { metrics.recordRefundCompleted(targetStatus); } catch (Exception ignored) {}
        }
        return ok;
    }

    public int completeTaskFenced(UUID taskId, String ownerId, long fencingToken) {
        return jdbcTemplate.update("""
                UPDATE outbox_tasks
                SET status = 'COMPLETED', locked_by = NULL, locked_until = NULL, updated_at = NOW()
                WHERE id = ? AND locked_by = ? AND fencing_token = ? AND locked_until > NOW()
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
                WHERE id = ? AND locked_by = ? AND fencing_token = ? AND locked_until > NOW()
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
                        VALUES (?, ?, 'REFUND_RETRY_EXHAUSTED', 'HIGH', 'Refund outbox retries exhausted; manual/reconciliation check required', 'OPEN')
                        ON CONFLICT (order_id, alert_type) DO UPDATE SET last_checked_at = NOW()
                        """, UUID.randomUUID(), orderId);
            }
        });
    }
}
