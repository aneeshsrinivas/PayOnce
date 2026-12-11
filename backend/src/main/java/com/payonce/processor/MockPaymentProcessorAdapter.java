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
                    "currency", "INR",
                    "externalOperationId", externalOperationId != null ? externalOperationId : paymentId.toString(),
                    "simulateMode", simulateMode != null ? simulateMode : "SUCCESS"
            ));
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/payments"))
                    .timeout(responseTimeout)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            return parseResponse(httpClient.send(req, HttpResponse.BodyHandlers.ofString()));
        } catch (Exception e) {
            log.warn("Transport/timeout submitting paymentId={} opId={}: {}", paymentId, externalOperationId, e.getMessage());
            return new ProcessorResponse(NormalizedStatus.UNKNOWN, "MOCK", null, null, 0, null, e.getClass().getSimpleName());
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
            return parseResponse(httpClient.send(req, HttpResponse.BodyHandlers.ofString()));
        } catch (Exception e) {
            log.warn("Transport/timeout retrieving paymentId={}: {}", paymentId, e.getMessage());
            return new ProcessorResponse(NormalizedStatus.UNKNOWN, "MOCK", null, null, 0, null, e.getClass().getSimpleName());
        }
    }

    @Override
    public ProcessorResponse submitRefund(UUID refundId, UUID paymentId, long amountPaise, String simulateMode) {
        return submitRefund(refundId, paymentId, amountPaise, "refund_op_" + refundId, simulateMode);
    }

    @Override
    public ProcessorResponse submitRefund(UUID refundId, UUID paymentId, long amountPaise, String refundOperationId, String simulateMode) {
        try {
            String body = objectMapper.writeValueAsString(Map.of(
                    "refundId", refundId.toString(),
                    "refundOperationId", refundOperationId != null ? refundOperationId : refundId.toString(),
                    "paymentId", paymentId.toString(),
                    "amountPaise", amountPaise,
                    "currency", "INR",
                    "simulateMode", simulateMode != null ? simulateMode : "SUCCESS"
            ));
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/refunds"))
                    .timeout(responseTimeout)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            return parseResponse(httpClient.send(req, HttpResponse.BodyHandlers.ofString()));
        } catch (Exception e) {
            return new ProcessorResponse(NormalizedStatus.UNKNOWN, "MOCK", null, null, 0, null, e.getClass().getSimpleName());
        }
    }

    @Override
    public ProcessorResponse retrieveRefundStatus(UUID refundId) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/refunds/" + refundId))
                    .timeout(responseTimeout)
                    .GET()
                    .build();
            return parseResponse(httpClient.send(req, HttpResponse.BodyHandlers.ofString()));
        } catch (Exception e) {
            return new ProcessorResponse(NormalizedStatus.UNKNOWN, "MOCK", null, null, 0, null, e.getClass().getSimpleName());
        }
    }

    @Override
    public Set<Capability> capabilities() {
        return EnumSet.of(Capability.IDEMPOTENT_SUBMIT, Capability.IDEMPOTENT_REFUND, Capability.FORCE_SYNC_RETRIEVE, Capability.REFUND);
    }

    @Override
    public LedgerPage discoverPayments(String cursor, int limit) {
        return fetchLedgerPage("/internal/ledger/payments", cursor, limit, false);
    }

    @Override
    public LedgerPage discoverRefunds(String cursor, int limit) {
        return fetchLedgerPage("/internal/ledger/refunds", cursor, limit, true);
    }

    private LedgerPage fetchLedgerPage(String path, String cursor, int limit, boolean refund) {
        try {
            String q = "?cursor=" + (cursor != null ? cursor : "0") + "&limit=" + limit;
            String internalToken = System.getenv().getOrDefault("INTERNAL_LEDGER_TOKEN", "dev_internal_ledger_token_change_me");
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + path + q))
                    .header("X-Internal-Token", internalToken)
                    .timeout(responseTimeout)
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                return new LedgerPage(java.util.List.of(), null, false);
            }
            JsonNode root = objectMapper.readTree(resp.body());
            java.util.List<ProcessorResponse> items = new java.util.ArrayList<>();
            for (JsonNode n : root.path("items")) {
                items.add(new ProcessorResponse(
                        normalize(n.path("status").asText("UNKNOWN")),
                        n.path("provider").asText("MOCK"),
                        refund ? n.path("refundOperationId").asText(null) : n.path("operationId").asText(null),
                        n.path("processorRef").asText(null),
                        n.path("amountPaise").asLong(0),
                        n.path("currency").asText(null),
                        n.toString(),
                        refund ? n.path("refundId").asText(null) : null,
                        n.path("paymentId").asText(null)));
            }
            String next = root.path("nextCursor").isNull() ? null : root.path("nextCursor").asText(null);
            return new LedgerPage(items, next, root.path("hasMore").asBoolean(false));
        } catch (Exception e) {
            return new LedgerPage(java.util.List.of(), null, false);
        }
    }

    private ProcessorResponse parseResponse(HttpResponse<String> resp) throws Exception {
        if (resp.statusCode() == 503) {
            return new ProcessorResponse(NormalizedStatus.TEMPORARY_UNAVAILABLE, "MOCK", null, null, 0, null, resp.body());
        }
        if (resp.statusCode() >= 400) {
            return new ProcessorResponse(NormalizedStatus.UNKNOWN, "MOCK", null, null, 0, null, "HTTP_" + resp.statusCode());
        }
        JsonNode json = objectMapper.readTree(resp.body());
        return new ProcessorResponse(
                normalize(json.path("status").asText("UNKNOWN")),
                json.path("provider").asText(null),
                json.path("operationId").asText(json.path("refundOperationId").asText(null)),
                json.path("processorRef").asText(null),
                json.path("amountPaise").asLong(0),
                json.path("currency").asText(null),
                resp.body(),
                json.path("refundId").asText(null),
                json.path("paymentId").asText(null)
        );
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
