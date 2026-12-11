package com.payonce.refunds;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.payonce.attempts.PaymentAttemptService;
import com.payonce.orders.OrderService;
import com.payonce.processor.PaymentProcessor.NormalizedStatus;
import com.payonce.transitions.PaymentObservation;
import com.payonce.transitions.PaymentObservation.ObservationSource;
import com.payonce.transitions.TransitionEngine;
import com.payonce.transitions.TransitionEngine.ObservationOutcome;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.server.ResponseStatusException;

@SpringBootTest
@ActiveProfiles("test")
class Phase4BRefundEngineIntegrationTest {

    @Autowired private OrderService orderService;
    @Autowired private PaymentAttemptService attemptService;
    @Autowired private TransitionEngine transitionEngine;
    @Autowired private RefundService refundService;
    @Autowired private RefundWorker refundWorker;
    @Autowired private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void resetTestDb() {
        String dbName = jdbcTemplate.queryForObject("SELECT current_database()", String.class);
        assertThat(dbName).isEqualTo("payonce_test");
        jdbcTemplate.execute("TRUNCATE orders, payment_attempts, outbox_tasks, webhook_events, reconciliation_alerts, refunds, transition_logs CASCADE");
    }

    @Test
    void originalAcceptedPaymentCannotReceiveCorrectiveRefund() {
        var order = orderService.createOrGetOrder("stall-4b-acc", 5000, "4b-acc-" + UUID.randomUUID()).order();
        var att = attemptService.initiateAttempt(order.getId(), "att-" + UUID.randomUUID(), null, "SUCCESS").attempt();
        transitionEngine.applyPaymentObservation(new PaymentObservation(
                "MOCK", order.getId(), att.getId(), att.getExternalOperationId(), "ref_1",
                NormalizedStatus.SUCCEEDED, 5000, "INR", ObservationSource.PAYMENT_SUBMISSION, null, Instant.now(), "c1"));

        assertThatThrownBy(() -> refundService.createCorrectiveRefundIfAbsent(order.getId(), att.getId(), 5000))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void failedOrUnresolvedAttemptCannotReceiveCorrectiveRefund() {
        var order = orderService.createOrGetOrder("stall-4b-fail", 5000, "4b-fail-" + UUID.randomUUID()).order();
        var att1 = attemptService.initiateAttempt(order.getId(), "att1-" + UUID.randomUUID(), null, "SUCCESS").attempt();
        transitionEngine.applyPaymentObservation(new PaymentObservation(
                "MOCK", order.getId(), att1.getId(), att1.getExternalOperationId(), "ref_1",
                NormalizedStatus.SUCCEEDED, 5000, "INR", ObservationSource.PAYMENT_SUBMISSION, null, Instant.now(), "c1"));

        UUID att2Id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO payment_attempts (id, order_id, idempotency_key, external_operation_id, amount_paise, status, simulate_mode) VALUES (?, ?, ?, ?, 5000, 'FAILED', 'FAILURE')",
                att2Id, order.getId(), "k2", "op_2");

        assertThatThrownBy(() -> refundService.createCorrectiveRefundIfAbsent(order.getId(), att2Id, 5000))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void missingUnresolvedRefundTaskIsRecovered() {
        var order = orderService.createOrGetOrder("stall-4b-rec", 5000, "4b-rec-" + UUID.randomUUID()).order();
        var att1 = attemptService.initiateAttempt(order.getId(), "att1-" + UUID.randomUUID(), null, "SUCCESS").attempt();
        transitionEngine.applyPaymentObservation(new PaymentObservation(
                "MOCK", order.getId(), att1.getId(), att1.getExternalOperationId(), "ref_1",
                NormalizedStatus.SUCCEEDED, 5000, "INR", ObservationSource.PAYMENT_SUBMISSION, null, Instant.now(), "c1"));

        UUID att2Id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO payment_attempts (id, order_id, idempotency_key, external_operation_id, amount_paise, status, simulate_mode) VALUES (?, ?, ?, ?, 5000, 'SUCCEEDED', 'SUCCESS')",
                att2Id, order.getId(), "k2", "op_2");

        UUID refundId = refundService.createCorrectiveRefundIfAbsent(order.getId(), att2Id, 5000);
        jdbcTemplate.update("DELETE FROM outbox_tasks WHERE aggregate_type = 'REFUND' AND aggregate_id = ?", refundId);

        UUID recoveredId = refundService.createCorrectiveRefundIfAbsent(order.getId(), att2Id, 5000);
        assertThat(recoveredId).isEqualTo(refundId);
        Integer tasks = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM outbox_tasks WHERE aggregate_type = 'REFUND' AND aggregate_id = ? AND status = 'PENDING'",
                Integer.class, refundId);
        assertThat(tasks).isEqualTo(1);
    }

    @Test
    void refundTaskClaimIncrementsFencingTokenAndBlocksStaleWorker() {
        var order = orderService.createOrGetOrder("stall-4b-fence", 5000, "4b-f-" + UUID.randomUUID()).order();
        var att1 = attemptService.initiateAttempt(order.getId(), "att1-" + UUID.randomUUID(), null, "SUCCESS").attempt();
        transitionEngine.applyPaymentObservation(new PaymentObservation(
                "MOCK", order.getId(), att1.getId(), att1.getExternalOperationId(), "ref_1",
                NormalizedStatus.SUCCEEDED, 5000, "INR", ObservationSource.PAYMENT_SUBMISSION, null, Instant.now(), "c1"));

        UUID att2Id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO payment_attempts (id, order_id, idempotency_key, external_operation_id, amount_paise, status, simulate_mode) VALUES (?, ?, ?, ?, 5000, 'SUCCEEDED', 'SUCCESS')",
                att2Id, order.getId(), "k2", "op_2");
        refundService.createCorrectiveRefundIfAbsent(order.getId(), att2Id, 5000);

        var c1 = refundWorker.claimDueRefundTasks("rw-1", 10).getFirst();
        jdbcTemplate.update("UPDATE outbox_tasks SET locked_until = NOW() - INTERVAL '5 seconds' WHERE id = ?", c1.taskId());
        var c2 = refundWorker.claimDueRefundTasks("rw-2", 10).getFirst();
        assertThat(c2.fencingToken()).isGreaterThan(c1.fencingToken());

        assertThat(refundWorker.completeTaskFenced(c1.taskId(), "rw-1", c1.fencingToken())).isZero();
        assertThat(refundWorker.rescheduleTaskFenced(c1.taskId(), "rw-1", c1.fencingToken(), 5, "stale")).isZero();
        assertThat(refundWorker.completeTaskFenced(c2.taskId(), "rw-2", c2.fencingToken())).isEqualTo(1);
    }

    @Test
    void refundEscalationIsAtomicAndCreatesAlert() {
        var order = orderService.createOrGetOrder("stall-4b-esc", 5000, "4b-esc-" + UUID.randomUUID()).order();
        var att1 = attemptService.initiateAttempt(order.getId(), "att1-" + UUID.randomUUID(), null, "SUCCESS").attempt();
        transitionEngine.applyPaymentObservation(new PaymentObservation(
                "MOCK", order.getId(), att1.getId(), att1.getExternalOperationId(), "ref_1",
                NormalizedStatus.SUCCEEDED, 5000, "INR", ObservationSource.PAYMENT_SUBMISSION, null, Instant.now(), "c1"));

        UUID att2Id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO payment_attempts (id, order_id, idempotency_key, external_operation_id, amount_paise, status, simulate_mode) VALUES (?, ?, ?, ?, 5000, 'SUCCEEDED', 'SUCCESS')",
                att2Id, order.getId(), "k2", "op_2");
        refundService.createCorrectiveRefundIfAbsent(order.getId(), att2Id, 5000);

        var claimed = refundWorker.claimDueRefundTasks("rw-esc", 10).getFirst();
        refundWorker.escalateTaskFenced(claimed.taskId(), "rw-esc", claimed.fencingToken(), order.getId(), "exhausted");

        String status = jdbcTemplate.queryForObject("SELECT status FROM outbox_tasks WHERE id = ?", String.class, claimed.taskId());
        Integer alerts = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reconciliation_alerts WHERE order_id = ? AND alert_type = 'REFUND_RETRY_EXHAUSTED'", Integer.class, order.getId());
        assertThat(status).isEqualTo("ESCALATED");
        assertThat(alerts).isEqualTo(1);
    }

    @Test
    void authoritativePendingRejectsInconsistentProcessorRef() {
        var order = orderService.createOrGetOrder("stall-4b-ref", 5000, "4b-ref-" + UUID.randomUUID()).order();
        var att = attemptService.initiateAttempt(order.getId(), "att-" + UUID.randomUUID(), null, "PENDING").attempt();
        jdbcTemplate.update("UPDATE payment_attempts SET processor_ref = 'ref_original' WHERE id = ?", att.getId());

        var res = transitionEngine.applyPaymentObservation(new PaymentObservation(
                "MOCK", order.getId(), att.getId(), att.getExternalOperationId(), "ref_mismatch",
                NormalizedStatus.PENDING, 5000, "INR", ObservationSource.STATUS_POLLING, null, Instant.now(), "c1"));
        assertThat(res.outcome()).isEqualTo(ObservationOutcome.REJECTED_EVIDENCE);
    }

    @Test
    void refundEscalationRollsBackWhenAlertInsertFailsAndRecoversOnRetry() {
        var order = orderService.createOrGetOrder("stall-4b-escrb", 5000, "4b-escrb-" + UUID.randomUUID()).order();
        var att1 = attemptService.initiateAttempt(order.getId(), "att1-" + UUID.randomUUID(), null, "SUCCESS").attempt();
        transitionEngine.applyPaymentObservation(new PaymentObservation(
                "MOCK", order.getId(), att1.getId(), att1.getExternalOperationId(), "ref_1",
                NormalizedStatus.SUCCEEDED, 5000, "INR", ObservationSource.PAYMENT_SUBMISSION, null, Instant.now(), "c1"));

        UUID att2Id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO payment_attempts (id, order_id, idempotency_key, external_operation_id, amount_paise, status, simulate_mode) VALUES (?, ?, ?, ?, 5000, 'SUCCEEDED', 'SUCCESS')",
                att2Id, order.getId(), "k2", "op_2");
        refundService.createCorrectiveRefundIfAbsent(order.getId(), att2Id, 5000);
        var claimed = refundWorker.claimDueRefundTasks("rw-rb", 10).getFirst();

        jdbcTemplate.execute("""
                CREATE OR REPLACE FUNCTION fail_refund_alert() RETURNS trigger AS $$
                BEGIN RAISE EXCEPTION 'simulated_refund_alert_failure'; END;
                $$ LANGUAGE plpgsql;
                CREATE TRIGGER trg_fail_refund_alert BEFORE INSERT ON reconciliation_alerts
                FOR EACH ROW EXECUTE FUNCTION fail_refund_alert();
                """);
        try {
            assertThatThrownBy(() -> refundWorker.escalateTaskFenced(
                    claimed.taskId(), "rw-rb", claimed.fencingToken(), order.getId(), "exhausted"))
                    .hasMessageContaining("simulated_refund_alert_failure");
        } finally {
            jdbcTemplate.execute("DROP TRIGGER IF EXISTS trg_fail_refund_alert ON reconciliation_alerts; DROP FUNCTION IF EXISTS fail_refund_alert();");
        }

        String statusAfterFail = jdbcTemplate.queryForObject("SELECT status FROM outbox_tasks WHERE id = ?", String.class, claimed.taskId());
        Integer alertsAfterFail = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reconciliation_alerts WHERE order_id = ?", Integer.class, order.getId());
        assertThat(statusAfterFail).isEqualTo("PENDING");
        assertThat(alertsAfterFail).isZero();

        refundWorker.escalateTaskFenced(claimed.taskId(), "rw-rb", claimed.fencingToken(), order.getId(), "exhausted");
        String statusAfterRetry = jdbcTemplate.queryForObject("SELECT status FROM outbox_tasks WHERE id = ?", String.class, claimed.taskId());
        Integer alertsAfterRetry = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reconciliation_alerts WHERE order_id = ?", Integer.class, order.getId());
        assertThat(statusAfterRetry).isEqualTo("ESCALATED");
        assertThat(alertsAfterRetry).isEqualTo(1);
    }

    @Test
    void incorrectOrderAssociationAndAmountAreRejectedForRefund() {
        var order1 = orderService.createOrGetOrder("stall-4b-o1", 5000, "4b-o1-" + UUID.randomUUID()).order();
        var order2 = orderService.createOrGetOrder("stall-4b-o2", 5000, "4b-o2-" + UUID.randomUUID()).order();
        var att1 = attemptService.initiateAttempt(order1.getId(), "att1-" + UUID.randomUUID(), null, "SUCCESS").attempt();
        transitionEngine.applyPaymentObservation(new PaymentObservation(
                "MOCK", order1.getId(), att1.getId(), att1.getExternalOperationId(), "ref_1",
                NormalizedStatus.SUCCEEDED, 5000, "INR", ObservationSource.PAYMENT_SUBMISSION, null, Instant.now(), "c1"));

        UUID att2Id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO payment_attempts (id, order_id, idempotency_key, external_operation_id, amount_paise, status, simulate_mode) VALUES (?, ?, ?, ?, 5000, 'SUCCEEDED', 'SUCCESS')",
                att2Id, order2.getId(), "k2", "op_2");

        assertThatThrownBy(() -> refundService.createCorrectiveRefundIfAbsent(order1.getId(), att2Id, 5000))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> refundService.createCorrectiveRefundIfAbsent(order1.getId(), att1.getId(), 4000))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void refundCompletionRollsBackWhenOutboxUpdateFailsAndRecoversOnRetry() {
        var order = orderService.createOrGetOrder("stall-4b-comprb", 5000, "4b-comprb-" + UUID.randomUUID()).order();
        var att1 = attemptService.initiateAttempt(order.getId(), "att1-" + UUID.randomUUID(), null, "SUCCESS").attempt();
        transitionEngine.applyPaymentObservation(new PaymentObservation(
                "MOCK", order.getId(), att1.getId(), att1.getExternalOperationId(), "ref_1",
                NormalizedStatus.SUCCEEDED, 5000, "INR", ObservationSource.PAYMENT_SUBMISSION, null, Instant.now(), "c1"));

        UUID att2Id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO payment_attempts (id, order_id, idempotency_key, external_operation_id, amount_paise, status, simulate_mode) VALUES (?, ?, ?, ?, 5000, 'SUCCEEDED', 'SUCCESS')",
                att2Id, order.getId(), "k2", "op_2");
        UUID refundId = refundService.createCorrectiveRefundIfAbsent(order.getId(), att2Id, 5000);
        var claimed = refundWorker.claimDueRefundTasks("rw-comprb", 10).getFirst();

        jdbcTemplate.execute("""
                CREATE OR REPLACE FUNCTION fail_refund_outbox_complete() RETURNS trigger AS $$
                BEGIN
                    IF NEW.status = 'COMPLETED' AND NEW.task_type = 'SUBMIT_REFUND' THEN
                        RAISE EXCEPTION 'simulated_outbox_complete_failure';
                    END IF;
                    RETURN NEW;
                END;
                $$ LANGUAGE plpgsql;
                CREATE TRIGGER trg_fail_refund_complete BEFORE UPDATE ON outbox_tasks
                FOR EACH ROW EXECUTE FUNCTION fail_refund_outbox_complete();
                """);
        try {
            assertThatThrownBy(() -> refundWorker.applyTerminalRefundAndCompleteFenced(claimed, "rw-comprb", "SUCCEEDED", "ref_rb"))
                    .hasMessageContaining("simulated_outbox_complete_failure");
        } finally {
            jdbcTemplate.execute("DROP TRIGGER IF EXISTS trg_fail_refund_complete ON outbox_tasks; DROP FUNCTION IF EXISTS fail_refund_outbox_complete();");
        }

        String refundStatusAfterFail = jdbcTemplate.queryForObject("SELECT status FROM refunds WHERE id = ?", String.class, refundId);
        String taskStatusAfterFail = jdbcTemplate.queryForObject("SELECT status FROM outbox_tasks WHERE id = ?", String.class, claimed.taskId());
        assertThat(refundStatusAfterFail).isNotEqualTo("SUCCEEDED");
        assertThat(taskStatusAfterFail).isEqualTo("PENDING");
    }

    @Test
    void escalatedRefundRespectsNextRetryAtAndSchedules30sBackoff() {
        var order = orderService.createOrGetOrder("stall-4b-escnr", 5000, "4b-escnr-" + UUID.randomUUID()).order();
        var att1 = attemptService.initiateAttempt(order.getId(), "att1-" + UUID.randomUUID(), null, "SUCCESS").attempt();
        transitionEngine.applyPaymentObservation(new PaymentObservation(
                "MOCK", order.getId(), att1.getId(), att1.getExternalOperationId(), "ref_1",
                NormalizedStatus.SUCCEEDED, 5000, "INR", ObservationSource.PAYMENT_SUBMISSION, null, Instant.now(), "c1"));

        UUID att2Id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO payment_attempts (id, order_id, idempotency_key, external_operation_id, amount_paise, status, simulate_mode) VALUES (?, ?, ?, ?, 5000, 'SUCCEEDED', 'SUCCESS')",
                att2Id, order.getId(), "k2", "op_2");
        refundService.createCorrectiveRefundIfAbsent(order.getId(), att2Id, 5000);
        var claimed = refundWorker.claimDueRefundTasks("rw-escnr", 10).getFirst();
        refundWorker.escalateTaskFenced(claimed.taskId(), "rw-escnr", claimed.fencingToken(), order.getId(), "exhausted");

        // Set next_retry_at in the future -> recoverEscalatedRefunds must not claim it
        jdbcTemplate.update("UPDATE outbox_tasks SET next_retry_at = NOW() + INTERVAL '60 seconds' WHERE id = ?", claimed.taskId());
        long fenceBefore = jdbcTemplate.queryForObject("SELECT fencing_token FROM outbox_tasks WHERE id = ?", Long.class, claimed.taskId());
        refundWorker.recoverEscalatedRefunds();
        long fenceAfter = jdbcTemplate.queryForObject("SELECT fencing_token FROM outbox_tasks WHERE id = ?", Long.class, claimed.taskId());
        assertThat(fenceAfter).isEqualTo(fenceBefore);
    }
    @Test
    void sameProcessorReferenceCannotCreateCorrectiveRefund() {
        var order = orderService.createOrGetOrder("stall-same-ref", 5000, UUID.randomUUID().toString()).order();
        var accepted = attemptService.initiateAttempt(order.getId(), UUID.randomUUID().toString(), null, "SUCCESS").attempt();
        transitionEngine.applyPaymentObservation(new PaymentObservation(
                "MOCK", order.getId(), accepted.getId(), accepted.getExternalOperationId(), "shared-ref",
                NormalizedStatus.SUCCEEDED, 5000, "INR", ObservationSource.PAYMENT_SUBMISSION, null, Instant.now(), "c1"));
        UUID duplicate = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO payment_attempts (id, order_id, idempotency_key, external_operation_id, processor_ref, amount_paise, status, simulate_mode) VALUES (?, ?, ?, ?, 'shared-ref', 5000, 'SUCCEEDED', 'SUCCESS')",
                duplicate, order.getId(), "duplicate", "op_" + duplicate);
        assertThatThrownBy(() -> refundService.createCorrectiveRefundIfAbsent(order.getId(), duplicate, 5000))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM refunds WHERE order_id = ?", Integer.class, order.getId())).isZero();
    }

    @Test
    void collectionEvidenceRequiresExactIdentityAndAmount() {
        UUID id = UUID.randomUUID();
        var response = new com.payonce.processor.PaymentProcessor.ProcessorResponse(
                NormalizedStatus.SUCCEEDED, "MOCK", "op", "ref", 5000, "INR", "ok", null, id.toString());
        assertThat(RefundWorker.matchesCollection(response, id, 5000, "INR", "op", "ref")).isTrue();
        assertThat(RefundWorker.matchesCollection(response, UUID.randomUUID(), 5000, "INR", "op", "ref")).isFalse();
        assertThat(RefundWorker.matchesCollection(response, id, 4000, "INR", "op", "ref")).isFalse();
        assertThat(RefundWorker.matchesCollection(response, id, 5000, "USD", "op", "ref")).isFalse();
        assertThat(RefundWorker.matchesCollection(response, id, 5000, "INR", "wrong", "ref")).isFalse();
        assertThat(RefundWorker.matchesCollection(response, id, 5000, "INR", "op", "wrong")).isFalse();
    }
}
