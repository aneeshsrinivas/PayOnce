package com.payonce.attempts;

import com.payonce.observability.PayOnceMetrics;
import com.payonce.security.CheckoutTokenService;
import com.payonce.security.MerchantContext;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/v1/orders/{orderId}/attempts")
public class PaymentAttemptController {

    private final PaymentAttemptService attemptService;
    private final JdbcTemplate jdbc;
    private final MerchantContext merchantContext;
    private final CheckoutTokenService checkoutTokenService;
    private final PayOnceMetrics metrics;
    private final com.payonce.risk.RiskAssessmentService riskAssessmentService;

    public PaymentAttemptController(
            PaymentAttemptService attemptService,
            JdbcTemplate jdbc,
            MerchantContext merchantContext,
            CheckoutTokenService checkoutTokenService,
            PayOnceMetrics metrics,
            org.springframework.beans.factory.ObjectProvider<com.payonce.risk.RiskAssessmentService> riskProvider) {
        this.attemptService = attemptService;
        this.jdbc = jdbc;
        this.merchantContext = merchantContext;
        this.checkoutTokenService = checkoutTokenService;
        this.metrics = metrics;
        this.riskAssessmentService = riskProvider != null ? riskProvider.getIfAvailable() : null;
    }

    public record CreateAttemptRequest(String payerHash, String simulateMode) {}

    @PostMapping
    public ResponseEntity<Map<String, Object>> createAttempt(
            @PathVariable UUID orderId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestHeader(value = "X-Checkout-Token", required = false) String checkoutToken,
            Authentication auth,
            @RequestBody(required = false) CreateAttemptRequest req) {
        if (auth != null && auth.isAuthenticated() && !(auth instanceof AnonymousAuthenticationToken)) {
            UUID merchantId = merchantContext.requireMerchantId(auth);
            var owners = jdbc.queryForList("SELECT merchant_id FROM orders WHERE id = ?", orderId);
            if (owners.isEmpty() || !merchantId.equals(owners.getFirst().get("merchant_id"))) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found");
            }
        } else {
            if (checkoutToken == null || checkoutToken.isBlank()) {
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Checkout token required");
            }
            if (!checkoutTokenService.isValidForOrder(orderId, checkoutToken)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Invalid or expired checkout token");
            }
        }

        String payerHash = req != null ? req.payerHash() : null;
        String simMode = req != null ? req.simulateMode() : null;
        var res = attemptService.initiateAttempt(orderId, idempotencyKey, payerHash, simMode);
        if (res.type() == PaymentAttemptService.OutcomeType.CREATED) {
            metrics.recordAttemptInitiated(simMode != null ? simMode : "SUCCESS");
            if (riskAssessmentService != null) {
                riskAssessmentService.assessAdvisoryForOrder(
                        res.attempt().getOrderId(),
                        res.attempt().getId(),
                        res.attempt().getAmountPaise());
            }
        }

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
