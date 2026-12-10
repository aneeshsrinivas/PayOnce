package com.payonce.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonce.attempts.PaymentAttemptService;
import com.payonce.orders.OrderService;
import com.payonce.refunds.RefundService;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
class ReconciliationAndRefundIntegrationTest {

    @Autowired
    private OrderService orderService;

    @Autowired
    private PaymentAttemptService attemptService;

    @Autowired
    private ReconciliationWorker reconciliationWorker;

    @Autowired
    private RefundService refundService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void verifyTestDb() {
        String dbName = jdbcTemplate.queryForObject("SELECT current_database()", String.class);
        assertThat(dbName).isEqualTo("payonce_test");
    }

    @Test
    void expiredUnresolvedOrderMovesToNeedsReconciliationAndEscalatesAt60m() {
        var order = orderService.createOrGetOrder("stall-rec", 5000, "rec-" + UUID.randomUUID()).order();
        attemptService.initiateAttempt(order.getId(), "att-" + UUID.randomUUID(), null, "PENDING");

        // Simulate 20 minutes passing (> 15m checkout expiry)
        reconciliationWorker.reconcileAt(Instant.now().plus(20, ChronoUnit.MINUTES));
        var after15m = orderService.getOrder(order.getId());
        assertThat(after15m.getStatus()).isEqualTo("NEEDS_RECONCILIATION");

        // Simulate 65 minutes passing (> 60m escalation threshold)
        reconciliationWorker.reconcileAt(Instant.now().plus(65, ChronoUnit.MINUTES));
        Integer alerts = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM reconciliation_alerts WHERE order_id = ? AND alert_type = 'UNRESOLVED_60M'",
                Integer.class, order.getId());
        assertThat(alerts).isEqualTo(1);
    }

    @Test
    void correctiveRefundIsCreatedOncePerDuplicatePayment() {
        var order = orderService.createOrGetOrder("stall-ref", 8000, "ref-" + UUID.randomUUID()).order();
        var att1 = attemptService.initiateAttempt(order.getId(), "att1-" + UUID.randomUUID(), null, "SUCCESS").attempt();
        jdbcTemplate.update("UPDATE payment_attempts SET status = 'SUCCEEDED', processor_ref = 'ref_acc' WHERE id = ?", att1.getId());
        jdbcTemplate.update("UPDATE orders SET status = 'PAID', accepted_attempt_id = ? WHERE id = ?", att1.getId(), order.getId());

        UUID att2Id = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO payment_attempts (id, order_id, idempotency_key, external_operation_id, processor_ref, amount_paise, status, simulate_mode) VALUES (?, ?, ?, ?, 'ref_dup', 8000, 'SUCCEEDED', 'SUCCESS')",
                att2Id, order.getId(), "k2-" + UUID.randomUUID(), "op_dup_" + UUID.randomUUID());

        UUID r1 = refundService.createCorrectiveRefundIfAbsent(order.getId(), att2Id, 8000);
        UUID r2 = refundService.createCorrectiveRefundIfAbsent(order.getId(), att2Id, 8000);
        assertThat(r1).isEqualTo(r2);

        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM refunds WHERE payment_attempt_id = ?", Integer.class, att2Id);
        assertThat(count).isEqualTo(1);
    }
}
