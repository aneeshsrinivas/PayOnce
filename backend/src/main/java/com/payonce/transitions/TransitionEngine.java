package com.payonce.transitions;

import com.payonce.orders.OrderEntity;
import com.payonce.orders.OrderRepository;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class TransitionEngine {

    private static final Map<String, Set<String>> ALLOWED = Map.of(
            "CREATED", Set.of("PENDING", "HELD", "EXPIRED"),
            "PENDING", Set.of("PAID", "FAILED", "HELD", "NEEDS_RECONCILIATION"),
            "HELD", Set.of("PENDING", "FAILED"),
            "FAILED", Set.of("PENDING", "HELD"),
            "NEEDS_RECONCILIATION", Set.of("PAID", "FAILED"),
            "PAID", Set.of("PAID")
    );

    private final OrderRepository orderRepository;

    public TransitionEngine(OrderRepository orderRepository) {
        this.orderRepository = orderRepository;
    }

    @Transactional
    public OrderEntity transition(UUID orderId, String targetStatus) {
        OrderEntity order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));

        String current = order.getStatus();
        if (current.equals(targetStatus)) {
            return order; // Idempotent no-op
        }
        Set<String> next = ALLOWED.getOrDefault(current, Set.of());
        if (!next.contains(targetStatus)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Invalid transition from " + current + " to " + targetStatus);
        }
        order.setStatus(targetStatus);
        order.setUpdatedAt(Instant.now());
        return orderRepository.save(order);
    }
}
