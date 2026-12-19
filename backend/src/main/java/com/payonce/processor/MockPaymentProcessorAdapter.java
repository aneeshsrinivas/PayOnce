package com.payonce.processor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.payonce.observability.PayOnceMetrics;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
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
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
@org.springframework.context.annotation.Primary
public class MockPaymentProcessorAdapter implements PaymentProcessor {

    private static final Logger log = LoggerFactory.getLogger(MockPaymentProcessorAdapter.class);
    private final String baseUrl;
    private final Duration responseTimeout;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final PayOnceMetrics metrics;
    private final Tracer tracer;
    private final Propagator propagator;

    public MockPaymentProcessorAdapter(
            String baseUrl,
            long connectTimeoutMs,
            long readTimeoutMs,
            ObjectMapper objectMapper) {
        this(baseUrl, connectTimeoutMs, readTimeoutMs, objectMapper, null, null, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public MockPaymentProcessorAdapter(
            @Value("${MOCK_PROCESSOR_URL:http://localhost:8090}") String baseUrl,
            @Value("${PROCESSOR_CONNECT_TIMEOUT_MS:2000}") long connectTimeoutMs,
            @Value("${PROCESSOR_READ_TIMEOUT_MS:2000}") long readTimeoutMs,
            ObjectMapper objectMapper,
            org.springframework.beans.factory.ObjectProvider<PayOnceMetrics> metricsProvider,
            org.springframework.beans.factory.ObjectProvider<Tracer> tracerProvider,
            org.springframework.beans.factory.ObjectProvider<Propagator> propagatorProvider) {
        this.baseUrl = baseUrl;
        this.responseTimeout = Duration.ofMillis(readTimeoutMs);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(connectTimeoutMs))
                .build();
        this.objectMapper = objectMapper;
        this.metrics = metricsProvider != null ? metricsProvider.getIfAvailable() : null;
        this.tracer = tracerProvider != null ? tracerProvider.getIfAvailable() : null;
        this.propagator = propagatorProvider != null ? propagatorProvider.getIfAvailable() : null;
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
            HttpRequest.Builder rb = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/payments"))
                    .timeout(responseTimeout)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body));
            return sendAndRecord("submit_payment", rb);
        } catch (Exception e) {
            log.warn("Transport/timeout submitting paymentId={} opId={}: {}", paymentId, externalOperationId, e.getMessage());
            return new ProcessorResponse(NormalizedStatus.UNKNOWN, "MOCK", null, null, 0, null, e.getClass().getSimpleName());
        }
    }

    @Override
    public ProcessorResponse retrievePaymentStatus(UUID paymentId) {
        try {
            HttpRequest.Builder rb = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/payments/" + paymentId))
                    .timeout(responseTimeout)
                    .GET();
            return sendAndRecord("retrieve_payment", rb);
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
            HttpRequest.Builder rb = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/refunds"))
                    .timeout(responseTimeout)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body));
            return sendAndRecord("submit_refund", rb);
        } catch (Exception e) {
            return new ProcessorResponse(NormalizedStatus.UNKNOWN, "MOCK", null, null, 0, null, e.getClass().getSimpleName());
        }
    }

    @Override
    public ProcessorResponse retrieveRefundStatus(UUID refundId) {
        try {
            HttpRequest.Builder rb = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/refunds/" + refundId))
                    .timeout(responseTimeout)
                    .GET();
            return sendAndRecord("retrieve_refund", rb);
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

    private void addTraceHeaders(HttpRequest.Builder builder) {
        String correlationId = MDC.get("correlationId");
        if (correlationId != null && !correlationId.isBlank()) {
            builder.header("X-Correlation-ID", correlationId);
        }
        if (propagator != null && tracer != null && tracer.currentTraceContext().context() != null) {
            propagator.inject(tracer.currentTraceContext().context(), builder, HttpRequest.Builder::header);
        }
    }

    private ProcessorResponse sendAndRecord(String operation, HttpRequest.Builder rb) throws Exception {
        long startNs = System.nanoTime();
        Span clientSpan = tracer != null
                ? tracer.spanBuilder().kind(Span.Kind.CLIENT).name("processor." + operation).start()
                : null;
        try (Tracer.SpanInScope ws = clientSpan != null ? tracer.withSpan(clientSpan) : null) {
            addTraceHeaders(rb);
            HttpRequest req = rb.build();
            ProcessorResponse res = parseResponse(httpClient.send(req, HttpResponse.BodyHandlers.ofString()));
            if (metrics != null) {
                long durationMs = (System.nanoTime() - startNs) / 1_000_000L;
                try { metrics.recordProcessorRequest(operation, res.status().name(), durationMs); } catch (Exception ignored) {}
            }
            return res;
        } catch (Exception e) {
            if (clientSpan != null) {
                clientSpan.error(e);
            }
            if (metrics != null) {
                long durationMs = (System.nanoTime() - startNs) / 1_000_000L;
                try { metrics.recordProcessorRequest(operation, "ERROR", durationMs); } catch (Exception ignored) {}
            }
            throw e;
        } finally {
            if (clientSpan != null) {
                clientSpan.end();
            }
        }
    }
}
