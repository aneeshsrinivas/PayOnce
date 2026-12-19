package com.payonce.processor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.payonce.observability.PayOnceMetrics;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class HyperswitchPaymentProcessorAdapter implements PaymentProcessor {

    private static final Logger log = LoggerFactory.getLogger(HyperswitchPaymentProcessorAdapter.class);
    public static final String PROVIDER_ID = "HYPERSWITCH_SANDBOX";

    private final boolean enabled;
    private final String baseUrl;
    private final String apiKey;
    private final String profileId;
    private final Duration responseTimeout;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final PayOnceMetrics metrics;

    public HyperswitchPaymentProcessorAdapter(
            @Value("${payonce.hyperswitch.enabled:false}") boolean enabled,
            @Value("${payonce.hyperswitch.base-url:https://sandbox.hyperswitch.io}") String baseUrl,
            @Value("${payonce.hyperswitch.api-key:}") String apiKey,
            @Value("${payonce.hyperswitch.profile-id:}") String profileId,
            @Value("${payonce.hyperswitch.connect-timeout-ms:3000}") long connectTimeoutMs,
            @Value("${payonce.hyperswitch.read-timeout-ms:5000}") long readTimeoutMs,
            ObjectMapper objectMapper,
            ObjectProvider<PayOnceMetrics> metricsProvider) {
        this.enabled = enabled;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.apiKey = apiKey;
        this.profileId = profileId;
        this.responseTimeout = Duration.ofMillis(readTimeoutMs);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(connectTimeoutMs))
                .build();
        this.objectMapper = objectMapper;
        this.metrics = metricsProvider != null ? metricsProvider.getIfAvailable() : null;
    }

    public boolean isConfigured() {
        return enabled && apiKey != null && !apiKey.isBlank();
    }

    @Override
    public ProcessorResponse submitPayment(UUID paymentId, UUID orderId, long amountPaise, String externalOperationId, String simulateMode) {
        if (!isConfigured()) {
            return new ProcessorResponse(NormalizedStatus.TEMPORARY_UNAVAILABLE, PROVIDER_ID, externalOperationId, null, amountPaise, "INR", "HYPERSWITCH_NOT_CONFIGURED");
        }
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("amount", amountPaise);
            payload.put("currency", "INR");
            payload.put("confirm", false);
            payload.put("merchant_connector_details", null);
            if (profileId != null && !profileId.isBlank()) {
                payload.put("profile_id", profileId);
            }
            payload.put("metadata", Map.of("payonce_order_id", orderId.toString(), "payonce_payment_id", paymentId.toString()));

            HttpRequest req = baseRequest("/payments", externalOperationId)
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload)))
                    .build();
            return sendAndNormalize("hyperswitch_submit_payment", req, externalOperationId, amountPaise);
        } catch (Exception e) {
            log.warn("Hyperswitch submitPayment failed for paymentId={}: {}", paymentId, e.getClass().getSimpleName());
            return new ProcessorResponse(NormalizedStatus.UNKNOWN, PROVIDER_ID, externalOperationId, null, amountPaise, "INR", e.getClass().getSimpleName());
        }
    }

    @Override
    public ProcessorResponse retrievePaymentStatus(UUID paymentId) {
        if (!isConfigured()) {
            return new ProcessorResponse(NormalizedStatus.TEMPORARY_UNAVAILABLE, PROVIDER_ID, null, null, 0, "INR", "HYPERSWITCH_NOT_CONFIGURED");
        }
        try {
            HttpRequest req = baseRequest("/payments/" + paymentId, null).GET().build();
            return sendAndNormalize("hyperswitch_retrieve_payment", req, null, 0);
        } catch (Exception e) {
            return new ProcessorResponse(NormalizedStatus.UNKNOWN, PROVIDER_ID, null, null, 0, "INR", e.getClass().getSimpleName());
        }
    }

    @Override
    public ProcessorResponse submitRefund(UUID refundId, UUID paymentId, long amountPaise, String simulateMode) {
        if (!isConfigured()) {
            return new ProcessorResponse(NormalizedStatus.TEMPORARY_UNAVAILABLE, PROVIDER_ID, null, null, amountPaise, "INR", "HYPERSWITCH_NOT_CONFIGURED");
        }
        try {
            Map<String, Object> payload = Map.of(
                    "payment_id", paymentId.toString(),
                    "amount", amountPaise,
                    "reason", "PayOnce corrective/sandbox refund"
            );
            HttpRequest req = baseRequest("/refunds", refundId.toString())
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload)))
                    .build();
            return sendAndNormalize("hyperswitch_submit_refund", req, refundId.toString(), amountPaise);
        } catch (Exception e) {
            return new ProcessorResponse(NormalizedStatus.UNKNOWN, PROVIDER_ID, refundId.toString(), null, amountPaise, "INR", e.getClass().getSimpleName());
        }
    }

    @Override
    public ProcessorResponse retrieveRefundStatus(UUID refundId) {
        if (!isConfigured()) {
            return new ProcessorResponse(NormalizedStatus.TEMPORARY_UNAVAILABLE, PROVIDER_ID, null, null, 0, "INR", "HYPERSWITCH_NOT_CONFIGURED");
        }
        try {
            HttpRequest req = baseRequest("/refunds/" + refundId, null).GET().build();
            return sendAndNormalize("hyperswitch_retrieve_refund", req, null, 0);
        } catch (Exception e) {
            return new ProcessorResponse(NormalizedStatus.UNKNOWN, PROVIDER_ID, null, null, 0, "INR", e.getClass().getSimpleName());
        }
    }

    @Override
    public Set<Capability> capabilities() {
        return Set.of(Capability.IDEMPOTENT_SUBMIT, Capability.REFUND);
    }

    public static NormalizedStatus normalizeStatus(String providerStatus) {
        if (providerStatus == null) {
            return NormalizedStatus.UNKNOWN;
        }
        return switch (providerStatus.trim().toLowerCase()) {
            case "succeeded" -> NormalizedStatus.SUCCEEDED;
            case "failed", "cancelled" -> NormalizedStatus.FAILED;
            case "processing", "requires_capture", "requires_customer_action", "requires_confirmation", "requires_payment_method" -> NormalizedStatus.PENDING;
            default -> NormalizedStatus.UNKNOWN;
        };
    }

    private HttpRequest.Builder baseRequest(String path, String idempotencyKey) {
        HttpRequest.Builder b = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + path))
                .timeout(responseTimeout)
                .header("Content-Type", "application/json")
                .header("api-key", apiKey);
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            b.header("Idempotency-Key", idempotencyKey);
        }
        return b;
    }

    private ProcessorResponse sendAndNormalize(String operation, HttpRequest req, String opId, long fallbackAmount) throws Exception {
        long startNs = System.nanoTime();
        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        long durationMs = (System.nanoTime() - startNs) / 1_000_000L;

        if (resp.statusCode() == 429 || resp.statusCode() >= 500) {
            if (metrics != null) {
                try { metrics.recordProcessorRequest(operation, "TEMPORARY_UNAVAILABLE", durationMs); } catch (Exception ignored) {}
            }
            return new ProcessorResponse(NormalizedStatus.TEMPORARY_UNAVAILABLE, PROVIDER_ID, opId, null, fallbackAmount, "INR", "HTTP_" + resp.statusCode());
        }
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            if (metrics != null) {
                try { metrics.recordProcessorRequest(operation, "FAILED", durationMs); } catch (Exception ignored) {}
            }
            return new ProcessorResponse(NormalizedStatus.FAILED, PROVIDER_ID, opId, null, fallbackAmount, "INR", "HTTP_" + resp.statusCode());
        }

        JsonNode root = objectMapper.readTree(resp.body());
        String statusStr = root.path("status").asText(null);
        NormalizedStatus norm = normalizeStatus(statusStr);
        String ref = root.path("payment_id").asText(root.path("refund_id").asText(null));
        long amt = root.has("amount") && root.get("amount").isNumber() ? root.get("amount").asLong() : fallbackAmount;
        String curr = root.path("currency").asText("INR");

        if (metrics != null) {
            try { metrics.recordProcessorRequest(operation, norm.name(), durationMs); } catch (Exception ignored) {}
        }
        return new ProcessorResponse(norm, PROVIDER_ID, opId, ref, amt, curr, statusStr, root.path("refund_id").asText(null), root.path("payment_id").asText(null));
    }
}
