package com.payonce.lab;

import com.payonce.attempts.PaymentAttemptService;
import com.payonce.orders.OrderService;
import com.payonce.processor.PaymentProcessorRegistry;
import com.payonce.risk.RiskAssessmentService;
import com.payonce.security.MerchantContext;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/merchant/lab")
public class ReliabilityLabController {

    private static final Set<String> SUPPORTED_SCENARIOS = Set.of(
            "NORMAL_PAYMENT",
            "DROP_RECOVERY",
            "SETTLE_SUCCESS",
            "SETTLE_FAILURE",
            "IDEMPOTENT_RETRY"
    );

    private final OrderService orderService;
    private final PaymentAttemptService attemptService;
    private final PaymentProcessorRegistry processorRegistry;
    private final RiskAssessmentService riskAssessmentService;
    private final JdbcTemplate jdbcTemplate;
    private final MerchantContext merchantContext;

    public ReliabilityLabController(
            OrderService orderService,
            PaymentAttemptService attemptService,
            PaymentProcessorRegistry processorRegistry,
            ObjectProvider<RiskAssessmentService> riskProvider,
            JdbcTemplate jdbcTemplate,
            MerchantContext merchantContext) {
        this.orderService = orderService;
        this.attemptService = attemptService;
        this.processorRegistry = processorRegistry;
        this.riskAssessmentService = riskProvider != null ? riskProvider.getIfAvailable() : null;
        this.jdbcTemplate = jdbcTemplate;
        this.merchantContext = merchantContext;
    }

    public record StartRunRequest(String scenarioType, Long amountPaise) {}

    @GetMapping("/scenarios")
    public ResponseEntity<Map<String, Object>> scenarios() {
        List<Map<String, Object>> list = List.of(
                Map.of("type", "NORMAL_PAYMENT", "title", "Normal Payment", "expectedStatus", "PAID", "description", "Standard synchronous sandbox collection."),
                Map.of("type", "DROP_RECOVERY", "title", "Lost Processor Response (DROP)", "expectedStatus", "PAID", "description", "Simulates lost HTTP response recovered by outbox/polling."),
                Map.of("type", "SETTLE_SUCCESS", "title", "Delayed Settlement (Success)", "expectedStatus", "PAID", "description", "Asynchronous settlement transitioning PENDING -> PAID."),
                Map.of("type", "SETTLE_FAILURE", "title", "Delayed Settlement (Failure)", "expectedStatus", "FAILED", "description", "Authoritative failure transitioning PENDING -> FAILED."),
                Map.of("type", "IDEMPOTENT_RETRY", "title", "Idempotent Retry", "expectedStatus", "PAID", "description", "3 repeated submissions with the same idempotency key.")
        );
        return ResponseEntity.ok(Map.of(
                "sandboxNotice", "SANDBOX SIMULATION — NO REAL MONEY",
                "hyperswitchConfigured", processorRegistry.isHyperswitchConfigured(),
                "scenarios", list
        ));
    }

    @PostMapping("/runs")
    public ResponseEntity<?> startRun(Authentication auth, @RequestBody StartRunRequest req) {
        UUID merchantId = merchantContext.requireMerchantId(auth);
        if (req == null || req.scenarioType() == null || !SUPPORTED_SCENARIOS.contains(req.scenarioType())) {
            return ResponseEntity.badRequest().body(Map.of("error", "Unsupported scenarioType"));
        }
        long amountPaise = req.amountPaise() != null ? req.amountPaise() : 25000L;
        if (amountPaise < 2000L || amountPaise > 200000L) {
            return ResponseEntity.badRequest().body(Map.of("error", "amountPaise must be between 2000 and 200000"));
        }

        UUID runId = UUID.randomUUID();
        String simMode = switch (req.scenarioType()) {
            case "DROP_RECOVERY" -> "DROP";
            case "SETTLE_SUCCESS" -> "SETTLE_SUCCESS";
            case "SETTLE_FAILURE" -> "SETTLE_FAILURE";
            default -> "SUCCESS";
        };

        var orderRes = orderService.createOrGetOrder("lab-" + runId.toString().substring(0, 8), amountPaise, "lab-ord-" + runId);
        UUID orderId = orderRes.order().getId();
        jdbcTemplate.update("UPDATE orders SET merchant_id = ? WHERE id = ?", merchantId, orderId);

        String attIdem = "lab-att-" + runId;
        var attRes = attemptService.initiateAttempt(orderId, attIdem, null, simMode);
        UUID attemptId = attRes.attempt().getId();

        if ("IDEMPOTENT_RETRY".equals(req.scenarioType())) {
            var r2 = attemptService.initiateAttempt(orderId, attIdem, null, simMode);
            var r3 = attemptService.initiateAttempt(orderId, attIdem, null, simMode);
            if (!r2.attempt().getId().equals(attemptId) || !r3.attempt().getId().equals(attemptId)) {
                throw new IllegalStateException("Idempotent retry returned mismatched attemptId");
            }
        }

        if (riskAssessmentService != null) {
            riskAssessmentService.assessAdvisoryForOrder(orderId, attemptId, amountPaise);
        }

        jdbcTemplate.update(
                "INSERT INTO reliability_lab_runs (id, merchant_id, scenario_type, order_id, payment_attempt_id, amount_paise, provider, verdict) " +
                        "VALUES (?, ?, ?, ?, ?, ?, 'MOCK', 'RUNNING')",
                runId, merchantId, req.scenarioType(), orderId, attemptId, amountPaise);

        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of(
                "runId", runId,
                "scenarioType", req.scenarioType(),
                "orderId", orderId,
                "paymentAttemptId", attemptId,
                "verdict", "RUNNING"
        ));
    }

    @GetMapping("/runs")
    public ResponseEntity<Map<String, Object>> listRuns(Authentication auth) {
        UUID merchantId = merchantContext.requireMerchantId(auth);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, scenario_type, order_id, payment_attempt_id, amount_paise, provider, verdict, created_at, completed_at " +
                        "FROM reliability_lab_runs WHERE merchant_id = ? ORDER BY created_at DESC LIMIT 20",
                merchantId);
        return ResponseEntity.ok(Map.of("items", rows));
    }

    @GetMapping("/runs/{runId}")
    public ResponseEntity<?> getRun(Authentication auth, @PathVariable UUID runId) {
        UUID merchantId = merchantContext.requireMerchantId(auth);
        List<Map<String, Object>> runs = jdbcTemplate.queryForList(
                "SELECT id, scenario_type, order_id, payment_attempt_id, amount_paise, provider, verdict, created_at, completed_at " +
                        "FROM reliability_lab_runs WHERE id = ? AND merchant_id = ?",
                runId, merchantId);
        if (runs.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Lab run not found"));
        }
        Map<String, Object> run = runs.get(0);
        UUID orderId = (UUID) run.get("order_id");
        UUID attemptId = (UUID) run.get("payment_attempt_id");
        String scenarioType = (String) run.get("scenario_type");
        Instant createdAt = ((java.sql.Timestamp) run.get("created_at")).toInstant();

        Map<String, Object> order = jdbcTemplate.queryForMap(
                "SELECT status, amount_paise, created_at, updated_at FROM orders WHERE id = ?", orderId);
        Map<String, Object> attempt = jdbcTemplate.queryForMap(
                "SELECT status, simulate_mode, created_at FROM payment_attempts WHERE id = ?", attemptId);

        Integer attemptCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM payment_attempts WHERE order_id = ?", Integer.class, orderId);
        Integer succeededAttempts = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM payment_attempts WHERE order_id = ? AND status = 'SUCCEEDED'", Integer.class, orderId);

        long amountPaise = ((Number) order.get("amount_paise")).longValue();
        int succCount = succeededAttempts != null ? succeededAttempts : 0;
        long grossPaise = succCount * amountPaise;

        String orderStatus = (String) order.get("status");
        List<Map<String, Object>> invariants = new ArrayList<>();
        String verdict = "RUNNING";

        if ("SETTLE_FAILURE".equals(scenarioType)) {
            if ("FAILED".equals(orderStatus) && succCount == 0) {
                verdict = "PASSED";
                invariants.add(Map.of("name", "Authoritative Failure Handled", "passed", true, "detail", "Order reached FAILED; 0 successful collections"));
            } else if ("PAID".equals(orderStatus)) {
                verdict = "FAILED";
            }
        } else if ("IDEMPOTENT_RETRY".equals(scenarioType)) {
            boolean oneAttempt = attemptCount != null && attemptCount == 1;
            if ("PAID".equals(orderStatus) && oneAttempt && succCount == 1) {
                verdict = "PASSED";
            } else if ("FAILED".equals(orderStatus)) {
                verdict = "FAILED";
            }
            invariants.add(Map.of("name", "3 Submissions -> 1 Persisted Attempt", "passed", oneAttempt && succCount == 1, "detail", "persistedAttempts=" + attemptCount + ", succeeded=" + succCount));
        } else {
            if ("PAID".equals(orderStatus) && succCount == 1) verdict = "PASSED";
            else if ("FAILED".equals(orderStatus)) verdict = "FAILED";
            invariants.add(Map.of("name", "Single Authoritative Collection", "passed", "PAID".equals(orderStatus) && succCount == 1, "detail", "successfulAttempts=" + succCount));
        }

        if ("RUNNING".equals(verdict) && Instant.now().isAfter(createdAt.plusSeconds(60))) {
            verdict = "TIMED_OUT";
        }

        if (!"RUNNING".equals(verdict) && "RUNNING".equals(run.get("verdict"))) {
            jdbcTemplate.update(
                    "UPDATE reliability_lab_runs SET verdict = ?, completed_at = NOW() WHERE id = ?",
                    verdict, runId);
        }

        List<Map<String, Object>> riskRows = jdbcTemplate.queryForList(
                "SELECT assessment_status, risk_band, risk_score, model_version, assessed_at " +
                        "FROM risk_assessments WHERE payment_attempt_id = ? LIMIT 1",
                attemptId);

        List<Map<String, Object>> timeline = new ArrayList<>();
        timeline.add(Map.of("event", "Order Created", "timestamp", order.get("created_at").toString(), "status", "COMPLETED"));
        timeline.add(Map.of("event", "Attempt Initiated (" + attempt.get("simulate_mode") + ")", "timestamp", attempt.get("created_at").toString(), "status", "COMPLETED"));
        if (!riskRows.isEmpty()) {
            timeline.add(Map.of("event", "Advisory Risk Assessment (" + riskRows.get(0).get("assessment_status") + ")", "timestamp", riskRows.get(0).get("assessed_at").toString(), "status", "COMPLETED"));
        }
        if ("PAID".equals(orderStatus) || "FAILED".equals(orderStatus)) {
            timeline.add(Map.of("event", "Authoritative Settlement (" + orderStatus + ")", "timestamp", order.get("updated_at").toString(), "status", orderStatus));
        }

        Map<String, Object> financialSummary = new LinkedHashMap<>();
        financialSummary.put("intendedPaise", amountPaise);
        financialSummary.put("grossPaise", grossPaise);
        financialSummary.put("refundedPaise", 0L);
        financialSummary.put("netPaise", grossPaise);
        financialSummary.put("expectedNetPaise", "FAILED".equals(orderStatus) ? 0L : amountPaise);
        financialSummary.put("persistedAttemptCount", attemptCount != null ? attemptCount : 0);
        financialSummary.put("successfulAttemptCount", succCount);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("runId", runId);
        body.put("scenarioType", scenarioType);
        body.put("verdict", verdict);
        body.put("orderId", orderId);
        body.put("paymentAttemptId", attemptId);
        body.put("provider", run.get("provider"));
        body.put("financialStatus", orderStatus);
        body.put("financialSummary", financialSummary);
        body.put("invariants", invariants);
        body.put("riskAssessment", riskRows.isEmpty() ? null : riskRows.get(0));
        body.put("timeline", timeline);
        return ResponseEntity.ok(body);
    }
}
