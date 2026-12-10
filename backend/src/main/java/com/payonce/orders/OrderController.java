package com.payonce.orders;

import java.util.Map;
import java.util.HashMap;
import java.time.Instant;
import com.payonce.attempts.PaymentAttemptRepository;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/orders")
public class OrderController {

    private final OrderService orderService;

    private final PaymentAttemptRepository attempts;

    public OrderController(OrderService orderService, PaymentAttemptRepository attempts) {
        this.orderService = orderService;
        this.attempts = attempts;
    }

    public record CreateOrderRequest(String stallId, long amountPaise) {}

    @PostMapping
    public ResponseEntity<Map<String, Object>> createOrder(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody CreateOrderRequest req) {
        var res = orderService.createOrGetOrder(req.stallId(), req.amountPaise(), idempotencyKey);
        OrderEntity o = res.order();
        return ResponseEntity.status(res.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(view(o));
    }

    @GetMapping("/{orderId}")
    public Map<String, Object> getOrder(@PathVariable UUID orderId) {
        OrderEntity o = orderService.getOrder(orderId);
        return view(o);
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
