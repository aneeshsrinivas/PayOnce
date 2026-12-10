package com.payonce.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.payonce.attempts.PaymentAttemptService;
import com.payonce.orders.OrderService;
import com.payonce.poller.StatusPollingWorker;
import com.payonce.webhooks.WebhookService;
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
class Phase3OutboxAndWebhookIntegrationTest {

    @Autowired
    private com.payonce.transitions.TransitionEngine transitionEngine;

    @Autowired
    private OrderService orderService;

    @Autowired
    private PaymentAttemptService attemptService;

    @Autowired
    private OutboxWorker outboxWorker;

    @Autowired
    private StatusPollingWorker pollingWorker;

    @Autowired
    private WebhookService webhookService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    void verifyTestDb() {
        String dbName = jdbcTemplate.queryForObject("SELECT current_database()", String.class);
        assertThat(dbName).isEqualTo("payonce_test");
    }

    @Test
    void fencedOutboxClaimPreventsStaleWorkerCompletion() {
        var order = orderService.createOrGetOrder("stall-p3-fence", 5000, "p3-f-" + UUID.randomUUID()).order();
        var att = attemptService.initiateAttempt(order.getId(), "att-" + UUID.randomUUID(), null, "SUCCESS").attempt();

        var claimed1 = outboxWorker.claimDueTasks("worker-A", 100).stream()
                .filter(t -> t.aggregateId().equals(att.getId()))
                .findFirst()
                .orElseThrow();
        assertThat(claimed1.fencingToken()).isEqualTo(1L);

        // Simulate lease expiry & reclaim by worker-B
        jdbcTemplate.update("UPDATE outbox_tasks SET locked_until = NOW() - INTERVAL '1 second' WHERE id = ?", claimed1.taskId());
        var claimed2 = outboxWorker.claimDueTasks("worker-B", 100).stream()
                .filter(t -> t.aggregateId().equals(att.getId()))
                .findFirst()
                .orElseThrow();
        assertThat(claimed2.fencingToken()).isEqualTo(2L);

        // Stale worker-A (fence=1) cannot complete or reschedule
        assertThat(outboxWorker.completeTaskFenced(claimed1.taskId(), "worker-A", 1L)).isZero();
        assertThat(outboxWorker.rescheduleTaskFenced(claimed1.taskId(), "worker-A", 1L, 5, "ERR")).isZero();

        // Current owner worker-B (fence=2) succeeds
        assertThat(outboxWorker.completeTaskFenced(claimed2.taskId(), "worker-B", 2L)).isEqualTo(1);
    }

    @Test
    void webhookServiceDeduplicatesEquivalentAndRejectsConflictingPayload() throws Exception {
        var order = orderService.createOrGetOrder("stall-p3-wh", 6000, "p3-wh-" + UUID.randomUUID()).order();
        var att = attemptService.initiateAttempt(order.getId(), "att-" + UUID.randomUUID(), null, "PENDING").attempt();

        String evId = "evt_p3_" + UUID.randomUUID().toString().substring(0, 8);
        String body1 = """
                {"eventId":"%s","provider":"MOCK","paymentId":"%s","operationId":"%s","processorRef":"ref-p3","amountPaise":6000,"currency":"INR","status":"SUCCEEDED"}
                """.formatted(evId, att.getId(), att.getExternalOperationId());
        var res1 = webhookService.processVerifiedWebhook(objectMapper.readTree(body1), "hash-1");
        assertThat(res1.get("status")).isEqualTo("APPLIED");

        // Equivalent duplicate
        var res2 = webhookService.processVerifiedWebhook(objectMapper.readTree(body1), "hash-1");
        assertThat(res2.get("status")).isEqualTo("DUPLICATE_IGNORED");

        // Conflicting payload with same eventId -> 422
        assertThatThrownBy(() -> webhookService.processVerifiedWebhook(objectMapper.readTree(body1), "hash-DIFFERENT"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("422");
    }

    @Test
    void pollingClaimPreventsConcurrentDoubleClaim() {
        var order = orderService.createOrGetOrder("stall-p3-poll", 5000, "p3-p-" + UUID.randomUUID()).order();
        var att = attemptService.initiateAttempt(order.getId(), "att-" + UUID.randomUUID(), null, "PENDING").attempt();
        jdbcTemplate.update("UPDATE payment_attempts SET status = 'PENDING', next_poll_at = NOW() - INTERVAL '1 second' WHERE id = ?", att.getId());

        var c1 = pollingWorker.claimDueAttempts("poller-1", 1000);
        var c2 = pollingWorker.claimDueAttempts("poller-2", 1000);
        assertThat(c1).contains(att.getId());
        assertThat(c2).doesNotContain(att.getId());
    }

    @Test
    void transitionEngineRejectsIncompleteOrConflictingEvidence() {
        var order = orderService.createOrGetOrder("stall-p3-ev", 5000, "p3-ev-" + UUID.randomUUID()).order();
        var att = attemptService.initiateAttempt(order.getId(), "att-" + UUID.randomUUID(), null, "SUCCESS").attempt();

        var missingProvider = new com.payonce.transitions.PaymentObservation(
                "", order.getId(), att.getId(), att.getExternalOperationId(), "ref_1",
                com.payonce.processor.PaymentProcessor.NormalizedStatus.SUCCEEDED, 5000, "INR",
                com.payonce.transitions.PaymentObservation.ObservationSource.WEBHOOK, "ev1", java.time.Instant.now(), "test");
        assertThat(transitionEngine.applyPaymentObservation(missingProvider).outcome())
                .isEqualTo(com.payonce.transitions.TransitionEngine.ObservationOutcome.REJECTED_EVIDENCE);

        var missingOp = new com.payonce.transitions.PaymentObservation(
                "MOCK", order.getId(), att.getId(), "", "ref_1",
                com.payonce.processor.PaymentProcessor.NormalizedStatus.SUCCEEDED, 5000, "INR",
                com.payonce.transitions.PaymentObservation.ObservationSource.WEBHOOK, "ev2", java.time.Instant.now(), "test");
        assertThat(transitionEngine.applyPaymentObservation(missingOp).outcome())
                .isEqualTo(com.payonce.transitions.TransitionEngine.ObservationOutcome.REJECTED_EVIDENCE);

        var missingRef = new com.payonce.transitions.PaymentObservation(
                "MOCK", order.getId(), att.getId(), att.getExternalOperationId(), "",
                com.payonce.processor.PaymentProcessor.NormalizedStatus.SUCCEEDED, 5000, "INR",
                com.payonce.transitions.PaymentObservation.ObservationSource.WEBHOOK, "ev3", java.time.Instant.now(), "test");
        assertThat(transitionEngine.applyPaymentObservation(missingRef).outcome())
                .isEqualTo(com.payonce.transitions.TransitionEngine.ObservationOutcome.REJECTED_EVIDENCE);

        var badAmount = new com.payonce.transitions.PaymentObservation(
                "MOCK", order.getId(), att.getId(), att.getExternalOperationId(), "ref_1",
                com.payonce.processor.PaymentProcessor.NormalizedStatus.SUCCEEDED, 4999, "INR",
                com.payonce.transitions.PaymentObservation.ObservationSource.WEBHOOK, "ev4", java.time.Instant.now(), "test");
        assertThat(transitionEngine.applyPaymentObservation(badAmount).outcome())
                .isEqualTo(com.payonce.transitions.TransitionEngine.ObservationOutcome.REJECTED_EVIDENCE);
    }

    @Test
    void expiredOutboxLeaseReclaimPreventsStaleWorkerMutation() {
        var order = orderService.createOrGetOrder("stall-p3-exp", 5000, "p3-exp-" + UUID.randomUUID()).order();
        var att = attemptService.initiateAttempt(order.getId(), "att-" + UUID.randomUUID(), null, "PENDING").attempt();

        var c1 = outboxWorker.claimDueTasks("worker-1", 1000).stream()
                .filter(t -> t.aggregateId().equals(att.getId())).findFirst().orElseThrow();

        jdbcTemplate.update("UPDATE outbox_tasks SET locked_until = NOW() - INTERVAL '5 seconds' WHERE id = ?", c1.taskId());

        var c2 = outboxWorker.claimDueTasks("worker-2", 1000).stream()
                .filter(t -> t.aggregateId().equals(att.getId())).findFirst().orElseThrow();
        assertThat(c2.fencingToken()).isGreaterThan(c1.fencingToken());

        assertThat(outboxWorker.completeTaskFenced(c1.taskId(), "worker-1", c1.fencingToken())).isZero();
        assertThat(outboxWorker.rescheduleTaskFenced(c1.taskId(), "worker-1", c1.fencingToken(), 5, "stale")).isZero();
        assertThat(outboxWorker.completeTaskFenced(c2.taskId(), "worker-2", c2.fencingToken())).isEqualTo(1);
    }
}
