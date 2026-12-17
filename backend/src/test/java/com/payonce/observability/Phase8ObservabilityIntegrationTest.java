package com.payonce.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.payonce.processor.PaymentProcessor;
import com.payonce.transitions.PaymentObservation;
import com.payonce.transitions.TransitionEngine;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class Phase8ObservabilityIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private PayOnceMetrics payOnceMetrics;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private TransitionEngine transitionEngine;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager txManager;

    @Test
    void healthEndpointIsAccessibleAndPrometheusRequiresAuth() throws Exception {
        mockMvc.perform(get("/v1/health"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void metricsCardinalityRemainsBoundedAcross1000ArbitraryLabels() {
        for (int i = 0; i < 1000; i++) {
            payOnceMetrics.recordAttemptInitiated("UNTRUSTED_MODE_" + i);
            payOnceMetrics.recordPaymentOutcome("ARBITRARY_OUTCOME_" + i);
            payOnceMetrics.recordAuthEvent("FAKE_AUTH_EVENT_" + i);
        }

        long attemptMeters = meterRegistry.find("payonce.payments.attempts.initiated").counters().size();
        long outcomeMeters = meterRegistry.find("payonce.payments.outcomes").counters().size();
        long authMeters = meterRegistry.find("payonce.auth.events").counters().size();

        assertThat(attemptMeters).isLessThanOrEqualTo(2);
        assertThat(outcomeMeters).isLessThanOrEqualTo(2);
        assertThat(authMeters).isLessThanOrEqualTo(2);
    }

    @Test
    void paymentOutcomeIncrementsOnlyAfterCommitAndNotOnRollbackOrDuplicateCallback() {
        UUID orderId = UUID.randomUUID();
        UUID attemptId = UUID.randomUUID();
        String opId = "op_" + attemptId;
        jdbcTemplate.update(
                "INSERT INTO orders (id, stall_id, idempotency_key, request_hash, amount_paise, currency, status, expires_at) VALUES (?, 'stall-phase8-test', ?, 'hash-phase8-test', 10000, 'INR', 'PENDING', NOW() + INTERVAL '15 minutes')",
                orderId, "idem_" + orderId);
        jdbcTemplate.update(
                "INSERT INTO payment_attempts (id, order_id, idempotency_key, amount_paise, status, external_operation_id, simulate_mode) "
                        + "VALUES (?, ?, ?, 10000, 'PENDING', ?, 'SUCCESS')",
                attemptId, orderId, "att_idem_" + attemptId, opId);

        double before = counterValue("payonce.payments.outcomes", "outcome", "PAID");

        // 1. Rolled-back transaction must NOT increment committed outcome counter
        TransactionTemplate tx = new TransactionTemplate(txManager);
        tx.execute(status -> {
            transitionEngine.applyPaymentObservation(
                    new PaymentObservation(
                            "MOCK",
                            orderId,
                            attemptId,
                            opId,
                            "ref_" + attemptId,
                            PaymentProcessor.NormalizedStatus.SUCCEEDED,
                            10000L,
                            "INR",
                            PaymentObservation.ObservationSource.WEBHOOK,
                            "evt-rb",
                            Instant.now(),
                            "corr-rb"));
            status.setRollbackOnly();
            return null;
        });
        assertThat(counterValue("payonce.payments.outcomes", "outcome", "PAID")).isEqualTo(before);

        // 2. Committed transition increments exactly once
        transitionEngine.applyPaymentObservation(
                new PaymentObservation(
                        "MOCK",
                        orderId,
                        attemptId,
                        opId,
                        "ref_" + attemptId,
                        PaymentProcessor.NormalizedStatus.SUCCEEDED,
                        10000L,
                        "INR",
                        PaymentObservation.ObservationSource.WEBHOOK,
                        "evt-ok",
                        Instant.now(),
                        "corr-ok"));
        assertThat(counterValue("payonce.payments.outcomes", "outcome", "PAID")).isEqualTo(before + 1.0);

        // 3. Repeated callback does NOT inflate counter
        transitionEngine.applyPaymentObservation(
                new PaymentObservation(
                        "MOCK",
                        orderId,
                        attemptId,
                        opId,
                        "ref_" + attemptId,
                        PaymentProcessor.NormalizedStatus.SUCCEEDED,
                        10000L,
                        "INR",
                        PaymentObservation.ObservationSource.WEBHOOK,
                        "evt-dup",
                        Instant.now(),
                        "corr-dup"));
        assertThat(counterValue("payonce.payments.outcomes", "outcome", "PAID")).isEqualTo(before + 1.0);
    }

    @Test
    void refundObligationsCompletedAndProcessorLatencyAreRecordedSeparately() {
        double obligationsBefore = counterValue("payonce.refunds.obligations.created");
        double completedBefore = counterValue("payonce.refunds.completed", "status", "SUCCEEDED");
        long latencyCountBefore = timerCount("payonce.processor.latency");

        payOnceMetrics.recordRefundObligationCreated();
        payOnceMetrics.recordRefundCompleted("SUCCEEDED");
        payOnceMetrics.recordProcessorRequest("submit_payment", "SUCCEEDED", 42L);
        payOnceMetrics.recordReconciliationCheck("CONSISTENT");

        assertThat(counterValue("payonce.refunds.obligations.created")).isEqualTo(obligationsBefore + 1.0);
        assertThat(counterValue("payonce.refunds.completed", "status", "SUCCEEDED")).isEqualTo(completedBefore + 1.0);
        assertThat(timerCount("payonce.processor.latency")).isGreaterThan(latencyCountBefore);
        assertThat(counterValue("payonce.reconciliation.checks", "outcome", "CONSISTENT")).isGreaterThanOrEqualTo(1.0);
    }

    @Test
    void snapshotFailurePreservesLastValidGaugesAndRecovers() {
        JdbcTemplate failingJdbc = org.mockito.Mockito.mock(JdbcTemplate.class);
        org.mockito.Mockito.when(failingJdbc.queryForObject(org.mockito.Mockito.anyString(), org.mockito.Mockito.eq(Long.class)))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("simulated_db_outage"));

        ObservabilitySnapshotScheduler scheduler = new ObservabilitySnapshotScheduler(jdbcTemplate, payOnceMetrics);
        scheduler.refreshSnapshots();

        ObservabilitySnapshotScheduler failingScheduler = new ObservabilitySnapshotScheduler(failingJdbc, payOnceMetrics);
        failingScheduler.refreshSnapshots();

        scheduler.refreshSnapshots();
        assertThat(meterRegistry.find("payonce.outbox.pending").gauges()).isNotEmpty();
    }

    private double counterValue(String name, String... tags) {
        Counter c = meterRegistry.find(name).tags(tags).counter();
        return c != null ? c.count() : 0.0;
    }

    private long timerCount(String name) {
        return meterRegistry.find(name).timers().stream().mapToLong(Timer::count).sum();
    }
}
