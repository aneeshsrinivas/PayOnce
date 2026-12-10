package com.payonce.transitions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.payonce.attempts.PaymentAttemptService;
import com.payonce.orders.OrderService;
import com.payonce.outbox.OutboxWorker;
import com.payonce.poller.StatusPollingWorker;
import com.payonce.processor.PaymentProcessor.NormalizedStatus;
import com.payonce.transitions.PaymentObservation.ObservationSource;
import com.payonce.transitions.TransitionEngine.ObservationOutcome;
import com.payonce.webhooks.WebhookService;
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
class Phase4AEvidenceAndFencingIntegrationTest {

    @Autowired private OrderService orderService;
    @Autowired private PaymentAttemptService attemptService;
    @Autowired private TransitionEngine transitionEngine;
    @Autowired private OutboxWorker outboxWorker;
    @Autowired private StatusPollingWorker pollingWorker;
    @Autowired private WebhookService webhookService;
    @Autowired private com.fasterxml.jackson.databind.ObjectMapper objectMapper;
    @Autowired private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void resetTestDb() {
        String dbName = jdbcTemplate.queryForObject("SELECT current_database()", String.class);
        assertThat(dbName).isEqualTo("payonce_test");
        jdbcTemplate.execute("TRUNCATE orders, payment_attempts, outbox_tasks, webhook_events, reconciliation_alerts, refunds, transition_logs CASCADE");
    }

    @Test
    void atomicEscalationCreatesOneAlert() {
        var order = orderService.createOrGetOrder("stall-4a-esc", 5000, "4a-esc-" + UUID.randomUUID()).order();
        var att = attemptService.initiateAttempt(order.getId(), "att-" + UUID.randomUUID(), null, "PENDING").attempt();
        var claimed = outboxWorker.claimDueTasks("worker-esc", 10).getFirst();

        outboxWorker.escalateTaskFenced(claimed.taskId(), "worker-esc", claimed.fencingToken(), order.getId(), "exhausted");

        String status = jdbcTemplate.queryForObject("SELECT status FROM outbox_tasks WHERE id = ?", String.class, claimed.taskId());
        Integer alerts = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reconciliation_alerts WHERE order_id = ?", Integer.class, order.getId());
        assertThat(status).isEqualTo("ESCALATED");
        assertThat(alerts).isEqualTo(1);
    }

    @Test
    void staleWorkerCannotSetSubmissionMarkerAfterOwnershipLoss() {
        var order = orderService.createOrGetOrder("stall-4a-sub", 5000, "4a-sub-" + UUID.randomUUID()).order();
        var att = attemptService.initiateAttempt(order.getId(), "att-" + UUID.randomUUID(), null, "SUCCESS").attempt();
        var c1 = outboxWorker.claimDueTasks("worker-1", 10).getFirst();

        jdbcTemplate.update("UPDATE outbox_tasks SET locked_until = NOW() - INTERVAL '5 seconds' WHERE id = ?", c1.taskId());
        var c2 = outboxWorker.claimDueTasks("worker-2", 10).getFirst();
        assertThat(c2.fencingToken()).isGreaterThan(c1.fencingToken());

        // Stale worker-1 cannot mark submission_started_at
        outboxWorker.processClaimedTask(c1, "worker-1");
        Integer marked = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM payment_attempts WHERE id = ? AND submission_started_at IS NOT NULL",
                Integer.class, att.getId());
        assertThat(marked).isZero();
    }

    @Test
    void duplicateRefundObligationRecoveredAndIdempotent() {
        var order = orderService.createOrGetOrder("stall-4a-dup", 5000, "4a-dup-" + UUID.randomUUID()).order();
        var att1 = attemptService.initiateAttempt(order.getId(), "att1-" + UUID.randomUUID(), null, "SUCCESS").attempt();
        var res1 = transitionEngine.applyPaymentObservation(new PaymentObservation(
                "MOCK", order.getId(), att1.getId(), att1.getExternalOperationId(), "ref_1",
                NormalizedStatus.SUCCEEDED, 5000, "INR", ObservationSource.PAYMENT_SUBMISSION, null, Instant.now(), "c1"));
        assertThat(res1.outcome()).isEqualTo(ObservationOutcome.APPLIED);

        // Simulate second attempt succeeding
        jdbcTemplate.update("INSERT INTO payment_attempts (id, order_id, idempotency_key, external_operation_id, amount_paise, status, simulate_mode) VALUES (?, ?, ?, ?, 5000, 'SUCCEEDED', 'SUCCESS')",
                UUID.randomUUID(), order.getId(), "k2", "op_2");
        UUID att2Id = jdbcTemplate.queryForObject("SELECT id FROM payment_attempts WHERE external_operation_id = 'op_2'", UUID.class);

        var res2 = transitionEngine.applyPaymentObservation(new PaymentObservation(
                "MOCK", order.getId(), att2Id, "op_2", "ref_2",
                NormalizedStatus.SUCCEEDED, 5000, "INR", ObservationSource.WEBHOOK, "ev_dup", Instant.now(), "c2"));
        assertThat(res2.outcome()).isEqualTo(ObservationOutcome.IDEMPOTENT_NOOP);
        Integer refunds = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM refunds WHERE order_id = ?", Integer.class, order.getId());
        assertThat(refunds).isEqualTo(1);
    }

    @Test
    void transitionEngineValidatesProviderOpRefAmountAndOldAttempts() {
        var order = orderService.createOrGetOrder("stall-4a-ev", 5000, "4a-ev-" + UUID.randomUUID()).order();
        var att1 = attemptService.initiateAttempt(order.getId(), "att1-" + UUID.randomUUID(), null, "FAILURE").attempt();

        // Unsupported provider
        assertThat(transitionEngine.applyPaymentObservation(new PaymentObservation(
                "STRIPE", order.getId(), att1.getId(), att1.getExternalOperationId(), "ref_1",
                NormalizedStatus.SUCCEEDED, 5000, "INR", ObservationSource.WEBHOOK, "e1", Instant.now(), "c1")).outcome())
                .isEqualTo(ObservationOutcome.REJECTED_EVIDENCE);

        // Transport UNKNOWN preserves unresolved state
        assertThat(transitionEngine.applyPaymentObservation(new PaymentObservation(
                null, order.getId(), att1.getId(), null, null,
                NormalizedStatus.UNKNOWN, 0, null, ObservationSource.PAYMENT_SUBMISSION, null, Instant.now(), "c2")).outcome())
                .isEqualTo(ObservationOutcome.IDEMPOTENT_NOOP);

        // Old attempt FAILED while newer attempt is unresolved must NOT mark order FAILED
        UUID att2Id = UUID.randomUUID();
        jdbcTemplate.update("UPDATE payment_attempts SET status = 'FAILED' WHERE id = ?", att1.getId());
        jdbcTemplate.update("INSERT INTO payment_attempts (id, order_id, idempotency_key, external_operation_id, amount_paise, status, simulate_mode) VALUES (?, ?, ?, ?, 5000, 'PENDING', 'PENDING')",
                att2Id, order.getId(), "k2", "op_2");
        transitionEngine.applyPaymentObservation(new PaymentObservation(
                "MOCK", order.getId(), att1.getId(), att1.getExternalOperationId(), null,
                NormalizedStatus.FAILED, 5000, "INR", ObservationSource.STATUS_POLLING, null, Instant.now(), "c3"));
        String orderStatus = jdbcTemplate.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, order.getId());
        assertThat(orderStatus).isNotEqualTo("FAILED");
    }

    @Test
    void pollingFencingTokenPreventsStaleScheduleOverwrite() {
        var order = orderService.createOrGetOrder("stall-4a-poll", 5000, "4a-poll-" + UUID.randomUUID()).order();
        var att = attemptService.initiateAttempt(order.getId(), "att-" + UUID.randomUUID(), null, "PENDING").attempt();
        jdbcTemplate.update("UPDATE payment_attempts SET status = 'PENDING', next_poll_at = NOW() - INTERVAL '1 second' WHERE id = ?", att.getId());

        var c1 = pollingWorker.claimDueAttemptsFenced("poller-1", 10).getFirst();
        jdbcTemplate.update("UPDATE payment_attempts SET poll_locked_until = NOW() - INTERVAL '5 seconds' WHERE id = ?", att.getId());
        var c2 = pollingWorker.claimDueAttemptsFenced("poller-2", 10).getFirst();
        assertThat(c2.pollFencingToken()).isGreaterThan(c1.pollFencingToken());

        // Stale poller-1 cannot overwrite poll_locked_by
        pollingWorker.pollSingle(att.getId(), "poller-1");
        String lockOwner = jdbcTemplate.queryForObject("SELECT poll_locked_by FROM payment_attempts WHERE id = ?", String.class, att.getId());
        assertThat(lockOwner).isEqualTo("poller-2");
    }

    @Test
    void webhookRejectsMissingProviderAndInvalidUuid() throws Exception {
        var badUuidNode = objectMapper.readTree("{\"eventId\":\"e1\",\"paymentId\":\"bad-uuid\",\"status\":\"SUCCEEDED\",\"amountPaise\":5000,\"currency\":\"INR\"}");
        var missingProvNode = objectMapper.readTree("{\"eventId\":\"e2\",\"paymentId\":\"" + UUID.randomUUID() + "\",\"status\":\"SUCCEEDED\",\"amountPaise\":5000,\"currency\":\"INR\"}");
        assertThatThrownBy(() -> webhookService.processVerifiedWebhook(badUuidNode, "h1"))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> webhookService.processVerifiedWebhook(missingProvNode, "h2"))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void escalationRollsBackWhenAlertInsertFailsAndRecoversOnRetry() {
        var order = orderService.createOrGetOrder("stall-4a-esc-rb", 5000, "4a-escrb-" + UUID.randomUUID()).order();
        attemptService.initiateAttempt(order.getId(), "att-" + UUID.randomUUID(), null, "PENDING");
        var claimed = outboxWorker.claimDueTasks("worker-rb", 10).getFirst();

        jdbcTemplate.execute("""
                CREATE OR REPLACE FUNCTION fail_alert_insert() RETURNS trigger AS $$
                BEGIN RAISE EXCEPTION 'simulated_alert_failure'; END;
                $$ LANGUAGE plpgsql;
                CREATE TRIGGER trg_fail_alert BEFORE INSERT ON reconciliation_alerts
                FOR EACH ROW EXECUTE FUNCTION fail_alert_insert();
                """);
        try {
            assertThatThrownBy(() -> outboxWorker.escalateTaskFenced(
                    claimed.taskId(), "worker-rb", claimed.fencingToken(), order.getId(), "exhausted"))
                    .hasMessageContaining("simulated_alert_failure");
        } finally {
            jdbcTemplate.execute("DROP TRIGGER IF EXISTS trg_fail_alert ON reconciliation_alerts; DROP FUNCTION IF EXISTS fail_alert_insert();");
        }

        String statusAfterFail = jdbcTemplate.queryForObject("SELECT status FROM outbox_tasks WHERE id = ?", String.class, claimed.taskId());
        Integer alertsAfterFail = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reconciliation_alerts WHERE order_id = ?", Integer.class, order.getId());
        assertThat(statusAfterFail).isEqualTo("PENDING");
        assertThat(alertsAfterFail).isZero();

        outboxWorker.escalateTaskFenced(claimed.taskId(), "worker-rb", claimed.fencingToken(), order.getId(), "exhausted");
        String statusAfterRetry = jdbcTemplate.queryForObject("SELECT status FROM outbox_tasks WHERE id = ?", String.class, claimed.taskId());
        Integer alertsAfterRetry = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reconciliation_alerts WHERE order_id = ?", Integer.class, order.getId());
        assertThat(statusAfterRetry).isEqualTo("ESCALATED");
        assertThat(alertsAfterRetry).isEqualTo(1);
    }

    @Test
    void webhookRollsBackOnFailureAndRecoversOnRetry() throws Exception {
        var order = orderService.createOrGetOrder("stall-4a-wh-rb", 5000, "4a-whrb-" + UUID.randomUUID()).order();
        var att = attemptService.initiateAttempt(order.getId(), "att-" + UUID.randomUUID(), null, "SUCCESS").attempt();
        String eventId = "ev-rb-" + UUID.randomUUID();
        var payload = objectMapper.readTree("""
                {"eventId":"%s","provider":"MOCK","paymentId":"%s","operationId":"%s","processorRef":"ref_rb","status":"SUCCEEDED","amountPaise":5000,"currency":"INR"}
                """.formatted(eventId, att.getId(), att.getExternalOperationId()));

        jdbcTemplate.execute("""
                CREATE OR REPLACE FUNCTION fail_order_update() RETURNS trigger AS $$
                BEGIN RAISE EXCEPTION 'simulated_order_update_failure'; END;
                $$ LANGUAGE plpgsql;
                CREATE TRIGGER trg_fail_order BEFORE UPDATE ON orders
                FOR EACH ROW EXECUTE FUNCTION fail_order_update();
                """);
        try {
            assertThatThrownBy(() -> webhookService.processVerifiedWebhook(payload, "hash_rb"))
                    .hasMessageContaining("simulated_order_update_failure");
        } finally {
            jdbcTemplate.execute("DROP TRIGGER IF EXISTS trg_fail_order ON orders; DROP FUNCTION IF EXISTS fail_order_update();");
        }

        Integer whCountAfterFail = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM webhook_events WHERE event_id = ?", Integer.class, eventId);
        String orderStatusAfterFail = jdbcTemplate.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, order.getId());
        assertThat(whCountAfterFail).isZero();
        assertThat(orderStatusAfterFail).isNotEqualTo("PAID");

        var retryRes = webhookService.processVerifiedWebhook(payload, "hash_rb");
        assertThat(retryRes.get("status")).isEqualTo("APPLIED");
        String orderStatusAfterRetry = jdbcTemplate.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, order.getId());
        assertThat(orderStatusAfterRetry).isEqualTo("PAID");
    }
}
