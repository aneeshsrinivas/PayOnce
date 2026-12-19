package com.payonce.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;

@Component
public class PayOnceMetrics {
    private static final Set<String> SIM_MODES = Set.of("SUCCESS", "FAILURE", "PENDING", "DROP", "UNAVAILABLE", "SETTLE_SUCCESS", "SETTLE_FAILURE");
    private static final Set<String> OUTCOMES = Set.of("PAID", "SUCCEEDED", "FAILED", "PENDING", "UNCERTAIN", "RECOVERED", "DUPLICATE_DETECTED", "REJECTED", "CONSISTENT", "EVIDENCE_INCOMPLETE", "IDENTITY_CONFLICT");
    private static final Set<String> OPS = Set.of("submit_payment", "retrieve_payment", "submit_refund", "retrieve_refund", "discover_payments", "discover_refunds");
    private static final Set<String> POLICIES = Set.of("login", "register", "refresh", "checkout", "merchant", "admin");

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
                .tag("simulate_mode", allow(mode, SIM_MODES))
                .register(registry)
                .increment();
    }

    public void recordPaymentOutcome(String outcome) {
        Counter.builder("payonce.payments.outcomes")
                .tag("outcome", allow(outcome, OUTCOMES))
                .register(registry)
                .increment();
    }

    public void recordProcessorRequest(String operation, String outcome, long durationMs) {
        Counter.builder("payonce.processor.requests")
                .tag("operation", allow(operation, OPS))
                .tag("outcome", allow(outcome, OUTCOMES))
                .register(registry)
                .increment();
        Timer.builder("payonce.processor.latency")
                .tag("operation", allow(operation, OPS))
                .register(registry)
                .record(java.time.Duration.ofMillis(Math.max(0, durationMs)));
    }

    public void recordRefundObligationCreated() {
        Counter.builder("payonce.refunds.obligations.created").register(registry).increment();
    }

    public void recordRefundCompleted(String status) {
        Counter.builder("payonce.refunds.completed")
                .tag("status", allow(status, OUTCOMES))
                .register(registry)
                .increment();
    }

    public void recordReconciliationCheck(String outcome) {
        Counter.builder("payonce.reconciliation.checks")
                .tag("outcome", allow(outcome, OUTCOMES))
                .register(registry)
                .increment();
    }

    public void recordRateLimitRejected(String policy) {
        Counter.builder("payonce.security.rate_limit.rejected")
                .tag("policy", allow(policy, POLICIES))
                .register(registry)
                .increment();
    }

    public void recordAuthEvent(String outcome) {
        Counter.builder("payonce.security.auth")
                .tag("outcome", (outcome != null && outcome.length() <= 32) ? outcome : "OTHER")
                .register(registry)
                .increment();
    }

    public void setPendingOutboxCount(long count) {
        pendingOutboxGauge.set(count);
    }

    public void setOpenFindingsCount(long count) {
        openFindingsGauge.set(count);
    }

    public void recordRiskAssessment(String status, String riskBand, String mode, long durationMs) {
        String safeStatus = Set.of("COMPLETED", "UNAVAILABLE").contains(status) ? status : "OTHER";
        String safeBand = Set.of("LOW", "MEDIUM", "HIGH", "UNAVAILABLE").contains(riskBand) ? riskBand : "OTHER";
        String safeMode = Set.of("ML_WITH_RULES", "RULE_ONLY", "ADVISORY_UNAVAILABLE").contains(mode) ? mode : "OTHER";
        Counter.builder("payonce.risk.assessments")
                .tag("status", safeStatus)
                .tag("risk_band", safeBand)
                .tag("mode", safeMode)
                .register(registry)
                .increment();
        Timer.builder("payonce.risk.inference.latency")
                .tag("status", safeStatus)
                .publishPercentileHistogram()
                .register(registry)
                .record(java.time.Duration.ofMillis(Math.max(0L, durationMs)));
    }

    private String allow(String v, Set<String> allowed) {
        if (v == null || v.isBlank()) return "OTHER";
        String upper = v.trim();
        return allowed.contains(upper) ? upper : "OTHER";
    }
}
