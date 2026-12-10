package com.payonce.webhooks;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.payonce.attempts.PaymentAttemptRepository;
import com.payonce.processor.PaymentProcessor;
import com.payonce.transitions.PaymentObservation;
import com.payonce.transitions.TransitionEngine;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/v1/webhooks")
public class WebhookController {

    private final String webhookSecret;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final PaymentAttemptRepository attemptRepository;
    private final TransitionEngine transitionEngine;

    public WebhookController(
            @Value("${WEBHOOK_SECRET:dev_sandbox_webhook_secret_change_me}") String webhookSecret,
            ObjectMapper objectMapper,
            JdbcTemplate jdbcTemplate,
            PaymentAttemptRepository attemptRepository,
            TransitionEngine transitionEngine) {
        this.webhookSecret = webhookSecret;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.attemptRepository = attemptRepository;
        this.transitionEngine = transitionEngine;
    }

    @PostMapping("/processor")
    public ResponseEntity<Map<String, Object>> handleWebhook(
            @RequestHeader("X-Webhook-Signature") String signature,
            @RequestHeader("X-Webhook-Timestamp") String timestampHeader,
            @RequestBody String rawBody) {
        long ts;
        try {
            ts = Long.parseLong(timestampHeader);
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid timestamp");
        }
        if (Math.abs(Instant.now().getEpochSecond() - ts) > 300) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Webhook timestamp outside replay window");
        }
        String expected = hmacSha256(webhookSecret, timestampHeader + "." + rawBody);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), signature.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid webhook signature");
        }

        try {
            JsonNode json = objectMapper.readTree(rawBody);
            String eventId = json.path("eventId").asText();
            UUID paymentId = UUID.fromString(json.path("paymentId").asText());
            String statusRaw = json.path("status").asText();
            String payloadHash = sha256(rawBody);

            try {
                jdbcTemplate.update(
                        "INSERT INTO webhook_events (provider, event_id, payload_hash, result) VALUES ('MOCK', ?, ?, 'PROCESSING')",
                        eventId, payloadHash);
            } catch (DataIntegrityViolationException dup) {
                return ResponseEntity.ok(Map.of("status", "DUPLICATE_IGNORED", "eventId", eventId));
            }

            var attempt = attemptRepository.findById(paymentId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown paymentId"));

            if (!json.has("amountPaise") || !json.has("currency") || json.path("currency").asText("").isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Missing mandatory amountPaise or currency");
            }
            long amountPaise = json.path("amountPaise").asLong();
            String currency = json.path("currency").asText();
            PaymentProcessor.NormalizedStatus normStatus;
            if ("SUCCEEDED".equalsIgnoreCase(statusRaw)) {
                normStatus = PaymentProcessor.NormalizedStatus.SUCCEEDED;
            } else if ("FAILED".equalsIgnoreCase(statusRaw)) {
                normStatus = PaymentProcessor.NormalizedStatus.FAILED;
            } else if ("PENDING".equalsIgnoreCase(statusRaw)) {
                normStatus = PaymentProcessor.NormalizedStatus.PENDING;
            } else {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported webhook status: " + statusRaw);
            }

            PaymentObservation obs = new PaymentObservation(
                    json.path("provider").asText("MOCK"),
                    attempt.getOrderId(),
                    attempt.getId(),
                    json.path("operationId").asText(null),
                    json.path("processorRef").asText(null),
                    normStatus,
                    amountPaise,
                    currency,
                    PaymentObservation.ObservationSource.WEBHOOK,
                    eventId,
                    Instant.now(),
                    "wh-" + eventId
            );
            var res = transitionEngine.applyPaymentObservation(obs);

            jdbcTemplate.update(
                    "UPDATE webhook_events SET processed_at = NOW(), result = ? WHERE provider = 'MOCK' AND event_id = ?",
                    res.outcome().name(), eventId);

            return ResponseEntity.ok(Map.of("status", res.outcome().name(), "eventId", eventId));
        } catch (ResponseStatusException rse) {
            throw rse;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Malformed webhook payload");
        }
    }

    private static String hmacSha256(String secret, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
