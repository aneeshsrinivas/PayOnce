package com.payonce.orders;

import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/orders")
public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    public record CreateOrderRequest(String stallId, long amountPaise) {}

    @PostMapping
    public ResponseEntity<Map<String, Object>> createOrder(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody CreateOrderRequest req) {
        var res = orderService.createOrGetOrder(req.stallId(), req.amountPaise(), idempotencyKey);
        OrderEntity o = res.order();
        return ResponseEntity.status(res.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(Map.of(
                        "orderId", o.getId(),
                        "stallId", o.getStallId(),
                        "amountPaise", o.getAmountPaise(),
                        "currency", o.getCurrency(),
                        "status", o.getStatus(),
                        "expiresAt", o.getExpiresAt().toString()
                ));
    }

    @GetMapping("/{orderId}")
    public Map<String, Object> getOrder(@PathVariable UUID orderId) {
        OrderEntity o = orderService.getOrder(orderId);
        return Map.of(
                "orderId", o.getId(),
                "stallId", o.getStallId(),
                "amountPaise", o.getAmountPaise(),
                "currency", o.getCurrency(),
                "status", o.getStatus(),
                "expiresAt", o.getExpiresAt().toString()
        );
    }
}
