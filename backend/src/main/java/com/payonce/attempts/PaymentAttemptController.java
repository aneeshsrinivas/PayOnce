package com.payonce.attempts;

import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/orders/{orderId}/attempts")
public class PaymentAttemptController {

    private final PaymentAttemptService attemptService;

    public PaymentAttemptController(PaymentAttemptService attemptService) {
        this.attemptService = attemptService;
    }

    public record CreateAttemptRequest(String payerHash, String simulateMode) {}

    @PostMapping
    public ResponseEntity<Map<String, Object>> createAttempt(
            @PathVariable UUID orderId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody(required = false) CreateAttemptRequest req) {
        String payerHash = req != null ? req.payerHash() : null;
        String simMode = req != null ? req.simulateMode() : null;
        var res = attemptService.initiateAttempt(orderId, idempotencyKey, payerHash, simMode);

        return switch (res.type()) {
            case CREATED, REPLAYED -> ResponseEntity.status(res.type() == PaymentAttemptService.OutcomeType.CREATED ? HttpStatus.ACCEPTED : HttpStatus.OK)
                    .body(Map.of(
                            "attemptId", res.attempt().getId(),
                            "orderId", res.attempt().getOrderId(),
                            "externalOperationId", res.attempt().getExternalOperationId(),
                            "attemptStatus", res.attempt().getStatus(),
                            "orderStatus", res.orderStatus(),
                            "amountPaise", res.attempt().getAmountPaise()
                    ));
            case BAD_REQUEST -> ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", res.message()));
            case NOT_FOUND -> ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", res.message()));
            case UNPROCESSABLE_ENTITY -> ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY).body(Map.of("error", res.message()));
            case EXPIRED, HELD, CONFLICT -> ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", res.message(), "orderStatus", res.orderStatus()));
        };
    }
}
