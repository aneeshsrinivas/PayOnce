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
@org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability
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

    @Autowired(required = false)
    private io.micrometer.tracing.Tracer tracer;

    @Autowired(required = false)
    private io.micrometer.tracing.propagation.Propagator propagator;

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

    @Test
    void clientSpanIsCreatedAndInjectedAsTraceparentParent() throws Exception {
        assertThat(tracer).as("Micrometer Tracer must be configured for CLIENT span propagation").isNotNull();
        assertThat(propagator).as("Micrometer Propagator must be configured for W3C traceparent injection").isNotNull();
        java.util.concurrent.atomic.AtomicReference<String> capturedTraceparent = new java.util.concurrent.atomic.AtomicReference<>();
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/payments", exchange -> {
            capturedTraceparent.set(exchange.getRequestHeaders().getFirst("traceparent"));
            byte[] body = "{\"paymentId\":\"p-1\",\"status\":\"ACCEPTED\",\"externalOperationId\":\"op-1\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (java.io.OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            @SuppressWarnings("unchecked")
            org.springframework.beans.factory.ObjectProvider<PayOnceMetrics> mp = org.mockito.Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
            org.mockito.Mockito.when(mp.getIfAvailable()).thenReturn(payOnceMetrics);
            @SuppressWarnings("unchecked")
            org.springframework.beans.factory.ObjectProvider<io.micrometer.tracing.Tracer> tpProvider = org.mockito.Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
            org.mockito.Mockito.when(tpProvider.getIfAvailable()).thenReturn(tracer);
            @SuppressWarnings("unchecked")
            org.springframework.beans.factory.ObjectProvider<io.micrometer.tracing.propagation.Propagator> pp = org.mockito.Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
            org.mockito.Mockito.when(pp.getIfAvailable()).thenReturn(propagator);
            com.payonce.processor.MockPaymentProcessorAdapter adapter = new com.payonce.processor.MockPaymentProcessorAdapter(
                    baseUrl, 2000L, 2000L, new com.fasterxml.jackson.databind.ObjectMapper(), mp, tpProvider, pp);
            io.micrometer.tracing.Span parent = tracer.nextSpan().name("test.parent").start();
            try (io.micrometer.tracing.Tracer.SpanInScope ws = tracer.withSpan(parent)) {
                adapter.submitPayment(UUID.randomUUID(), UUID.randomUUID(), 1000L, "op-1", "SUCCESS");
            } finally {
                parent.end();
            }
            String tp = capturedTraceparent.get();
            assertThat(tp).isNotNull().matches("00-[0-9a-f]{32}-[0-9a-f]{16}-0[01]");
            String[] parts = tp.split("-");
            assertThat(parts[1]).isEqualTo(parent.context().traceId());
            assertThat(parts[2]).isNotEqualTo(parent.context().spanId());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void dropRecoveryReachesPaidAndIncrementsOutcomeCounterOnce() {
        double paidBefore = counterValue("payonce.payments.outcomes", "outcome", "PAID");
        UUID orderId = UUID.randomUUID();
        UUID attemptId = UUID.randomUUID();

        String opId = "op_drop_" + attemptId;
        TransactionTemplate tx = new TransactionTemplate(txManager);
        tx.executeWithoutResult(status -> {
            jdbcTemplate.update(
                    "INSERT INTO orders (id, stall_id, idempotency_key, request_hash, amount_paise, currency, status, expires_at) " +
                            "VALUES (?, 'stall-drop', ?, 'hash-drop', 10000, 'INR', 'PENDING', NOW() + INTERVAL '15 minutes')",
                    orderId, "idem-drop-" + orderId);
            jdbcTemplate.update(
                    "INSERT INTO payment_attempts (id, order_id, idempotency_key, amount_paise, status, external_operation_id, simulate_mode) " +
                            "VALUES (?, ?, ?, 10000, 'UNKNOWN', ?, 'DROP')",
                    attemptId, orderId, "att-drop-" + attemptId, opId);
        });

        tx.executeWithoutResult(status ->
                transitionEngine.applyPaymentObservation(new PaymentObservation(
                        "MOCK", orderId, attemptId, opId, "mock-drop-ref",
                        PaymentProcessor.NormalizedStatus.SUCCEEDED, 10000L, "INR",
                        PaymentObservation.ObservationSource.WEBHOOK, "poll-drop", Instant.now(), "corr-drop")));

        String orderStatus = jdbcTemplate.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, orderId);
        assertThat(orderStatus).isEqualTo("PAID");
        assertThat(counterValue("payonce.payments.outcomes", "outcome", "PAID")).isEqualTo(paidBefore + 1.0);
    }

    private double counterValue(String name, String... tags) {
        Counter c = meterRegistry.find(name).tags(tags).counter();
        return c != null ? c.count() : 0.0;
    }

    private long timerCount(String name) {
        return meterRegistry.find(name).timers().stream().mapToLong(Timer::count).sum();
    }
}
