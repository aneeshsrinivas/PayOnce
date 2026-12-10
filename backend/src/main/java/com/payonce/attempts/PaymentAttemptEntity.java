package com.payonce.attempts;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "payment_attempts")
public class PaymentAttemptEntity {
    @Id
    private UUID id;

    @Column(name = "order_id", nullable = false)
    private UUID orderId;

    @Column(name = "processor_ref", length = 128)
    private String processorRef;

    @Column(nullable = false, length = 32)
    private String status;

    @Column(name = "amount_paise", nullable = false)
    private long amountPaise;

    @Column(name = "idempotency_key", length = 128)
    private String idempotencyKey;

    @Column(name = "external_operation_id", length = 128)
    private String externalOperationId;

    @Column(name = "simulate_mode", length = 32)
    private String simulateMode;

    @Column(name = "request_hash", length = 64)
    private String requestHash;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getOrderId() { return orderId; }
    public void setOrderId(UUID orderId) { this.orderId = orderId; }
    public String getProcessorRef() { return processorRef; }
    public void setProcessorRef(String processorRef) { this.processorRef = processorRef; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public long getAmountPaise() { return amountPaise; }
    public void setAmountPaise(long amountPaise) { this.amountPaise = amountPaise; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public void setIdempotencyKey(String idempotencyKey) { this.idempotencyKey = idempotencyKey; }
    public String getExternalOperationId() { return externalOperationId; }
    public void setExternalOperationId(String externalOperationId) { this.externalOperationId = externalOperationId; }
    public String getSimulateMode() { return simulateMode; }
    public void setSimulateMode(String simulateMode) { this.simulateMode = simulateMode; }
    public String getRequestHash() { return requestHash; }
    public void setRequestHash(String requestHash) { this.requestHash = requestHash; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    private Instant submissionStartedAt;
    public Instant getSubmissionStartedAt() { return submissionStartedAt; }
    private long pollFencingToken;
    public long getPollFencingToken() { return pollFencingToken; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
