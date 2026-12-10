package com.payonce.processor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class MockPaymentProcessorAdapter implements PaymentProcessor {

    private static final Logger log = LoggerFactory.getLogger(MockPaymentProcessorAdapter.class);
    private final String baseUrl;
    private final Duration responseTimeout;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    public MockPaymentProcessorAdapter(
            @Value("${MOCK_PROCESSOR_URL:http://localhost:8090}") String baseUrl,
            @Value("${PROCESSOR_CONNECT_TIMEOUT_MS:2000}") long connectTimeoutMs,
            @Value("${PROCESSOR_READ_TIMEOUT_MS:2000}") long readTimeoutMs,
            ObjectMapper objectMapper) {
        this.baseUrl = baseUrl;
        this.responseTimeout = Duration.ofMillis(readTimeoutMs);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(connectTimeoutMs))
                .build();
        this.objectMapper = objectMapper;
    }

    @Override
    public ProcessorResponse submitPayment(UUID paymentId, UUID orderId, long amountPaise, String externalOperationId, String simulateMode) {
        try {
            String body = objectMapper.writeValueAsString(Map.of(
                    "paymentId", paymentId.toString(),
                    "orderId", orderId.toString(),
                    "amountPaise", amountPaise,
                    "externalOperationId", externalOperationId != null ? externalOperationId : paymentId.toString(),
                    "simulateMode", simulateMode != null ? simulateMode : "SUCCESS"
            ));
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/payments"))
                    .timeout(responseTimeout)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 503) {
                return new ProcessorResponse(NormalizedStatus.TEMPORARY_UNAVAILABLE, null, resp.body());
            }
            if (resp.statusCode() >= 400) {
                return new ProcessorResponse(NormalizedStatus.UNKNOWN, null, "HTTP_" + resp.statusCode());
            }
            JsonNode json = objectMapper.readTree(resp.body());
            return new ProcessorResponse(
                    normalize(json.path("status").asText("UNKNOWN")),
                    json.path("processorRef").asText(null),
                    resp.body()
            );
        } catch (Exception e) {
            log.warn("Transport/timeout submitting paymentId={} opId={}: {}", paymentId, externalOperationId, e.getMessage());
            return new ProcessorResponse(NormalizedStatus.UNKNOWN, null, e.getClass().getSimpleName());
        }
    }

    @Override
    public ProcessorResponse retrievePaymentStatus(UUID paymentId) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/payments/" + paymentId))
                    .timeout(responseTimeout)
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 404) {
                return new ProcessorResponse(NormalizedStatus.UNKNOWN, null, "NOT_FOUND");
            }
            if (resp.statusCode() == 503) {
                return new ProcessorResponse(NormalizedStatus.TEMPORARY_UNAVAILABLE, null, resp.body());
            }
            JsonNode json = objectMapper.readTree(resp.body());
            return new ProcessorResponse(
                    normalize(json.path("status").asText("UNKNOWN")),
                    json.path("processorRef").asText(null),
                    resp.body()
            );
        } catch (Exception e) {
            log.warn("Transport/timeout retrieving paymentId={}: {}", paymentId, e.getMessage());
            return new ProcessorResponse(NormalizedStatus.UNKNOWN, null, e.getClass().getSimpleName());
        }
    }

    @Override
    public ProcessorResponse submitRefund(UUID refundId, UUID paymentId, long amountPaise, String simulateMode) {
        try {
            String body = objectMapper.writeValueAsString(Map.of(
                    "refundId", refundId.toString(),
                    "paymentId", paymentId.toString(),
                    "amountPaise", amountPaise,
                    "simulateMode", simulateMode != null ? simulateMode : "SUCCESS"
            ));
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/refunds"))
                    .timeout(responseTimeout)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 500) {
                return new ProcessorResponse(NormalizedStatus.UNKNOWN, null, "HTTP_" + resp.statusCode());
            }
            JsonNode json = objectMapper.readTree(resp.body());
            return new ProcessorResponse(normalize(json.path("status").asText("UNKNOWN")), refundId.toString(), resp.body());
        } catch (Exception e) {
            return new ProcessorResponse(NormalizedStatus.UNKNOWN, null, e.getClass().getSimpleName());
        }
    }

    @Override
    public ProcessorResponse retrieveRefundStatus(UUID refundId) {
        return new ProcessorResponse(NormalizedStatus.UNKNOWN, null, "NOT_IMPLEMENTED");
    }

    @Override
    public Set<Capability> capabilities() {
        return EnumSet.of(Capability.IDEMPOTENT_SUBMIT, Capability.FORCE_SYNC_RETRIEVE, Capability.REFUND);
    }

    private static NormalizedStatus normalize(String raw) {
        return switch (raw.toUpperCase()) {
            case "SUCCEEDED" -> NormalizedStatus.SUCCEEDED;
            case "FAILED" -> NormalizedStatus.FAILED;
            case "PENDING" -> NormalizedStatus.PENDING;
            default -> NormalizedStatus.UNKNOWN;
        };
    }
}
