package com.payonce.processor;

import java.util.Set;
import java.util.UUID;

public interface PaymentProcessor {
    enum NormalizedStatus { SUCCEEDED, FAILED, PENDING, UNKNOWN, TEMPORARY_UNAVAILABLE }
    enum Capability { IDEMPOTENT_SUBMIT, IDEMPOTENT_REFUND, FORCE_SYNC_RETRIEVE, REFUND }

    record ProcessorResponse(
            NormalizedStatus status,
            String provider,
            String operationId,
            String processorRef,
            long amountPaise,
            String currency,
            String rawDetail,
            String refundId,
            String paymentId
    ) {
        public ProcessorResponse(NormalizedStatus status, String provider, String operationId, String processorRef, long amountPaise, String currency, String rawDetail) {
            this(status, provider, operationId, processorRef, amountPaise, currency, rawDetail, null, null);
        }
    }

    ProcessorResponse submitPayment(UUID paymentId, UUID orderId, long amountPaise, String externalOperationId, String simulateMode);

    ProcessorResponse retrievePaymentStatus(UUID paymentId);

    ProcessorResponse submitRefund(UUID refundId, UUID paymentId, long amountPaise, String simulateMode);
    default ProcessorResponse submitRefund(UUID refundId, UUID paymentId, long amountPaise, String refundOperationId, String simulateMode) {
        return submitRefund(refundId, paymentId, amountPaise, simulateMode);
    }

    record LedgerPage(java.util.List<ProcessorResponse> items, String nextCursor, boolean hasMore) {}

    default LedgerPage discoverPayments(String cursor, int limit) {
        return new LedgerPage(java.util.List.of(), null, false);
    }

    default LedgerPage discoverRefunds(String cursor, int limit) {
        return new LedgerPage(java.util.List.of(), null, false);
    }

    ProcessorResponse retrieveRefundStatus(UUID refundId);

    Set<Capability> capabilities();
}
