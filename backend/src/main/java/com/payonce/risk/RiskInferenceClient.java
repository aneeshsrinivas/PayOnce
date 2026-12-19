package com.payonce.risk;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class RiskInferenceClient {

    public static final String FEATURE_SCHEMA_VERSION = "risk-features-v1";
    private static final Set<String> VALID_BANDS = Set.of("LOW", "MEDIUM", "HIGH");

    private final String baseUrl;
    private final Duration responseTimeout;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    public RiskInferenceClient(
            @Value("${RISK_SERVICE_URL:http://localhost:8095}") String baseUrl,
            @Value("${RISK_CONNECT_TIMEOUT_MS:1000}") long connectTimeoutMs,
            @Value("${RISK_READ_TIMEOUT_MS:1500}") long readTimeoutMs,
            ObjectMapper objectMapper) {
        this.baseUrl = baseUrl;
        this.responseTimeout = Duration.ofMillis(readTimeoutMs);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(connectTimeoutMs))
                .build();
        this.objectMapper = objectMapper;
    }

    public record InferenceResult(
            boolean available,
            String assessmentStatus,
            String assessmentMode,
            Double riskScore,
            String riskBand,
            Integer ruleScore,
            String modelVersion,
            String featureSchemaVersion,
            List<String> reasonCodes,
            String errorCategory
    ) {
        public static InferenceResult unavailable(String errorCategory) {
            return new InferenceResult(
                    false, "UNAVAILABLE", "ADVISORY_UNAVAILABLE",
                    null, null, null, null, FEATURE_SCHEMA_VERSION,
                    List.of(), errorCategory
            );
        }
    }

    public InferenceResult score(RiskFeatureSnapshot f) {
        try {
            String body = objectMapper.writeValueAsString(Map.of(
                    "featureSchemaVersion", FEATURE_SCHEMA_VERSION,
                    "features", Map.of(
                            "amountPaise", f.amountPaise(),
                            "recentAttemptCount5m", f.recentAttemptCount5m(),
                            "recentFailedAttemptCount1h", f.recentFailedAttemptCount1h(),
                            "recentFailureRatio", f.recentFailureRatio(),
                            "amountToAverageRatio", f.amountToAverageRatio(),
                            "secondsSincePreviousAttempt", f.secondsSincePreviousAttempt(),
                            "historyAvailable", f.historyAvailable()
                    )
            ));
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/v1/risk/score"))
                    .timeout(responseTimeout)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();

            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                return InferenceResult.unavailable("HTTP_" + resp.statusCode());
            }

            JsonNode root = objectMapper.readTree(resp.body());
            String status = root.path("assessmentStatus").asText("");
            String schema = root.path("featureSchemaVersion").asText("");
            String band = root.path("riskBand").asText("");
            String modelVersion = root.path("modelVersion").asText("");
            String mode = root.path("assessmentMode").asText("ML_WITH_RULES");
            if (!"COMPLETED".equals(status) || !FEATURE_SCHEMA_VERSION.equals(schema)
                    || !VALID_BANDS.contains(band) || modelVersion.isBlank()
                    || !root.has("riskScore") || !root.get("riskScore").isNumber()) {
                return InferenceResult.unavailable("INVALID_RESPONSE");
            }
            double score = root.get("riskScore").asDouble();
            if (!Double.isFinite(score) || score < 0.0 || score > 100.0) {
                return InferenceResult.unavailable("INVALID_SCORE");
            }
            Integer ruleScore = root.has("ruleScore") && root.get("ruleScore").isInt()
                    ? root.get("ruleScore").asInt()
                    : null;
            List<String> reasons = new ArrayList<>();
            if (root.has("reasonCodes") && root.get("reasonCodes").isArray()) {
                for (JsonNode n : root.get("reasonCodes")) {
                    if (n.isTextual()) {
                        reasons.add(n.asText());
                    }
                }
            }
            return new InferenceResult(
                    true, "COMPLETED", mode, score, band, ruleScore,
                    modelVersion, schema, reasons, null
            );
        } catch (Exception e) {
            return InferenceResult.unavailable(e.getClass().getSimpleName());
        }
    }
}
