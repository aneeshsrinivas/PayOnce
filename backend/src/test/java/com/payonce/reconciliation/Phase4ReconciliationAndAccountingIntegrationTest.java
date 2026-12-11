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
    @Autowired private com.payonce.refunds.RefundService refundService;
    @Autowired private com.payonce.refunds.RefundWorker refundWorker;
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
        jdbcTemplate.update("INSERT INTO financial_reconciliation_checks (entity_type, entity_id, order_id, outcome) VALUES ('PAYMENT', ?, ?, 'CONSISTENT')",
                att1.getId(), order.getId());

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
        jdbcTemplate.update("INSERT INTO financial_reconciliation_checks (entity_type, entity_id, order_id, outcome) VALUES ('PAYMENT', ?, ?, 'CONSISTENT')",
                att2Id, order.getId());
        UUID refId = jdbcTemplate.queryForObject("SELECT id FROM refunds WHERE order_id = ?", UUID.class, order.getId());
        jdbcTemplate.update("INSERT INTO financial_reconciliation_checks (entity_type, entity_id, order_id, outcome) VALUES ('REFUND', ?, ?, 'CONSISTENT')",
                refId, order.getId());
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

    @Test
    void unauditedPaidOrderIsNeverConsistent() {
        var order = orderService.createOrGetOrder("stall-4-unaud", 10000, "4-unaud-" + UUID.randomUUID()).order();
        var att = attemptService.initiateAttempt(order.getId(), "att1-" + UUID.randomUUID(), null, "SUCCESS").attempt();
        transitionEngine.applyPaymentObservation(new PaymentObservation(
                "MOCK", order.getId(), att.getId(), att.getExternalOperationId(), "ref_1",
                NormalizedStatus.SUCCEEDED, 10000, "INR", ObservationSource.PAYMENT_SUBMISSION, null, Instant.now(), "c1"));

        var s = accountingService.computeAndPersist(order.getId());
        assertThat(s.classification()).isEqualTo("EVIDENCE_INCOMPLETE");
    }

    @Test
    void partiallyAuditedOrderIsNeverConsistent() {
        var order = orderService.createOrGetOrder("stall-4-part", 10000, "4-part-" + UUID.randomUUID()).order();
        var att1 = attemptService.initiateAttempt(order.getId(), "att1-" + UUID.randomUUID(), null, "SUCCESS").attempt();
        transitionEngine.applyPaymentObservation(new PaymentObservation(
                "MOCK", order.getId(), att1.getId(), att1.getExternalOperationId(), "ref_1",
                NormalizedStatus.SUCCEEDED, 10000, "INR", ObservationSource.PAYMENT_SUBMISSION, null, Instant.now(), "c1"));
        jdbcTemplate.update("INSERT INTO financial_reconciliation_checks (entity_type, entity_id, order_id, outcome) VALUES ('PAYMENT', ?, ?, 'CONSISTENT')",
                att1.getId(), order.getId());

        UUID att2Id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO payment_attempts (id, order_id, idempotency_key, external_operation_id, processor_ref, amount_paise, status, simulate_mode) VALUES (?, ?, ?, ?, 'ref_2', 10000, 'SUCCEEDED', 'SUCCESS')",
                att2Id, order.getId(), "k2", "op_2");
        transitionEngine.applyPaymentObservation(new PaymentObservation(
                "MOCK", order.getId(), att2Id, "op_2", "ref_2",
                NormalizedStatus.SUCCEEDED, 10000, "INR", ObservationSource.WEBHOOK, "ev_2", Instant.now(), "c2"));
        jdbcTemplate.update("UPDATE refunds SET status = 'SUCCEEDED' WHERE order_id = ?", order.getId());

        // Only att1 is audited; att2 and refund are not -> must NOT be CONSISTENT
        var s = accountingService.computeAndPersist(order.getId());
        assertThat(s.classification()).isEqualTo("EVIDENCE_INCOMPLETE");
    }

    @Test
    void discoveryPersistsUnknownProcessorPaymentAndRefundFindingsWithoutDuplicates() {
        String unknownPaymentId = UUID.randomUUID().toString();
        String unknownRefundId = UUID.randomUUID().toString();
        var mockProc = new com.payonce.processor.PaymentProcessor() {
            @Override public ProcessorResponse submitPayment(UUID p, UUID o, long a, String op, String m) { return null; }
            @Override public ProcessorResponse retrievePaymentStatus(UUID p) { return null; }
            @Override public ProcessorResponse submitRefund(UUID r, UUID p, long a, String m) { return null; }
            @Override public ProcessorResponse retrieveRefundStatus(UUID r) { return null; }
            @Override public java.util.Set<Capability> capabilities() { return java.util.Set.of(); }
            @Override public LedgerPage discoverPayments(String cursor, int limit) {
                return new LedgerPage(java.util.List.of(new ProcessorResponse(
                        NormalizedStatus.SUCCEEDED, "MOCK", "op_unk_p", "ref_unk_p", 10000, "INR", "{}", null, unknownPaymentId)), null, false);
            }
            @Override public LedgerPage discoverRefunds(String cursor, int limit) {
                return new LedgerPage(java.util.List.of(new ProcessorResponse(
                        NormalizedStatus.SUCCEEDED, "MOCK", "op_unk_r", "ref_unk_r", 10000, "INR", "{}", unknownRefundId, unknownPaymentId)), null, false);
            }
        };
        var worker = new FinancialReconciliationWorker(jdbcTemplate, mockProc, transitionEngine, accountingService);
        worker.discoverUnknownProcessorTransactions();
        worker.discoverUnknownProcessorTransactions();

        Integer payFindings = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM financial_reconciliation_findings WHERE classification = 'UNKNOWN_PROCESSOR_PAYMENT' AND entity_id = ?",
                Integer.class, unknownPaymentId);
        Integer refFindings = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM financial_reconciliation_findings WHERE classification = 'UNKNOWN_PROCESSOR_REFUND' AND entity_id = ?",
                Integer.class, unknownRefundId);
        Integer payDetections = jdbcTemplate.queryForObject(
                "SELECT detection_count FROM financial_reconciliation_findings WHERE classification = 'UNKNOWN_PROCESSOR_PAYMENT' AND entity_id = ?",
                Integer.class, unknownPaymentId);
        Integer refDetections = jdbcTemplate.queryForObject(
                "SELECT detection_count FROM financial_reconciliation_findings WHERE classification = 'UNKNOWN_PROCESSOR_REFUND' AND entity_id = ?",
                Integer.class, unknownRefundId);
        assertThat(payFindings).isEqualTo(1);
        assertThat(refFindings).isEqualTo(1);
        assertThat(payDetections).isEqualTo(2);
        assertThat(refDetections).isEqualTo(2);
    }

    @Test
    void reconciliationClaimPreventsConcurrentDoubleClaimAndReclaimsExpiredLease() {
        var order = orderService.createOrGetOrder("stall-4-claim", 5000, "4-clm-" + UUID.randomUUID()).order();
        UUID entityId = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO financial_reconciliation_checks (entity_type, entity_id, order_id, outcome) VALUES ('PAYMENT', ?, ?, 'CONSISTENT')", entityId, order.getId());
        var worker = new FinancialReconciliationWorker(jdbcTemplate, null, transitionEngine, accountingService, refundWorker);

        var c1 = worker.claimChecks("rw-1", "PAYMENT", 10).getFirst();
        assertThat(worker.claimChecks("rw-2", "PAYMENT", 10)).isEmpty();

        jdbcTemplate.update("UPDATE financial_reconciliation_checks SET locked_until = NOW() - INTERVAL '5 seconds' WHERE entity_id = ?", entityId);
        var c2 = worker.claimChecks("rw-2", "PAYMENT", 10).getFirst();
        assertThat(c2.fencingToken()).isGreaterThan(c1.fencingToken());

        assertThat(worker.completeCheckFenced("PAYMENT", entityId, "CONSISTENT", "rw-1", c1.fencingToken())).isZero();
        assertThat(worker.completeCheckFenced("PAYMENT", entityId, "CONSISTENT", "rw-2", c2.fencingToken())).isEqualTo(1);
    }

    @Test
    void reconciliationRecoversUnresolvedRefundWhenProcessorSucceeded() {
        var order = orderService.createOrGetOrder("stall-4-refrec", 10000, "4-rr-" + UUID.randomUUID()).order();
        var att1 = attemptService.initiateAttempt(order.getId(), "att1-" + UUID.randomUUID(), null, "SUCCESS").attempt();
        transitionEngine.applyPaymentObservation(new PaymentObservation(
                "MOCK", order.getId(), att1.getId(), att1.getExternalOperationId(), "ref_1",
                NormalizedStatus.SUCCEEDED, 10000, "INR", ObservationSource.PAYMENT_SUBMISSION, null, Instant.now(), "c1"));

        UUID att2Id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO payment_attempts (id, order_id, idempotency_key, external_operation_id, processor_ref, amount_paise, status, simulate_mode) VALUES (?, ?, ?, ?, 'ref_2', 10000, 'SUCCEEDED', 'SUCCESS')",
                att2Id, order.getId(), "k2", "op_2");
        UUID refundId = refundService.createCorrectiveRefundIfAbsent(order.getId(), att2Id, 10000);
        jdbcTemplate.update("UPDATE refunds SET status = 'SUBMITTING', updated_at = NOW() - INTERVAL '60 seconds' WHERE id = ?", refundId);

        var mockProc = new com.payonce.processor.PaymentProcessor() {
            @Override public ProcessorResponse submitPayment(UUID p, UUID o, long a, String op, String m) { return null; }
            @Override public ProcessorResponse retrievePaymentStatus(UUID p) {
                return new ProcessorResponse(NormalizedStatus.SUCCEEDED, "MOCK", "op_1", "ref_1", 10000, "INR", "{}");
            }
            @Override public ProcessorResponse submitRefund(UUID r, UUID p, long a, String m) { return null; }
            @Override public ProcessorResponse retrieveRefundStatus(UUID r) {
                return new ProcessorResponse(NormalizedStatus.SUCCEEDED, "MOCK", "refund_op_" + refundId, "ref_refund_rec",
                        10000, "INR", "{}", refundId.toString(), att2Id.toString());
            }
            @Override public java.util.Set<Capability> capabilities() { return java.util.Set.of(); }
        };
        var worker = new FinancialReconciliationWorker(jdbcTemplate, mockProc, transitionEngine, accountingService, refundWorker);
        worker.audit();

        String refundStatus = jdbcTemplate.queryForObject("SELECT status FROM refunds WHERE id = ?", String.class, refundId);
        String outboxStatus = jdbcTemplate.queryForObject("SELECT status FROM outbox_tasks WHERE aggregate_id = ?", String.class, refundId);
        assertThat(refundStatus).isEqualTo("SUCCEEDED");
        assertThat(outboxStatus).isEqualTo("COMPLETED");
    }

    @Test
    void accountingRejectsStaleOrPartialEntityEvidence() {
        var order = orderService.createOrGetOrder("stall-4-stale", 10000, "4-st-" + UUID.randomUUID()).order();
        var att = attemptService.initiateAttempt(order.getId(), "att-" + UUID.randomUUID(), null, "SUCCESS").attempt();
        transitionEngine.applyPaymentObservation(new PaymentObservation(
                "MOCK", order.getId(), att.getId(), att.getExternalOperationId(), "ref_st",
                NormalizedStatus.SUCCEEDED, 10000, "INR", ObservationSource.PAYMENT_SUBMISSION, null, Instant.now(), "c1"));

        jdbcTemplate.update("""
                INSERT INTO financial_reconciliation_checks (entity_type, entity_id, order_id, outcome, last_checked_at)
                VALUES ('PAYMENT', ?, ?, 'CONSISTENT', NOW() - INTERVAL '25 hours')
                ON CONFLICT (entity_type, entity_id) DO UPDATE SET outcome = 'CONSISTENT', last_checked_at = NOW() - INTERVAL '25 hours'
                """, att.getId(), order.getId());

        var staleSummary = accountingService.computeAndPersist(order.getId());
        assertThat(staleSummary.classification()).isEqualTo("EVIDENCE_INCOMPLETE");

        jdbcTemplate.update(
                "UPDATE financial_reconciliation_checks SET last_checked_at = NOW() WHERE entity_type = 'PAYMENT' AND entity_id = ?",
                att.getId());
        var freshSummary = accountingService.computeAndPersist(order.getId());
        assertThat(freshSummary.classification()).isEqualTo("CONSISTENT");
    }

    @Test
    void discoveryPersistsAndResetsDurableCursor() {
        jdbcTemplate.update("UPDATE reconciliation_discovery_state SET next_cursor = '50' WHERE entity_type = 'PAYMENT'");
        var mockProc = new com.payonce.processor.PaymentProcessor() {
            @Override public ProcessorResponse submitPayment(UUID p, UUID o, long a, String op, String m) { return null; }
            @Override public ProcessorResponse retrievePaymentStatus(UUID p) { return null; }
            @Override public ProcessorResponse submitRefund(UUID r, UUID p, long a, String m) { return null; }
            @Override public ProcessorResponse retrieveRefundStatus(UUID r) { return null; }
            @Override public java.util.Set<Capability> capabilities() { return java.util.Set.of(); }
            @Override public LedgerPage discoverPayments(String cursor, int limit) {
                assertThat(cursor).isEqualTo("50");
                return new LedgerPage(java.util.List.of(), "50", false);
            }
            @Override public LedgerPage discoverRefunds(String cursor, int limit) {
                return new LedgerPage(java.util.List.of(), "0", false);
            }
        };
        var worker = new FinancialReconciliationWorker(jdbcTemplate, mockProc, transitionEngine, accountingService);
        worker.discoverUnknownProcessorTransactions();
        String resetCursor = jdbcTemplate.queryForObject(
                "SELECT next_cursor FROM reconciliation_discovery_state WHERE entity_type = 'PAYMENT'", String.class);
        assertThat(resetCursor).isEqualTo("0");
    }

    @Test
    void expiredCheckClaimIsRejectedWithoutReclaim() {
        UUID entityId = UUID.randomUUID();
        var order = orderService.createOrGetOrder("stall-exp", 10000, "exp-" + UUID.randomUUID()).order();
        jdbcTemplate.update("INSERT INTO financial_reconciliation_checks (entity_type, entity_id, order_id, outcome, last_checked_at) VALUES ('PAYMENT', ?, ?, 'PENDING', NOW() - INTERVAL '1 hour')",
                entityId, order.getId());
        var worker = new FinancialReconciliationWorker(jdbcTemplate, null, transitionEngine, accountingService);
        var claims = worker.claimChecks("rw-exp", "PAYMENT", 1);
        assertThat(claims).hasSize(1);
        jdbcTemplate.update("UPDATE financial_reconciliation_checks SET locked_until = NOW() - INTERVAL '1 second' WHERE entity_type = 'PAYMENT' AND entity_id = ?", entityId);
        int updated = worker.completeCheckFenced("PAYMENT", entityId, "CONSISTENT", "rw-exp", claims.getFirst().fencingToken());
        assertThat(updated).isZero();
    }

    @Test
    void targetedRefundClaimDoesNotStealActiveUnexpiredClaim() {
        UUID refundId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO outbox_tasks (id, aggregate_type, aggregate_id, task_type, payload, status, locked_by, locked_until, fencing_token)
                VALUES (?, 'REFUND', ?, 'EXECUTE_REFUND', '{}'::jsonb, 'PENDING', 'other-worker', NOW() + INTERVAL '30 seconds', 1)
                """, taskId, refundId);
        assertThat(refundWorker.claimRefundTaskById("recon-worker", refundId)).isEmpty();
    }
}
