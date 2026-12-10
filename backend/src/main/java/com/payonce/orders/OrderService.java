package com.payonce.orders;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class OrderService {

    private final OrderRepository orderRepository;
    private final org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    public OrderService(OrderRepository orderRepository, org.springframework.jdbc.core.JdbcTemplate jdbcTemplate) {
        this.orderRepository = orderRepository;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional
    public OrderResult createOrGetOrder(String stallId, long amountPaise, String idempotencyKey) {
        if (amountPaise < 2000 || amountPaise > 200000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "amountPaise must be between 2000 and 200000");
        }
        String reqHash = sha256(stallId + ":" + amountPaise + ":INR");
        var existing = orderRepository.findByStallIdAndIdempotencyKey(stallId, idempotencyKey);
        if (existing.isPresent()) {
            OrderEntity order = existing.get();
            if (!order.getRequestHash().equals(reqHash)) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Idempotency-Key reused with different payload");
            }
            return new OrderResult(order, false);
        }

        Instant now = Instant.now();
        UUID newId = UUID.randomUUID();
        Instant expiresAt = now.plus(15, ChronoUnit.MINUTES);
        int inserted = jdbcTemplate.update("""
                INSERT INTO orders (id, stall_id, amount_paise, currency, status, idempotency_key, request_hash, expires_at, version, created_at, updated_at)
                VALUES (?, ?, ?, 'INR', 'CREATED', ?, ?, ?, 0, ?, ?)
                ON CONFLICT (stall_id, idempotency_key) DO NOTHING
                """, newId, stallId, amountPaise, idempotencyKey, reqHash, java.sql.Timestamp.from(expiresAt), java.sql.Timestamp.from(now), java.sql.Timestamp.from(now));

        OrderEntity order = orderRepository.findByStallIdAndIdempotencyKey(stallId, idempotencyKey)
                .orElseThrow();
        if (inserted == 0 && !order.getRequestHash().equals(reqHash)) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Idempotency-Key reused with different payload");
        }
        return new OrderResult(order, inserted > 0);
    }

    public OrderEntity getOrder(UUID orderId) {
        return orderRepository.findById(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));
    }

    private static String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public record OrderResult(OrderEntity order, boolean created) {}
}
