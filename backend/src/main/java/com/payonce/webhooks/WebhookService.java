package com.payonce.webhooks;

import com.fasterxml.jackson.databind.JsonNode;
import com.payonce.attempts.PaymentAttemptRepository;
import com.payonce.processor.PaymentProcessor;
import com.payonce.transitions.PaymentObservation;
import com.payonce.transitions.TransitionEngine;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class WebhookService {

    private final JdbcTemplate jdbcTemplate;
    private final PaymentAttemptRepository attemptRepository;
    private final TransitionEngine transitionEngine;

    public WebhookService(
            JdbcTemplate jdbcTemplate,
            PaymentAttemptRepository attemptRepository,
            TransitionEngine transitionEngine) {
        this.jdbcTemplate = jdbcTemplate;
        this.attemptRepository = attemptRepository;
        this.transitionEngine = transitionEngine;
    }

    @Transactional
    public Map<String, Object> processVerifiedWebhook(JsonNode json, String payloadHash) {
        String eventId = json.path("eventId").asText("");
        if (eventId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Missing eventId");
        }
        String provider = json.path("provider").asText("");
        if (provider.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Missing provider");
        }
        UUID paymentId;
        try {
            paymentId = UUID.fromString(json.path("paymentId").asText(""));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid paymentId");
        }
        String statusRaw = json.path("status").asText();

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

        int inserted = jdbcTemplate.update("""
                INSERT INTO webhook_events (provider, event_id, payload_hash, result)
                VALUES (?, ?, ?, 'PROCESSING')
                ON CONFLICT (provider, event_id) DO NOTHING
                """, provider, eventId, payloadHash);

        if (inserted == 0) {
            Map<String, Object> existing = jdbcTemplate.queryForMap(
                    "SELECT payload_hash, result FROM webhook_events WHERE provider = ? AND event_id = ?",
                    provider, eventId);
            if (!payloadHash.equals(existing.get("payload_hash"))) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Conflicting payload for eventId: " + eventId);
            }
            if (!"PROCESSING".equals(existing.get("result"))) {
                return Map.of("status", "DUPLICATE_IGNORED", "eventId", eventId);
            }
        }

        var attempt = attemptRepository.findById(paymentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown paymentId"));

        PaymentObservation obs = new PaymentObservation(
                provider,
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
                "UPDATE webhook_events SET processed_at = NOW(), result = ? WHERE provider = ? AND event_id = ?",
                res.outcome().name(), provider, eventId);

        return Map.of("status", res.outcome().name(), "eventId", eventId);
    }
}
