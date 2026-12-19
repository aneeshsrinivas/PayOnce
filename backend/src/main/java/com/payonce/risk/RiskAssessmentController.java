package com.payonce.risk;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.payonce.security.MerchantContext;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/merchant/risk")
public class RiskAssessmentController {

    private static final Set<String> VALID_BANDS = Set.of("LOW", "MEDIUM", "HIGH");
    private static final Set<String> VALID_STATUSES = Set.of("COMPLETED", "UNAVAILABLE");

    private final JdbcTemplate jdbcTemplate;
    private final MerchantContext merchantContext;
    private final ObjectMapper objectMapper;

    public RiskAssessmentController(
            JdbcTemplate jdbcTemplate,
            MerchantContext merchantContext,
            ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.merchantContext = merchantContext;
        this.objectMapper = objectMapper;
    }

    @GetMapping("/summary")
    public ResponseEntity<Map<String, Object>> summary(
            org.springframework.security.core.Authentication auth,
            @RequestParam(defaultValue = "7") int days) {
        UUID merchantId = merchantContext.requireMerchantId(auth);
        int boundedDays = Math.min(90, Math.max(1, days));
        Timestamp since = Timestamp.from(Instant.now().minusSeconds((long) boundedDays * 86400L));

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT " +
                        "COUNT(*) AS total_assessments, " +
                        "COUNT(*) FILTER (WHERE assessment_status = 'COMPLETED') AS completed_assessments, " +
                        "COUNT(*) FILTER (WHERE assessment_status = 'UNAVAILABLE') AS unavailable_assessments, " +
                        "COUNT(*) FILTER (WHERE assessment_status = 'COMPLETED' AND risk_band = 'HIGH') AS high_risk_assessments, " +
                        "COUNT(*) FILTER (WHERE assessment_status = 'COMPLETED' AND risk_band = 'MEDIUM') AS medium_risk_assessments, " +
                        "COUNT(*) FILTER (WHERE assessment_status = 'COMPLETED' AND risk_band = 'LOW') AS low_risk_assessments " +
                        "FROM risk_assessments WHERE merchant_id = ? AND assessed_at >= ?",
                merchantId, since);

        long total = ((Number) row.get("total_assessments")).longValue();
        long completed = ((Number) row.get("completed_assessments")).longValue();
        long unavailable = ((Number) row.get("unavailable_assessments")).longValue();
        long high = ((Number) row.get("high_risk_assessments")).longValue();
        long medium = ((Number) row.get("medium_risk_assessments")).longValue();
        long low = ((Number) row.get("low_risk_assessments")).longValue();

        double availabilityRate = total > 0 ? Math.round(((double) completed / total) * 10000.0) / 100.0 : 100.0;
        double highRiskRate = completed > 0 ? Math.round(((double) high / completed) * 10000.0) / 100.0 : 0.0;

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("days", boundedDays);
        body.put("totalAssessments", total);
        body.put("completedAssessments", completed);
        body.put("unavailableAssessments", unavailable);
        body.put("highRiskAssessments", high);
        body.put("mediumRiskAssessments", medium);
        body.put("lowRiskAssessments", low);
        body.put("availabilityRatePct", availabilityRate);
        body.put("highRiskRatePct", highRiskRate);
        body.put("advisoryNotice", "Synthetic-data advisory risk scoring; financial settlement remains independent.");
        return ResponseEntity.ok(body);
    }

    @GetMapping("/distribution")
    public ResponseEntity<Map<String, Object>> distribution(
            org.springframework.security.core.Authentication auth,
            @RequestParam(defaultValue = "7") int days) {
        UUID merchantId = merchantContext.requireMerchantId(auth);
        int boundedDays = Math.min(90, Math.max(1, days));
        Timestamp since = Timestamp.from(Instant.now().minusSeconds((long) boundedDays * 86400L));

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT COALESCE(risk_band, 'UNAVAILABLE') AS bucket, COUNT(*) AS count " +
                        "FROM risk_assessments WHERE merchant_id = ? AND assessed_at >= ? " +
                        "GROUP BY COALESCE(risk_band, 'UNAVAILABLE')",
                merchantId, since);

        return ResponseEntity.ok(Map.of("days", boundedDays, "buckets", rows));
    }

    @GetMapping("/assessments")
    public ResponseEntity<?> listAssessments(
            org.springframework.security.core.Authentication auth,
            @RequestParam(required = false) String band,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        UUID merchantId = merchantContext.requireMerchantId(auth);
        if (band != null && !band.isBlank() && !VALID_BANDS.contains(band)) {
            return ResponseEntity.badRequest().body(Map.of("error", "Invalid risk band"));
        }
        if (status != null && !status.isBlank() && !VALID_STATUSES.contains(status)) {
            return ResponseEntity.badRequest().body(Map.of("error", "Invalid assessment status"));
        }
        int boundedPage = Math.max(0, page);
        int boundedSize = Math.min(50, Math.max(1, size));
        int offset = boundedPage * boundedSize;

        StringBuilder where = new StringBuilder(" WHERE merchant_id = ? ");
        List<Object> params = new ArrayList<>();
        params.add(merchantId);

        if (band != null && !band.isBlank()) {
            where.append(" AND risk_band = ? ");
            params.add(band);
        }
        if (status != null && !status.isBlank()) {
            where.append(" AND assessment_status = ? ");
            params.add(status);
        }

        Long total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM risk_assessments" + where,
                Long.class, params.toArray());

        List<Object> queryParams = new ArrayList<>(params);
        queryParams.add(boundedSize);
        queryParams.add(offset);

        List<Map<String, Object>> items = jdbcTemplate.queryForList(
                "SELECT id, order_id, payment_attempt_id, amount_paise, assessment_status, assessment_mode, " +
                        "risk_score, risk_band, rule_score, model_version, feature_schema_version, " +
                        "reason_codes, error_category, assessed_at " +
                        "FROM risk_assessments" + where + " ORDER BY assessed_at DESC LIMIT ? OFFSET ?",
                queryParams.toArray());

        for (Map<String, Object> item : items) {
            item.put("reasonCodes", parseReasons((String) item.remove("reason_codes")));
        }

        return ResponseEntity.ok(Map.of(
                "items", items,
                "page", boundedPage,
                "size", boundedSize,
                "total", total != null ? total : 0L
        ));
    }

    @GetMapping("/assessments/{id}")
    public ResponseEntity<?> getAssessment(
            org.springframework.security.core.Authentication auth,
            @PathVariable UUID id) {
        UUID merchantId = merchantContext.requireMerchantId(auth);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, order_id, payment_attempt_id, amount_paise, assessment_status, assessment_mode, " +
                        "risk_score, risk_band, rule_score, model_version, feature_schema_version, " +
                        "reason_codes, error_category, assessed_at " +
                        "FROM risk_assessments WHERE id = ? AND merchant_id = ?",
                id, merchantId);

        if (rows.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Risk assessment not found"));
        }
        Map<String, Object> item = rows.get(0);
        item.put("reasonCodes", parseReasons((String) item.remove("reason_codes")));
        return ResponseEntity.ok(item);
    }

    private List<String> parseReasons(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<String>>() {});
        } catch (Exception e) {
            return List.of();
        }
    }
}
