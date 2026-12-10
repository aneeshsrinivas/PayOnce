package com.payonce.transitions;

import com.payonce.processor.PaymentProcessor;
import java.time.Instant;
import java.util.UUID;

public record PaymentObservation(
        String provider,
        UUID orderId,
        UUID paymentAttemptId,
        String externalOperationId,
        String processorRef,
        PaymentProcessor.NormalizedStatus status,
        long amountPaise,
        String currency,
        ObservationSource source,
        String eventId,
        Instant observedAt,
        String correlationId
) {
    public enum ObservationSource {
        PAYMENT_SUBMISSION,
        STATUS_POLLING,
        WEBHOOK,
        RECONCILIATION
    }
}
