package com.payonce.attempts;

import com.payonce.fraud.FraudScreeningService;
import com.payonce.orders.OrderEntity;
import com.payonce.orders.OrderRepository;
import com.payonce.outbox.OutboxTaskEntity;
import com.payonce.outbox.OutboxTaskRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PaymentAttemptService {

    public enum OutcomeType {
        CREATED, REPLAYED, NOT_FOUND, BAD_REQUEST, UNPROCESSABLE_ENTITY, EXPIRED, HELD, CONFLICT
    }

    public record AttemptOutcome(OutcomeType type, PaymentAttemptEntity attempt, String orderStatus, String message) {}

    private static final Set<String> ELIGIBLE_ORDER_STATES = Set.of("CREATED", "FAILED");
    private static final Set<String> ALLOWED_SIMULATE_MODES = Set.of(
            "SUCCESS", "FAILURE", "PENDING", "DROP", "UNAVAILABLE", "SETTLE_SUCCESS", "SETTLE_FAILURE");
    private final OrderRepository orderRepository;
    private final PaymentAttemptRepository attemptRepository;
    private final OutboxTaskRepository outboxRepository;
    private final FraudScreeningService fraudScreeningService;

    public PaymentAttemptService(
            OrderRepository orderRepository,
            PaymentAttemptRepository attemptRepository,
            OutboxTaskRepository outboxRepository,
            FraudScreeningService fraudScreeningService) {
        this.orderRepository = orderRepository;
        this.attemptRepository = attemptRepository;
        this.outboxRepository = outboxRepository;
        this.fraudScreeningService = fraudScreeningService;
    }

    @Transactional
    public AttemptOutcome initiateAttempt(UUID orderId, String idempotencyKey, String payerHash, String simulateMode) {
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 128) {
            return new AttemptOutcome(OutcomeType.BAD_REQUEST, null, null, "Valid Idempotency-Key header (1..128 chars) is required");
        }

        Optional<OrderEntity> optOrder = orderRepository.findByIdForUpdate(orderId);
        if (optOrder.isEmpty()) {
            return new AttemptOutcome(OutcomeType.NOT_FOUND, null, null, "Order not found");
        }
        OrderEntity order = optOrder.get();
        String normMode = simulateMode != null ? simulateMode : "SUCCESS";
        if (!ALLOWED_SIMULATE_MODES.contains(normMode)) {
            return new AttemptOutcome(OutcomeType.BAD_REQUEST, null, order.getStatus(), "Unsupported simulation mode");
        }
        String payer = payerHash != null ? payerHash : "";
        String legacyHash = sha256(orderId + ":" + payer + ":" + normMode);
        String reqHash = sha256("v2:" + orderId + ":" + payer.length() + ":" + payer + ":" + normMode);

        // Idempotent replay check with canonical request fingerprint
        Optional<PaymentAttemptEntity> byKey = attemptRepository.findByOrderIdAndIdempotencyKey(orderId, idempotencyKey);
        if (byKey.isPresent()) {
            PaymentAttemptEntity existing = byKey.get();
            if (existing.getRequestHash() == null || (!existing.getRequestHash().equals(reqHash) && !existing.getRequestHash().equals(legacyHash))) {
                return new AttemptOutcome(OutcomeType.UNPROCESSABLE_ENTITY, null, order.getStatus(),
                        "Idempotency-Key reused with different payload");
            }
            return new AttemptOutcome(OutcomeType.REPLAYED, existing, order.getStatus(), "Existing attempt returned");
        }

        Instant now = Instant.now();

        // Enforce 15-minute checkout expiry for EVERY new initiation and retry (CREATED, FAILED, HELD)
        if (!now.isBefore(order.getExpiresAt())) {
            if ("CREATED".equals(order.getStatus()) || "FAILED".equals(order.getStatus())) {
                order.setStatus("EXPIRED");
                order.setUpdatedAt(now);
                orderRepository.save(order);
            } else if ("PENDING".equals(order.getStatus())) {
                order.setStatus("NEEDS_RECONCILIATION");
                order.setUpdatedAt(now);
                orderRepository.save(order);
            }
            return new AttemptOutcome(OutcomeType.EXPIRED, null, order.getStatus(), "Order checkout expired");
        }

        if (!ELIGIBLE_ORDER_STATES.contains(order.getStatus())) {
            return new AttemptOutcome(OutcomeType.CONFLICT, null, order.getStatus(),
                    "Order cannot accept new attempt in state: " + order.getStatus());
        }

        // Strict retry guard: only allow if no prior attempt OR previous attempt definitively FAILED
        Optional<PaymentAttemptEntity> latest = attemptRepository.findTopByOrderIdOrderByCreatedAtDesc(orderId);
        if (("FAILED".equals(order.getStatus()) && latest.isEmpty()) ||
                (latest.isPresent() && !"FAILED".equals(latest.get().getStatus()))) {
            return new AttemptOutcome(OutcomeType.CONFLICT, latest.orElse(null), order.getStatus(),
                    "Previous attempt is not definitively FAILED");
        }

        // Pre-payment fraud screening (commit HELD durably without throwing inside @Transactional)
        var fraud = fraudScreeningService.screen(order.getStallId(), order.getAmountPaise(), payerHash);
        if (fraud.decision() == FraudScreeningService.Decision.HOLD) {
            order.setStatus("HELD");
            order.setUpdatedAt(now);
            orderRepository.save(order);
            return new AttemptOutcome(OutcomeType.HELD, null, "HELD", "Order held for review: " + fraud.reason());
        }

        UUID attemptId = UUID.randomUUID();
        String opId = "op_" + attemptId;
        PaymentAttemptEntity attempt = new PaymentAttemptEntity();
        attempt.setId(attemptId);
        attempt.setOrderId(orderId);
        attempt.setStatus("INITIATED");
        attempt.setAmountPaise(order.getAmountPaise());
        attempt.setIdempotencyKey(idempotencyKey);
        attempt.setExternalOperationId(opId);
        attempt.setSimulateMode(normMode);
        attempt.setRequestHash(reqHash);
        attempt.setCreatedAt(now);
        attempt.setUpdatedAt(now);
        attemptRepository.save(attempt);

        OutboxTaskEntity task = new OutboxTaskEntity();
        task.setId(UUID.randomUUID());
        task.setAggregateType("PAYMENT_ATTEMPT");
        task.setAggregateId(attemptId);
        task.setTaskType("SUBMIT_PAYMENT");
        task.setPayload("{\"orderId\":\"" + orderId + "\",\"attemptId\":\"" + attemptId + "\"}");
        task.setStatus("PENDING");
        task.setNextRetryAt(now);
        task.setCreatedAt(now);
        task.setUpdatedAt(now);
        outboxRepository.save(task);

        order.setStatus("PENDING");
        order.setUpdatedAt(now);
        orderRepository.save(order);

        return new AttemptOutcome(OutcomeType.CREATED, attempt, "PENDING", "Attempt initiated");
    }

    private static String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
