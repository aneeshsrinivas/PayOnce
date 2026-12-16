package com.payonce.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;

@Component
public class PayOnceMetrics {
    private final MeterRegistry registry;
    private final AtomicLong pendingOutboxGauge = new AtomicLong(0);
    private final AtomicLong openFindingsGauge = new AtomicLong(0);

    public PayOnceMetrics(MeterRegistry registry) {
        this.registry = registry;
        Gauge.builder("payonce.outbox.pending", pendingOutboxGauge, AtomicLong::get)
                .description("Current pending outbox tasks")
                .register(registry);
        Gauge.builder("payonce.reconciliation.findings.open", openFindingsGauge, AtomicLong::get)
                .description("Current open reconciliation findings")
                .register(registry);
    }

    public void recordAttemptInitiated(String mode) {
        Counter.builder("payonce.payments.attempts.initiated")
                .tag("simulate_mode", safe(mode))
                .register(registry)
                .increment();
    }

    public void recordPaymentOutcome(String outcome) {
        Counter.builder("payonce.payments.outcomes")
                .tag("outcome", safe(outcome))
                .register(registry)
                .increment();
    }

    public void recordProcessorRequest(String operation, String outcome, long durationMs) {
        Counter.builder("payonce.processor.requests")
                .tag("operation", safe(operation))
                .tag("outcome", safe(outcome))
                .register(registry)
                .increment();
        Timer.builder("payonce.processor.latency")
                .tag("operation", safe(operation))
                .register(registry)
                .record(java.time.Duration.ofMillis(Math.max(0, durationMs)));
    }

    public void recordRefundObligationCreated() {
        Counter.builder("payonce.refunds.obligations.created").register(registry).increment();
    }

    public void recordRefundCompleted(String status) {
        Counter.builder("payonce.refunds.completed")
                .tag("status", safe(status))
                .register(registry)
                .increment();
    }

    public void recordReconciliationCheck(String outcome) {
        Counter.builder("payonce.reconciliation.checks")
                .tag("outcome", safe(outcome))
                .register(registry)
                .increment();
    }

    public void recordRateLimitRejected(String policy) {
        Counter.builder("payonce.security.rate_limit.rejected")
                .tag("policy", safe(policy))
                .register(registry)
                .increment();
    }

    public void recordAuthEvent(String outcome) {
        Counter.builder("payonce.security.auth")
                .tag("outcome", safe(outcome))
                .register(registry)
                .increment();
    }

    public void setPendingOutboxCount(long count) {
        pendingOutboxGauge.set(count);
    }

    public void setOpenFindingsCount(long count) {
        openFindingsGauge.set(count);
    }

    private String safe(String v) {
        return (v == null || v.isBlank()) ? "unknown" : v;
    }
}
