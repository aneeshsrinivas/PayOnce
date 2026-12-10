package com.payonce.orders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.payonce.transitions.TransitionEngine;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.server.ResponseStatusException;

@SpringBootTest
@ActiveProfiles("test")
class OrderReliabilityIntegrationTest {

    @Autowired
    private OrderService orderService;

    @Autowired
    private TransitionEngine transitionEngine;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void verifyIsolatedTestDatabase() {
        String dbName = jdbcTemplate.queryForObject("SELECT current_database()", String.class);
        assertThat(dbName)
                .as("Integration tests must ONLY run against payonce_test, never payonce")
                .isEqualTo("payonce_test");
    }

    @Test
    void orderAmountBoundariesAndIdempotentReplay() {
        assertThatThrownBy(() -> orderService.createOrGetOrder("stall-1", 1999, "k-min-" + UUID.randomUUID()))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("400");
        assertThatThrownBy(() -> orderService.createOrGetOrder("stall-1", 200001, "k-max-" + UUID.randomUUID()))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("400");

        String key = "idem-key-" + UUID.randomUUID();
        var first = orderService.createOrGetOrder("stall-1", 2000, key);
        assertThat(first.created()).isTrue();

        var replay1 = orderService.createOrGetOrder("stall-1", 2000, key);
        var replay2 = orderService.createOrGetOrder("stall-1", 2000, key);
        assertThat(replay1.created()).isFalse();
        assertThat(replay2.created()).isFalse();
        assertThat(replay1.order().getId()).isEqualTo(first.order().getId());
        assertThat(replay2.order().getId()).isEqualTo(first.order().getId());

        assertThatThrownBy(() -> orderService.createOrGetOrder("stall-1", 6000, key))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("422");
    }

    @Test
    void concurrentOrderCreationWithSameIdempotencyKeyProducesOneOrder() throws Exception {
        String key = "concurrent-" + UUID.randomUUID();
        int threads = 8;
        try (var pool = Executors.newFixedThreadPool(threads)) {
            List<Callable<UUID>> tasks = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                tasks.add(() -> orderService.createOrGetOrder("stall-conc", 5000, key).order().getId());
            }
            List<Future<UUID>> futures = pool.invokeAll(tasks);
            UUID expected = futures.get(0).get();
            for (Future<UUID> f : futures) {
                assertThat(f.get()).isEqualTo(expected);
            }
        }
    }

    @Test
    void transitionEngineEnforcesStateMachine() {
        String key = "idem-key-" + UUID.randomUUID();
        var created = orderService.createOrGetOrder("stall-2", 10000, key).order();
        var pending = transitionEngine.transition(created.getId(), "PENDING");
        assertThat(pending.getStatus()).isEqualTo("PENDING");

        var paid = transitionEngine.transition(created.getId(), "PAID");
        assertThat(paid.getStatus()).isEqualTo("PAID");

        assertThatThrownBy(() -> transitionEngine.transition(created.getId(), "FAILED"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("409");
    }
}
