package com.payonce.attempts;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PaymentAttemptRepository extends JpaRepository<PaymentAttemptEntity, UUID> {
    Optional<PaymentAttemptEntity> findTopByOrderIdOrderByCreatedAtDesc(UUID orderId);
    Optional<PaymentAttemptEntity> findByOrderIdAndIdempotencyKey(UUID orderId, String idempotencyKey);
}
