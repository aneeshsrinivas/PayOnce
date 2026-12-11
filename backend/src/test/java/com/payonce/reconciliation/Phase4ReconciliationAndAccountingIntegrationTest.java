package com.payonce.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonce.attempts.PaymentAttemptService;
import com.payonce.orders.OrderService;
import com.payonce.processor.PaymentProcessor.NormalizedStatus;
import com.payonce.transitions.PaymentObservation;
import com.payonce.transitions.PaymentObservation.ObservationSource;
import com.payonce.transitions.TransitionEngine;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
class Phase4ReconciliationAndAccountingIntegrationTest {

    @Autowired private OrderService orderService;
    @Autowired private PaymentAttemptService attemptService;
    @Autowired private TransitionEngine transitionEngine;
    @Autowired private OrderFinancialAccountingService accountingService;
    @Autowired private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void resetTestDb() {
        String dbName = jdbcTemplate.queryForObject("SELECT current_database()", String.class);
        assertThat(dbName).isEqualTo("payonce_test");
        jdbcTemplate.execute("TRUNCATE orders, payment_attempts, outbox_tasks, webhook_events, reconciliation_alerts, refunds, transition_logs, financial_reconciliation_checks, financial_reconciliation_findings, order_financial_summaries CASCADE");
    }

    @Test
    void orderFinancialAccountingComputesNormalDuplicateAndRefundedSummaries() {
        var order = orderService.createOrGetOrder("stall-4-acc", 10000, "4-acc-" + UUID.randomUUID()).order();
        var att1 = attemptService.initiateAttempt(order.getId(), "att1-" + UUID.randomUUID(), null, "SUCCESS").attempt();
        transitionEngine.applyPaymentObservation(new PaymentObservation(
                "MOCK", order.getId(), att1.getId(), att1.getExternalOperationId(), "ref_1",
                NormalizedStatus.SUCCEEDED, 10000, "INR", ObservationSource.PAYMENT_SUBMISSION, null, Instant.now(), "c1"));

        var s1 = accountingService.computeAndPersist(order.getId());
        assertThat(s1.classification()).isEqualTo("CONSISTENT");
        assertThat(s1.grossCollectedPaise()).isEqualTo(10000L);
        assertThat(s1.netCollectedPaise()).isEqualTo(10000L);

        UUID att2Id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO payment_attempts (id, order_id, idempotency_key, external_operation_id, processor_ref, amount_paise, status, simulate_mode) VALUES (?, ?, ?, ?, 'ref_2', 10000, 'SUCCEEDED', 'SUCCESS')",
                att2Id, order.getId(), "k2", "op_2");
        transitionEngine.applyPaymentObservation(new PaymentObservation(
                "MOCK", order.getId(), att2Id, "op_2", "ref_2",
                NormalizedStatus.SUCCEEDED, 10000, "INR", ObservationSource.WEBHOOK, "ev_2", Instant.now(), "c2"));

        var s2 = accountingService.computeAndPersist(order.getId());
        assertThat(s2.classification()).isEqualTo("REFUND_OUTSTANDING");
        assertThat(s2.grossCollectedPaise()).isEqualTo(20000L);

        jdbcTemplate.update("UPDATE refunds SET status = 'SUCCEEDED' WHERE order_id = ?", order.getId());
        var s3 = accountingService.computeAndPersist(order.getId());
        assertThat(s3.classification()).isEqualTo("CONSISTENT");
        assertThat(s3.refundedPaise()).isEqualTo(10000L);
        assertThat(s3.netCollectedPaise()).isEqualTo(10000L);
    }

    @Test
    void orderFinancialAccountingClassifiesIncompleteEvidence() {
        var order = orderService.createOrGetOrder("stall-4-inc", 10000, "4-inc-" + UUID.randomUUID()).order();
        attemptService.initiateAttempt(order.getId(), "att1-" + UUID.randomUUID(), null, "PENDING");
        jdbcTemplate.update("UPDATE orders SET status = 'PENDING' WHERE id = ?", order.getId());

        var s = accountingService.computeAndPersist(order.getId());
        assertThat(s.classification()).isEqualTo("EVIDENCE_INCOMPLETE");
    }

    @Test
    void orderWithOpenProcessorNotFoundFindingIsNeverConsistent() {
        var order = orderService.createOrGetOrder("stall-4-pnf", 10000, "4-pnf-" + UUID.randomUUID()).order();
        var att = attemptService.initiateAttempt(order.getId(), "att1-" + UUID.randomUUID(), null, "SUCCESS").attempt();
        transitionEngine.applyPaymentObservation(new PaymentObservation(
                "MOCK", order.getId(), att.getId(), att.getExternalOperationId(), "ref_1",
                NormalizedStatus.SUCCEEDED, 10000, "INR", ObservationSource.PAYMENT_SUBMISSION, null, Instant.now(), "c1"));

        jdbcTemplate.update("""
                INSERT INTO financial_reconciliation_findings (id, entity_type, entity_id, order_id, classification, severity, status, evidence_summary)
                VALUES (?, 'PAYMENT', ?, ?, 'PROCESSOR_NOT_FOUND_REVIEW', 'HIGH', 'OPEN', 'HTTP_404')
                """, UUID.randomUUID(), att.getId().toString(), order.getId());

        var s = accountingService.computeAndPersist(order.getId());
        assertThat(s.classification()).isEqualTo("EVIDENCE_INCOMPLETE");
        assertThat(s.classification()).isNotEqualTo("CONSISTENT");
    }
}
