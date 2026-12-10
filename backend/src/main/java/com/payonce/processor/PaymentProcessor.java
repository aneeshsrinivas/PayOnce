package com.payonce.processor;

import java.util.Set;
import java.util.UUID;

public interface PaymentProcessor {
    enum NormalizedStatus { SUCCEEDED, FAILED, PENDING, UNKNOWN, TEMPORARY_UNAVAILABLE }
    enum Capability { IDEMPOTENT_SUBMIT, FORCE_SYNC_RETRIEVE, REFUND }

    record ProcessorResponse(
            NormalizedStatus status,
            String provider,
            String operationId,
            String processorRef,
            long amountPaise,
            String currency,
            String rawDetail
    ) {}

    ProcessorResponse submitPayment(UUID paymentId, UUID orderId, long amountPaise, String externalOperationId, String simulateMode);

    ProcessorResponse retrievePaymentStatus(UUID paymentId);

    ProcessorResponse submitRefund(UUID refundId, UUID paymentId, long amountPaise, String simulateMode);

    ProcessorResponse retrieveRefundStatus(UUID refundId);

    Set<Capability> capabilities();
}
