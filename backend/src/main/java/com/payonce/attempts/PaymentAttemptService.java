package com.payonce.attempts;

import com.payonce.fraud.FraudScreeningService;
import com.payonce.orders.OrderEntity;
import com.payonce.orders.OrderRepository;
import com.payonce.outbox.OutboxTaskEntity;
import com.payonce.outbox.OutboxTaskRepository;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class PaymentAttemptService {

    private static final Set<String> UNRESOLVED = Set.of("INITIATED", "SUBMITTING", "PENDING", "UNKNOWN");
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
    public AttemptResult initiateAttempt(UUID orderId, String idempotencyKey, String payerHash, String simulateMode) {
        OrderEntity order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));

        if (idempotencyKey != null) {
            Optional<PaymentAttemptEntity> byKey = attemptRepository.findByOrderIdAndIdempotencyKey(orderId, idempotencyKey);
            if (byKey.isPresent()) {
                return new AttemptResult(byKey.get(), order.getStatus(), false);
            }
        }

        Instant now = Instant.now();
        if (order.getExpiresAt().isBefore(now) && "CREATED".equals(order.getStatus())) {
            order.setStatus("EXPIRED");
            order.setUpdatedAt(now);
            orderRepository.save(order);
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Order checkout expired");
        }

        if (Set.of("PAID", "CANCELLED", "EXPIRED", "HELD", "NEEDS_RECONCILIATION").contains(order.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Order cannot accept new attempt in state: " + order.getStatus());
        }

        Optional<PaymentAttemptEntity> latest = attemptRepository.findTopByOrderIdOrderByCreatedAtDesc(orderId);
        if (latest.isPresent() && UNRESOLVED.contains(latest.get().getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Active unresolved attempt already exists: " + latest.get().getId());
        }

        var fraud = fraudScreeningService.screen(order.getStallId(), order.getAmountPaise(), payerHash);
        if (fraud.decision() == FraudScreeningService.Decision.HOLD) {
            order.setStatus("HELD");
            order.setUpdatedAt(now);
            orderRepository.save(order);
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Order held for review: " + fraud.reason());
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
        attempt.setSimulateMode(simulateMode != null ? simulateMode : "SUCCESS");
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

        return new AttemptResult(attempt, order.getStatus(), true);
    }

    public record AttemptResult(PaymentAttemptEntity attempt, String orderStatus, boolean created) {}
}
