package com.payonce.attempts;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonce.orders.OrderService;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
class PaymentAttemptPatch01IntegrationTest {

    @Autowired
    private OrderService orderService;

    @Autowired
    private PaymentAttemptService attemptService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void verifyTestDb() {
        String dbName = jdbcTemplate.queryForObject("SELECT current_database()", String.class);
        assertThat(dbName).isEqualTo("payonce_test");
    }

    @Test
    void fraudHoldCommitsDurablyWithZeroOutboxTasksAndBlocksRetry() {
        var order = orderService.createOrGetOrder("stall-hold", 5000, "hold-" + UUID.randomUUID()).order();
        var res = attemptService.initiateAttempt(order.getId(), "att-" + UUID.randomUUID(), "suspect_vpa", "SUCCESS");
        assertThat(res.type()).isEqualTo(PaymentAttemptService.OutcomeType.HELD);

        String dbStatus = jdbcTemplate.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, order.getId());
        assertThat(dbStatus).isEqualTo("HELD");

        Integer outboxCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM outbox_tasks WHERE payload::text LIKE ?", Integer.class, "%" + order.getId() + "%");
        assertThat(outboxCount).isZero();

        var retry = attemptService.initiateAttempt(order.getId(), "att-" + UUID.randomUUID(), "normal_vpa", "SUCCESS");
        assertThat(retry.type()).isEqualTo(PaymentAttemptService.OutcomeType.CONFLICT);
    }

    @Test
    void expiredOrdersRejectInitiationAndRetries() {
        var order = orderService.createOrGetOrder("stall-exp", 5000, "exp-" + UUID.randomUUID()).order();
        jdbcTemplate.update("UPDATE orders SET expires_at = NOW() - INTERVAL '1 minute', status = 'FAILED' WHERE id = ?", order.getId());

        var res = attemptService.initiateAttempt(order.getId(), "att-" + UUID.randomUUID(), null, "SUCCESS");
        assertThat(res.type()).isEqualTo(PaymentAttemptService.OutcomeType.EXPIRED);

        String dbStatus = jdbcTemplate.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, order.getId());
        assertThat(dbStatus).isEqualTo("EXPIRED");
    }

    @Test
    void attemptIdempotencyKeyRequiresNonBlankAndRejectsConflictingPayload() {
        var order = orderService.createOrGetOrder("stall-idem", 5000, "idem-" + UUID.randomUUID()).order();
        var blank = attemptService.initiateAttempt(order.getId(), "   ", null, "SUCCESS");
        assertThat(blank.type()).isEqualTo(PaymentAttemptService.OutcomeType.BAD_REQUEST);

        String key = "att-idem-" + UUID.randomUUID();
        var first = attemptService.initiateAttempt(order.getId(), key, "payer1", "SUCCESS");
        assertThat(first.type()).isEqualTo(PaymentAttemptService.OutcomeType.CREATED);

        var replay = attemptService.initiateAttempt(order.getId(), key, "payer1", "SUCCESS");
        assertThat(replay.type()).isEqualTo(PaymentAttemptService.OutcomeType.REPLAYED);
        assertThat(replay.attempt().getId()).isEqualTo(first.attempt().getId());

        var conflict = attemptService.initiateAttempt(order.getId(), key, "payer1", "FAILURE");
        assertThat(conflict.type()).isEqualTo(PaymentAttemptService.OutcomeType.UNPROCESSABLE_ENTITY);
    }
}
