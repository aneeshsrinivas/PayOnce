package com.payonce.orders;

import java.util.Map;
import java.util.HashMap;
import java.time.Instant;
import com.payonce.attempts.PaymentAttemptRepository;
import com.payonce.security.CheckoutTokenService;
import com.payonce.security.MerchantContext;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/v1/orders")
public class OrderController {

    private final OrderService orderService;
    private final PaymentAttemptRepository attempts;
    private final JdbcTemplate jdbc;
    private final MerchantContext merchantContext;
    private final CheckoutTokenService checkoutTokenService;

    public OrderController(
            OrderService orderService,
            PaymentAttemptRepository attempts,
            JdbcTemplate jdbc,
            MerchantContext merchantContext,
            CheckoutTokenService checkoutTokenService) {
        this.orderService = orderService;
        this.attempts = attempts;
        this.jdbc = jdbc;
        this.merchantContext = merchantContext;
        this.checkoutTokenService = checkoutTokenService;
    }

    public record CreateOrderRequest(String stallId, long amountPaise) {}

    @PostMapping
    public ResponseEntity<Map<String, Object>> createOrder(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody CreateOrderRequest req,
            Authentication auth) {
        var res = orderService.createOrGetOrder(req.stallId(), req.amountPaise(), idempotencyKey);
        OrderEntity o = res.order();
        if (isAuthenticated(auth)) {
            UUID merchantId = merchantContext.requireMerchantId(auth);
            jdbc.update("UPDATE orders SET merchant_id = ? WHERE id = ?", merchantId, o.getId());
        }
        String checkoutToken = checkoutTokenService.issueTokenForOrder(o.getId(), o.getExpiresAt());
        Map<String, Object> body = view(o);
        body.put("checkoutToken", checkoutToken);
        return ResponseEntity.status(res.created() ? HttpStatus.CREATED : HttpStatus.OK).body(body);
    }

    @GetMapping("/{orderId}")
    public Map<String, Object> getOrder(
            @PathVariable UUID orderId,
            @RequestHeader(value = "X-Checkout-Token", required = false) String checkoutToken,
            Authentication auth) {
        OrderEntity o = orderService.getOrder(orderId);
        authorizeOrderAccess(orderId, checkoutToken, auth);
        return view(o);
    }

    private void authorizeOrderAccess(UUID orderId, String checkoutToken, Authentication auth) {
        if (isAuthenticated(auth)) {
            UUID merchantId = merchantContext.requireMerchantId(auth);
            UUID ownerId = jdbc.queryForObject("SELECT merchant_id FROM orders WHERE id = ?", UUID.class, orderId);
            if (!merchantId.equals(ownerId)) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found");
            }
            return;
        }
        if (checkoutToken == null || checkoutToken.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Checkout token required");
        }
        if (!checkoutTokenService.isValidForOrder(orderId, checkoutToken)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Invalid or expired checkout token");
        }
    }

    private boolean isAuthenticated(Authentication auth) {
        return auth != null && auth.isAuthenticated() && !(auth instanceof AnonymousAuthenticationToken);
    }

    private Map<String, Object> view(OrderEntity o) {
        var latest = attempts.findTopByOrderIdOrderByCreatedAtDesc(o.getId());
        boolean valid = Instant.now().isBefore(o.getExpiresAt());
        Map<String, Object> result = new HashMap<>();
        result.put("orderId", o.getId());
        result.put("stallId", o.getStallId());
        result.put("amountPaise", o.getAmountPaise());
        result.put("currency", o.getCurrency());
        result.put("status", o.getStatus());
        result.put("expiresAt", o.getExpiresAt().toString());
        result.put("paymentAllowed", valid && "CREATED".equals(o.getStatus()) && latest.isEmpty());
        result.put("retryAllowed", valid && "FAILED".equals(o.getStatus()) && latest.map(a -> "FAILED".equals(a.getStatus())).orElse(false));
        return result;
    }
}
