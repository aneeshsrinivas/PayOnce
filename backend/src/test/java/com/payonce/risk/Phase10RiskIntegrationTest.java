package com.payonce.risk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.payonce.security.JwtService;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class Phase10RiskIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private RiskFeatureExtractor featureExtractor;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JwtService jwtService;

    @Test
    void featureExtractorIsMerchantScopedAndExcludesUncertainFailures() {
        UUID m1 = UUID.randomUUID();
        UUID m2 = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO merchants (id, name, status) VALUES (?, 'Risk M1', 'ACTIVE')", m1);
        jdbcTemplate.update("INSERT INTO merchants (id, name, status) VALUES (?, 'Risk M2', 'ACTIVE')", m2);

        UUID o1 = UUID.randomUUID();
        UUID a1 = UUID.randomUUID();
        UUID aCurr = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO orders (id, merchant_id, stall_id, idempotency_key, request_hash, amount_paise, currency, status, expires_at) " +
                        "VALUES (?, ?, 's1', ?, 'h1', 10000, 'INR', 'PENDING', NOW() + INTERVAL '15 minutes')",
                o1, m1, "idem-" + o1);
        jdbcTemplate.update(
                "INSERT INTO payment_attempts (id, order_id, idempotency_key, amount_paise, status, external_operation_id, simulate_mode, created_at) " +
                        "VALUES (?, ?, ?, 10000, 'UNKNOWN', ?, 'DROP', NOW() - INTERVAL '2 minutes')",
                a1, o1, "att-" + a1, "op-" + a1);

        // Other merchant failure must not leak into m1
        UUID o2 = UUID.randomUUID();
        UUID a2 = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO orders (id, merchant_id, stall_id, idempotency_key, request_hash, amount_paise, currency, status, expires_at) " +
                        "VALUES (?, ?, 's2', ?, 'h2', 50000, 'INR', 'FAILED', NOW() + INTERVAL '15 minutes')",
                o2, m2, "idem-" + o2);
        jdbcTemplate.update(
                "INSERT INTO payment_attempts (id, order_id, idempotency_key, amount_paise, status, external_operation_id, simulate_mode, created_at) " +
                        "VALUES (?, ?, ?, 50000, 'FAILED', ?, 'FAIL', NOW() - INTERVAL '2 minutes')",
                a2, o2, "att-" + a2, "op-" + a2);

        RiskFeatureSnapshot snap = featureExtractor.extract(m1, aCurr, 20000L, Instant.now());
        assertThat(snap.historyAvailable()).isTrue();
        assertThat(snap.recentAttemptCount5m()).isEqualTo(1);
        assertThat(snap.recentFailedAttemptCount1h()).isEqualTo(0);
        assertThat(snap.amountToAverageRatio()).isEqualTo(2.0);
    }

    @Test
    void riskClientHandlesSuccessAndFailureSafely() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/risk/score", ex -> {
            byte[] body = ("{\"assessmentStatus\":\"COMPLETED\",\"assessmentMode\":\"ML_WITH_RULES\"," +
                    "\"modelVersion\":\"risk-model-v1\",\"featureSchemaVersion\":\"risk-features-v1\"," +
                    "\"riskScore\":72.5,\"riskBand\":\"HIGH\",\"ruleScore\":60,\"reasonCodes\":[\"ELEVATED_ATTEMPT_VELOCITY\"]}")
                    .getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        try {
            RiskInferenceClient okClient = new RiskInferenceClient(
                    "http://127.0.0.1:" + server.getAddress().getPort(), 1000, 1500, objectMapper);
            RiskFeatureSnapshot f = new RiskFeatureSnapshot(10000L, 1, 0, 0.0, 1.0, 120.0, true);
            RiskInferenceClient.InferenceResult res = okClient.score(f);
            assertThat(res.available()).isTrue();
            assertThat(res.riskBand()).isEqualTo("HIGH");
            assertThat(res.riskScore()).isEqualTo(72.5);
        } finally {
            server.stop(0);
        }

        // Unreachable risk service -> UNAVAILABLE, never LOW
        RiskInferenceClient downClient = new RiskInferenceClient("http://127.0.0.1:1", 200, 200, objectMapper);
        RiskInferenceClient.InferenceResult down = downClient.score(new RiskFeatureSnapshot(10000L, 0, 0, 0.0, 1.0, 86400.0, false));
        assertThat(down.available()).isFalse();
        assertThat(down.assessmentStatus()).isEqualTo("UNAVAILABLE");
        assertThat(down.riskBand()).isNull();
        assertThat(down.riskScore()).isNull();
    }

    @Test
    void riskApisEnforceAuthAndMerchantIsolation() throws Exception {
        mockMvc.perform(get("/v1/merchant/risk/summary")).andExpect(status().isUnauthorized());

        UUID m1 = UUID.randomUUID();
        UUID m2 = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO merchants (id, name, status) VALUES (?, 'Iso M1', 'ACTIVE')", m1);
        jdbcTemplate.update("INSERT INTO merchants (id, name, status) VALUES (?, 'Iso M2', 'ACTIVE')", m2);

        UUID assessmentId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO risk_assessments (id, merchant_id, order_id, payment_attempt_id, amount_paise, " +
                        "assessment_status, assessment_mode, risk_score, risk_band, rule_score, model_version, " +
                        "feature_schema_version, reason_codes, assessed_at) " +
                        "VALUES (?, ?, ?, ?, 15000, 'COMPLETED', 'ML_WITH_RULES', 24.5, 'LOW', 0, 'risk-model-v1', 'risk-features-v1', '[]', NOW())",
                assessmentId, m1, UUID.randomUUID(), UUID.randomUUID());

        String tokenM1 = jwtService.issueAccessToken(UUID.randomUUID(), m1, "MERCHANT", "m1@example.com");
        String tokenM2 = jwtService.issueAccessToken(UUID.randomUUID(), m2, "MERCHANT", "m2@example.com");

        mockMvc.perform(get("/v1/merchant/risk/assessments/" + assessmentId)
                        .header("Authorization", "Bearer " + tokenM1))
                .andExpect(status().isOk());

        mockMvc.perform(get("/v1/merchant/risk/assessments/" + assessmentId)
                        .header("Authorization", "Bearer " + tokenM2))
                .andExpect(status().isNotFound());
    }
}
