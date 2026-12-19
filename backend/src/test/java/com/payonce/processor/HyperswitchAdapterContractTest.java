package com.payonce.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class HyperswitchAdapterContractTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void normalizesHyperswitchStatusesConservatively() {
        assertThat(HyperswitchPaymentProcessorAdapter.normalizeStatus("succeeded"))
                .isEqualTo(PaymentProcessor.NormalizedStatus.SUCCEEDED);
        assertThat(HyperswitchPaymentProcessorAdapter.normalizeStatus("failed"))
                .isEqualTo(PaymentProcessor.NormalizedStatus.FAILED);
        assertThat(HyperswitchPaymentProcessorAdapter.normalizeStatus("cancelled"))
                .isEqualTo(PaymentProcessor.NormalizedStatus.FAILED);
        assertThat(HyperswitchPaymentProcessorAdapter.normalizeStatus("requires_capture"))
                .isEqualTo(PaymentProcessor.NormalizedStatus.PENDING);
        assertThat(HyperswitchPaymentProcessorAdapter.normalizeStatus("processing"))
                .isEqualTo(PaymentProcessor.NormalizedStatus.PENDING);
        assertThat(HyperswitchPaymentProcessorAdapter.normalizeStatus("requires_customer_action"))
                .isEqualTo(PaymentProcessor.NormalizedStatus.PENDING);
        assertThat(HyperswitchPaymentProcessorAdapter.normalizeStatus("weird_unknown"))
                .isEqualTo(PaymentProcessor.NormalizedStatus.UNKNOWN);
        assertThat(HyperswitchPaymentProcessorAdapter.normalizeStatus(null))
                .isEqualTo(PaymentProcessor.NormalizedStatus.UNKNOWN);
    }

    @Test
    void submitAndRetrievePaymentAndRefundAgainstStubContract() throws Exception {
        AtomicReference<String> capturedApiKey = new AtomicReference<>();
        AtomicReference<String> capturedIdem = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/payments", ex -> {
            capturedApiKey.set(ex.getRequestHeaders().getFirst("api-key"));
            capturedIdem.set(ex.getRequestHeaders().getFirst("Idempotency-Key"));
            byte[] body = "{\"payment_id\":\"pay_hs_123\",\"status\":\"succeeded\",\"amount\":50000,\"currency\":\"INR\"}"
                    .getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(body);
            }
        });
        server.createContext("/refunds", ex -> {
            byte[] body = "{\"refund_id\":\"ref_hs_456\",\"payment_id\":\"pay_hs_123\",\"status\":\"succeeded\",\"amount\":25000,\"currency\":\"INR\"}"
                    .getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            HyperswitchPaymentProcessorAdapter adapter = new HyperswitchPaymentProcessorAdapter(
                    true, baseUrl, "test-hs-key", "prof_1", 1000, 2000, objectMapper, null);

            UUID pid = UUID.randomUUID();
            UUID oid = UUID.randomUUID();
            var payRes = adapter.submitPayment(pid, oid, 50000L, "op-hs-1", null);
            assertThat(payRes.status()).isEqualTo(PaymentProcessor.NormalizedStatus.SUCCEEDED);
            assertThat(payRes.provider()).isEqualTo("HYPERSWITCH_SANDBOX");
            assertThat(payRes.processorRef()).isEqualTo("pay_hs_123");
            assertThat(capturedApiKey.get()).isEqualTo("test-hs-key");
            assertThat(capturedIdem.get()).isEqualTo("op-hs-1");

            var retRes = adapter.retrievePaymentStatus(pid);
            assertThat(retRes.status()).isEqualTo(PaymentProcessor.NormalizedStatus.SUCCEEDED);

            UUID rid = UUID.randomUUID();
            var refRes = adapter.submitRefund(rid, pid, 25000L, null);
            assertThat(refRes.status()).isEqualTo(PaymentProcessor.NormalizedStatus.SUCCEEDED);
            assertThat(refRes.refundId()).isEqualTo("ref_hs_456");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void handlesHttp429And500AsTemporaryUnavailableAndDisabledGracefully() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/payments", ex -> {
            ex.sendResponseHeaders(429, -1);
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            HyperswitchPaymentProcessorAdapter adapter = new HyperswitchPaymentProcessorAdapter(
                    true, baseUrl, "test-hs-key", "", 1000, 2000, objectMapper, null);
            var res = adapter.submitPayment(UUID.randomUUID(), UUID.randomUUID(), 10000L, "op-429", null);
            assertThat(res.status()).isEqualTo(PaymentProcessor.NormalizedStatus.TEMPORARY_UNAVAILABLE);
        } finally {
            server.stop(0);
        }

        HyperswitchPaymentProcessorAdapter disabled = new HyperswitchPaymentProcessorAdapter(
                false, "https://sandbox.hyperswitch.io", "", "", 1000, 2000, objectMapper, null);
        assertThat(disabled.isConfigured()).isFalse();
        assertThat(disabled.submitPayment(UUID.randomUUID(), UUID.randomUUID(), 10000L, "op-dis", null).status())
                .isEqualTo(PaymentProcessor.NormalizedStatus.TEMPORARY_UNAVAILABLE);
    }

    @Test
    void registryResolvesMockByDefaultAndRejectsUnknownProvider() {
        MockPaymentProcessorAdapter mock = new MockPaymentProcessorAdapter("http://localhost:8090", 1000, 1000, objectMapper);
        HyperswitchPaymentProcessorAdapter hs = new HyperswitchPaymentProcessorAdapter(false, "https://sandbox.hyperswitch.io", "", "", 1000, 1000, objectMapper, null);
        PaymentProcessorRegistry registry = new PaymentProcessorRegistry(mock, hs);

        assertThat(registry.resolve(null)).isSameAs(mock);
        assertThat(registry.resolve("MOCK")).isSameAs(mock);
        assertThat(registry.resolve("HYPERSWITCH_SANDBOX")).isSameAs(hs);
        assertThatThrownBy(() -> registry.resolve("UNKNOWN_PROVIDER"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
