package com.payonce.transitions;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonce.attempts.PaymentAttemptService;
import com.payonce.orders.OrderService;
import com.payonce.processor.PaymentProcessor;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
class Phase1TransitionEngineIntegrationTest {

    @Autowired
    private OrderService orderService;

    @Autowired
    private PaymentAttemptService attemptService;

    @Autowired
    private TransitionEngine transitionEngine;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void verifyTestDb() {
        String dbName = jdbcTemplate.queryForObject("SELECT current_database()", String.class);
        assertThat(dbName).isEqualTo("payonce_test");
    }

    @Test
    void validSuccessAndRepeatedSamePaymentIdempotency() {
        var order = orderService.createOrGetOrder("stall-p1", 5000, "p1-" + UUID.randomUUID()).order();
        var att = attemptService.initiateAttempt(order.getId(), "att-" + UUID.randomUUID(), null, "SUCCESS").attempt();

        var obs = new PaymentObservation("MOCK", order.getId(), att.getId(), att.getExternalOperationId(),
                "ref-1", PaymentProcessor.NormalizedStatus.SUCCEEDED, 5000, "INR",
                PaymentObservation.ObservationSource.PAYMENT_SUBMISSION, null, Instant.now(), "corr-1");

        var res1 = transitionEngine.applyPaymentObservation(obs);
        assertThat(res1.outcome()).isEqualTo(TransitionEngine.ObservationOutcome.APPLIED);
        assertThat(res1.orderStatus()).isEqualTo("PAID");

        // Repeated success for same payment -> IDEMPOTENT_NOOP, no refund, no extra transition log
        var res2 = transitionEngine.applyPaymentObservation(obs);
        assertThat(res2.outcome()).isEqualTo(TransitionEngine.ObservationOutcome.IDEMPOTENT_NOOP);

        Integer refunds = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM refunds WHERE order_id = ?", Integer.class, order.getId());
        assertThat(refunds).isZero();
    }

    @Test
    void invalidEvidenceAndStaleFailureAreRejected() {
        var order = orderService.createOrGetOrder("stall-p1-inv", 5000, "p1-inv-" + UUID.randomUUID()).order();
        var att = attemptService.initiateAttempt(order.getId(), "att-" + UUID.randomUUID(), null, "SUCCESS").attempt();

        // Wrong amount
        var badAmt = new PaymentObservation("MOCK", order.getId(), att.getId(), att.getExternalOperationId(),
                "ref-2", PaymentProcessor.NormalizedStatus.SUCCEEDED, 9999, "INR",
                PaymentObservation.ObservationSource.WEBHOOK, "ev-1", Instant.now(), "corr-2");
        assertThat(transitionEngine.applyPaymentObservation(badAmt).outcome())
                .isEqualTo(TransitionEngine.ObservationOutcome.REJECTED_EVIDENCE);

        // Wrong currency
        var badCur = new PaymentObservation("MOCK", order.getId(), att.getId(), att.getExternalOperationId(),
                "ref-2", PaymentProcessor.NormalizedStatus.SUCCEEDED, 5000, "USD",
                PaymentObservation.ObservationSource.WEBHOOK, "ev-2", Instant.now(), "corr-3");
        assertThat(transitionEngine.applyPaymentObservation(badCur).outcome())
                .isEqualTo(TransitionEngine.ObservationOutcome.REJECTED_EVIDENCE);

        // Mark PAID, then send stale FAILED -> STALE_IGNORED
        var ok = new PaymentObservation("MOCK", order.getId(), att.getId(), att.getExternalOperationId(),
                "ref-2", PaymentProcessor.NormalizedStatus.SUCCEEDED, 5000, "INR",
                PaymentObservation.ObservationSource.STATUS_POLLING, null, Instant.now(), "corr-4");
        assertThat(transitionEngine.applyPaymentObservation(ok).outcome())
                .isEqualTo(TransitionEngine.ObservationOutcome.APPLIED);

        var staleFail = new PaymentObservation("MOCK", order.getId(), att.getId(), att.getExternalOperationId(),
                "ref-2", PaymentProcessor.NormalizedStatus.FAILED, 5000, "INR",
                PaymentObservation.ObservationSource.WEBHOOK, "ev-3", Instant.now(), "corr-5");
        assertThat(transitionEngine.applyPaymentObservation(staleFail).outcome())
                .isEqualTo(TransitionEngine.ObservationOutcome.STALE_IGNORED);
        assertThat(orderService.getOrder(order.getId()).getStatus()).isEqualTo("PAID");
    }

    @Test
    void distinctAdditionalSuccessTriggersOneCorrectiveRefund() {
        var order = orderService.createOrGetOrder("stall-p1-dup", 7000, "p1-dup-" + UUID.randomUUID()).order();
        var att1 = attemptService.initiateAttempt(order.getId(), "att1-" + UUID.randomUUID(), null, "SUCCESS").attempt();

        transitionEngine.applyPaymentObservation(new PaymentObservation("MOCK", order.getId(), att1.getId(),
                att1.getExternalOperationId(), "ref-a", PaymentProcessor.NormalizedStatus.SUCCEEDED, 7000, "INR",
                PaymentObservation.ObservationSource.PAYMENT_SUBMISSION, null, Instant.now(), "c1"));

        // Inject a second distinct attempt record for the same order
        UUID att2Id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO payment_attempts (id, order_id, status, amount_paise, external_operation_id, created_at, updated_at)
                VALUES (?, ?, 'PENDING', 7000, ?, NOW(), NOW())
                """, att2Id, order.getId(), "op_" + att2Id);

        var dupObs = new PaymentObservation("MOCK", order.getId(), att2Id, "op_" + att2Id,
                "ref-b", PaymentProcessor.NormalizedStatus.SUCCEEDED, 7000, "INR",
                PaymentObservation.ObservationSource.WEBHOOK, "ev-dup", Instant.now(), "c2");

        assertThat(transitionEngine.applyPaymentObservation(dupObs).outcome())
                .isEqualTo(TransitionEngine.ObservationOutcome.DUPLICATE_COLLECTION_DETECTED);
        // Repeated observation of att2Id must not create a second refund
        transitionEngine.applyPaymentObservation(dupObs);

        Integer refunds = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM refunds WHERE order_id = ?", Integer.class, order.getId());
        assertThat(refunds).isEqualTo(1);
        assertThat(orderService.getOrder(order.getId()).getStatus()).isEqualTo("PAID");
    }

    @Test
    void concurrentWebhookAndPollingSuccessSerializeCleanly() throws Exception {
        var order = orderService.createOrGetOrder("stall-p1-conc", 5000, "p1-conc-" + UUID.randomUUID()).order();
        var att = attemptService.initiateAttempt(order.getId(), "att-" + UUID.randomUUID(), null, "SUCCESS").attempt();

        CountDownLatch barrier = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<TransitionEngine.ObservationOutcome> t1 = () -> {
                barrier.await();
                return transitionEngine.applyPaymentObservation(new PaymentObservation("MOCK", order.getId(), att.getId(),
                        att.getExternalOperationId(), "ref-c", PaymentProcessor.NormalizedStatus.SUCCEEDED, 5000, "INR",
                        PaymentObservation.ObservationSource.WEBHOOK, "ev-c", Instant.now(), "w1")).outcome();
            };
            Callable<TransitionEngine.ObservationOutcome> t2 = () -> {
                barrier.await();
                return transitionEngine.applyPaymentObservation(new PaymentObservation("MOCK", order.getId(), att.getId(),
                        att.getExternalOperationId(), "ref-c", PaymentProcessor.NormalizedStatus.SUCCEEDED, 5000, "INR",
                        PaymentObservation.ObservationSource.STATUS_POLLING, null, Instant.now(), "p1")).outcome();
            };
            Future<TransitionEngine.ObservationOutcome> f1 = pool.submit(t1);
            Future<TransitionEngine.ObservationOutcome> f2 = pool.submit(t2);
            barrier.countDown();
            List<TransitionEngine.ObservationOutcome> outcomes = List.of(f1.get(), f2.get());
            assertThat(outcomes).containsExactlyInAnyOrder(
                    TransitionEngine.ObservationOutcome.APPLIED,
                    TransitionEngine.ObservationOutcome.IDEMPOTENT_NOOP);
        }
    }
}
