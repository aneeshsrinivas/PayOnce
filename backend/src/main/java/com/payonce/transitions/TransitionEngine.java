package com.payonce.transitions;

import com.payonce.attempts.PaymentAttemptEntity;
import com.payonce.attempts.PaymentAttemptRepository;
import com.payonce.orders.OrderEntity;
import com.payonce.orders.OrderRepository;
import com.payonce.observability.PayOnceMetrics;
import com.payonce.processor.PaymentProcessor;
import com.payonce.refunds.RefundService;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

@Service
public class TransitionEngine {

    public enum ObservationOutcome {
        APPLIED, IDEMPOTENT_NOOP, DUPLICATE_COLLECTION_DETECTED, STALE_IGNORED, REJECTED_EVIDENCE
    }

    public record ObservationResult(ObservationOutcome outcome, String orderStatus, String attemptStatus, String detail) {}

    private static final Map<String, Set<String>> ALLOWED = Map.of(
            "CREATED", Set.of("PENDING", "HELD", "EXPIRED"),
            "PENDING", Set.of("PAID", "FAILED", "HELD", "NEEDS_RECONCILIATION"),
            "HELD", Set.of("PENDING", "FAILED"),
            "FAILED", Set.of("PENDING", "HELD"),
            "NEEDS_RECONCILIATION", Set.of("PAID", "FAILED"),
            "PAID", Set.of("PAID")
    );

    private final OrderRepository orderRepository;
    private final PaymentAttemptRepository attemptRepository;
    private final RefundService refundService;
    private final JdbcTemplate jdbcTemplate;
    private final PayOnceMetrics metrics;

    public TransitionEngine(
            OrderRepository orderRepository,
            PaymentAttemptRepository attemptRepository,
            RefundService refundService,
            JdbcTemplate jdbcTemplate) {
        this(orderRepository, attemptRepository, refundService, jdbcTemplate, null);
    }

    @Autowired
    public TransitionEngine(
            OrderRepository orderRepository,
            PaymentAttemptRepository attemptRepository,
            RefundService refundService,
            JdbcTemplate jdbcTemplate,
            ObjectProvider<PayOnceMetrics> metricsProvider) {
        this.orderRepository = orderRepository;
        this.attemptRepository = attemptRepository;
        this.refundService = refundService;
        this.jdbcTemplate = jdbcTemplate;
        this.metrics = metricsProvider != null ? metricsProvider.getIfAvailable() : null;
    }

    @Transactional
    public OrderEntity transition(UUID orderId, String targetStatus) {
        OrderEntity order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));

        String current = order.getStatus();
        if (current.equals(targetStatus)) {
            return order;
        }
        Set<String> next = ALLOWED.getOrDefault(current, Set.of());
        if (!next.contains(targetStatus)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Invalid transition from " + current + " to " + targetStatus);
        }
        order.setStatus(targetStatus);
        order.setUpdatedAt(Instant.now());
        OrderEntity saved = orderRepository.save(order);
        recordTransition(orderId, null, current, targetStatus, "SYSTEM_TRANSITION", "TransitionEngine", null, null);
        return saved;
    }

    @Transactional
    public ObservationResult applyPaymentObservation(PaymentObservation obs) {
        OrderEntity order = orderRepository.findByIdForUpdate(obs.orderId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));

        PaymentAttemptEntity attempt = attemptRepository.findById(obs.paymentAttemptId())
                .orElse(null);
        if (attempt == null || !attempt.getOrderId().equals(order.getId())) {
            return new ObservationResult(ObservationOutcome.REJECTED_EVIDENCE, order.getStatus(), null, "Attempt not found or order mismatch");
        }
        // Transport uncertainty: may lack external financial evidence; preserve unresolved state without regressing terminal attempts
        if (obs.status() == PaymentProcessor.NormalizedStatus.UNKNOWN
                || obs.status() == PaymentProcessor.NormalizedStatus.TEMPORARY_UNAVAILABLE) {
            if ("INITIATED".equals(attempt.getStatus()) || "SUBMITTING".equals(attempt.getStatus())) {
                attempt.setStatus("PENDING");
                attempt.setUpdatedAt(Instant.now());
                attemptRepository.save(attempt);
            }
            return new ObservationResult(ObservationOutcome.IDEMPOTENT_NOOP, order.getStatus(), attempt.getStatus(), "Transport uncertainty preserved");
        }
        if (obs.provider() == null || obs.provider().isBlank() || !"MOCK".equalsIgnoreCase(obs.provider())) {
            return new ObservationResult(ObservationOutcome.REJECTED_EVIDENCE, order.getStatus(), attempt.getStatus(), "Unsupported or missing provider");
        }
        if (obs.amountPaise() != order.getAmountPaise() || !"INR".equalsIgnoreCase(obs.currency())) {
            return new ObservationResult(ObservationOutcome.REJECTED_EVIDENCE, order.getStatus(), attempt.getStatus(), "Amount or currency mismatch");
        }
        if (obs.externalOperationId() == null || obs.externalOperationId().isBlank()
                || attempt.getExternalOperationId() == null
                || !obs.externalOperationId().equals(attempt.getExternalOperationId())) {
            return new ObservationResult(ObservationOutcome.REJECTED_EVIDENCE, order.getStatus(), attempt.getStatus(), "External operation ID missing or mismatch");
        }
        if (obs.status() == PaymentProcessor.NormalizedStatus.PENDING) {
            if (attempt.getProcessorRef() != null && obs.processorRef() != null
                    && !attempt.getProcessorRef().equals(obs.processorRef())) {
                return new ObservationResult(ObservationOutcome.REJECTED_EVIDENCE, order.getStatus(), attempt.getStatus(), "Inconsistent processor reference on PENDING");
            }
            if ("SUCCEEDED".equals(attempt.getStatus()) || "FAILED".equals(attempt.getStatus())) {
                return new ObservationResult(ObservationOutcome.STALE_IGNORED, order.getStatus(), attempt.getStatus(), "Stale PENDING ignored for terminal attempt");
            }
            if ("INITIATED".equals(attempt.getStatus()) || "SUBMITTING".equals(attempt.getStatus())) {
                attempt.setStatus("PENDING");
                attempt.setUpdatedAt(Instant.now());
                attemptRepository.save(attempt);
            }
            return new ObservationResult(ObservationOutcome.IDEMPOTENT_NOOP, order.getStatus(), attempt.getStatus(), "Authoritative PENDING preserved");
        }
        if (obs.status() == PaymentProcessor.NormalizedStatus.SUCCEEDED
                && (obs.processorRef() == null || obs.processorRef().isBlank())) {
            return new ObservationResult(ObservationOutcome.REJECTED_EVIDENCE, order.getStatus(), attempt.getStatus(), "Missing processor reference on SUCCEEDED");
        }
        if (attempt.getProcessorRef() != null && obs.processorRef() != null
                && !attempt.getProcessorRef().equals(obs.processorRef())) {
            return new ObservationResult(ObservationOutcome.REJECTED_EVIDENCE, order.getStatus(), attempt.getStatus(), "Inconsistent processor reference");
        }

        Instant now = Instant.now();
        String prevOrderStatus = order.getStatus();

        if (obs.status() == PaymentProcessor.NormalizedStatus.SUCCEEDED) {
            if ("PAID".equals(prevOrderStatus)) {
                if (attempt.getId().equals(order.getAcceptedAttemptId())) {
                    return new ObservationResult(ObservationOutcome.IDEMPOTENT_NOOP, "PAID", attempt.getStatus(), "Repeated success for same payment");
                }
                if ("SUCCEEDED".equals(attempt.getStatus())) {
                    refundService.createCorrectiveRefundIfAbsent(order.getId(), attempt.getId(), obs.amountPaise());
                    return new ObservationResult(ObservationOutcome.IDEMPOTENT_NOOP, "PAID", "SUCCEEDED", "Repeated observation of duplicate collection");
                }
                // Distinct additional successful payment on an already PAID order -> durable corrective refund handoff
                attempt.setStatus("SUCCEEDED");
                attempt.setProcessorRef(obs.processorRef());
                attempt.setUpdatedAt(now);
                attemptRepository.saveAndFlush(attempt);
                UUID refundId = refundService.createCorrectiveRefundIfAbsent(order.getId(), attempt.getId(), obs.amountPaise());
                recordTransition(order.getId(), attempt.getId(), "PAID", "PAID", "DUPLICATE_SUCCESS_DETECTED",
                        obs.source().name(), obs.source().name(), attempt.getId().toString());
                return new ObservationResult(ObservationOutcome.DUPLICATE_COLLECTION_DETECTED, "PAID", "SUCCEEDED", "Refund queued: " + refundId);
            }

            attempt.setStatus("SUCCEEDED");
            attempt.setProcessorRef(obs.processorRef());
            attempt.setUpdatedAt(now);
            attemptRepository.save(attempt);

            order.setStatus("PAID");
            order.setAcceptedAttemptId(attempt.getId());
            order.setUpdatedAt(now);
            orderRepository.save(order);

            recordTransition(order.getId(), attempt.getId(), prevOrderStatus, "PAID", "PROCESSOR_SUCCEEDED",
                    obs.source().name(), obs.source().name(), obs.correlationId());
            recordOutcomeAfterCommit("PAID");
            return new ObservationResult(ObservationOutcome.APPLIED, "PAID", "SUCCEEDED", "Order marked PAID");
        }

        if (obs.status() == PaymentProcessor.NormalizedStatus.FAILED) {
            if ("PAID".equals(prevOrderStatus) || "SUCCEEDED".equals(attempt.getStatus())) {
                return new ObservationResult(ObservationOutcome.STALE_IGNORED, prevOrderStatus, attempt.getStatus(), "Stale failure ignored for PAID order");
            }
            if ("FAILED".equals(attempt.getStatus()) && "FAILED".equals(prevOrderStatus)) {
                return new ObservationResult(ObservationOutcome.IDEMPOTENT_NOOP, "FAILED", "FAILED", "Already FAILED");
            }
            attempt.setStatus("FAILED");
            attempt.setUpdatedAt(now);
            attemptRepository.save(attempt);

            Integer otherUnresolved = jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM payment_attempts
                    WHERE order_id = ? AND id <> ? AND status IN ('INITIATED', 'SUBMITTING', 'PENDING', 'UNKNOWN')
                    """, Integer.class, order.getId(), attempt.getId());
            if ((otherUnresolved == null || otherUnresolved == 0)
                    && ("PENDING".equals(prevOrderStatus) || "NEEDS_RECONCILIATION".equals(prevOrderStatus))) {
                order.setStatus("FAILED");
                order.setUpdatedAt(now);
                orderRepository.save(order);
                recordTransition(order.getId(), attempt.getId(), prevOrderStatus, "FAILED", "PROCESSOR_FAILED",
                        obs.source().name(), obs.source().name(), obs.correlationId());
                recordOutcomeAfterCommit("FAILED");
            }
            return new ObservationResult(ObservationOutcome.APPLIED, order.getStatus(), "FAILED", "Attempt marked FAILED");
        }

        // PENDING / UNKNOWN / TEMPORARY_UNAVAILABLE -> preserve unresolved outcome
        if ("INITIATED".equals(attempt.getStatus()) || "SUBMITTING".equals(attempt.getStatus())) {
            attempt.setStatus("PENDING");
            attempt.setUpdatedAt(now);
            attemptRepository.save(attempt);
        }
        return new ObservationResult(ObservationOutcome.IDEMPOTENT_NOOP, order.getStatus(), attempt.getStatus(), "Unresolved outcome preserved");
    }

    private void recordTransition(
            UUID orderId, UUID attemptId, String fromState, String toState,
            String trigger, String actor, String source, String correlationId) {
        jdbcTemplate.update("""
                INSERT INTO transition_logs (order_id, attempt_id, from_state, to_state, trigger_event, actor, observation_source, correlation_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, orderId, attemptId, fromState, toState, trigger, actor, source, correlationId);
    }

    private void recordOutcomeAfterCommit(String outcome) {
        if (metrics == null) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    try {
                        metrics.recordPaymentOutcome(outcome);
                    } catch (Exception ignored) {
                        // Telemetry failure must never alter financial outcomes
                    }
                }
            });
        } else {
            try {
                metrics.recordPaymentOutcome(outcome);
            } catch (Exception ignored) {
                // Telemetry failure must never alter financial outcomes
            }
        }
    }
}
