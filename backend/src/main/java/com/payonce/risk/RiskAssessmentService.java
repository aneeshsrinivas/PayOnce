package com.payonce.risk;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.payonce.observability.PayOnceMetrics;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class RiskAssessmentService {

    private static final Logger log = LoggerFactory.getLogger(RiskAssessmentService.class);

    private final boolean enabled;
    private final RiskFeatureExtractor featureExtractor;
    private final RiskInferenceClient inferenceClient;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final PayOnceMetrics metrics;

    public RiskAssessmentService(
            @Value("${payonce.risk.enabled:true}") boolean enabled,
            RiskFeatureExtractor featureExtractor,
            RiskInferenceClient inferenceClient,
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            ObjectProvider<PayOnceMetrics> metricsProvider) {
        this.enabled = enabled;
        this.featureExtractor = featureExtractor;
        this.inferenceClient = inferenceClient;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.metrics = metricsProvider != null ? metricsProvider.getIfAvailable() : null;
    }

    public void assessAdvisoryForOrder(UUID orderId, UUID paymentAttemptId, long amountPaise) {
        if (!enabled) {
            return;
        }
        try {
            UUID merchantId = jdbcTemplate.queryForObject(
                    "SELECT merchant_id FROM orders WHERE id = ?", UUID.class, orderId);
            if (merchantId != null) {
                assessAdvisory(merchantId, orderId, paymentAttemptId, amountPaise);
            }
        } catch (Exception e) {
            log.warn("Advisory risk lookup failed for orderId={}: {}", orderId, e.getMessage());
        }
    }

    /**
     * Evaluates and persists an advisory risk assessment for a payment attempt.
     * Failure-isolated: never throws to callers and never alters financial state.
     */
    public void assessAdvisory(UUID merchantId, UUID orderId, UUID paymentAttemptId, long amountPaise) {
        if (!enabled) {
            return;
        }
        long startNs = System.nanoTime();
        try {
            Integer existing = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM risk_assessments WHERE payment_attempt_id = ? AND feature_schema_version = ?",
                    Integer.class, paymentAttemptId, RiskInferenceClient.FEATURE_SCHEMA_VERSION);
            if (existing != null && existing > 0) {
                return;
            }

            Instant assessedAt = Instant.now();
            RiskFeatureSnapshot features = featureExtractor.extract(merchantId, paymentAttemptId, amountPaise, assessedAt);
            RiskInferenceClient.InferenceResult result = inferenceClient.score(features);
            String reasonsJson = objectMapper.writeValueAsString(result.reasonCodes());

            int inserted = jdbcTemplate.update(
                    "INSERT INTO risk_assessments (id, merchant_id, order_id, payment_attempt_id, amount_paise, " +
                            "assessment_status, assessment_mode, risk_score, risk_band, rule_score, model_version, " +
                            "feature_schema_version, reason_codes, error_category, assessed_at) " +
                            "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) " +
                            "ON CONFLICT (payment_attempt_id, feature_schema_version) DO NOTHING",
                    UUID.randomUUID(),
                    merchantId,
                    orderId,
                    paymentAttemptId,
                    amountPaise,
                    result.assessmentStatus(),
                    result.assessmentMode(),
                    result.riskScore(),
                    result.riskBand(),
                    result.ruleScore(),
                    result.modelVersion(),
                    result.featureSchemaVersion(),
                    reasonsJson,
                    result.errorCategory(),
                    Timestamp.from(assessedAt)
            );
            if (inserted > 0 && metrics != null) {
                long durationMs = (System.nanoTime() - startNs) / 1_000_000L;
                metrics.recordRiskAssessment(
                        result.assessmentStatus(),
                        result.riskBand() != null ? result.riskBand() : "UNAVAILABLE",
                        result.assessmentMode(),
                        durationMs
                );
            }
        } catch (Exception e) {
            log.warn("Advisory risk assessment failed for attemptId={}: {}", paymentAttemptId, e.getMessage());
        }
    }
}
