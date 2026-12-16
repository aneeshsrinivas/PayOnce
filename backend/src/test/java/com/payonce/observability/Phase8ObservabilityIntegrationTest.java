package com.payonce.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = "management.endpoints.web.exposure.include=health,info,metrics,prometheus")
@AutoConfigureMockMvc
@org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability
@ActiveProfiles("test")
class Phase8ObservabilityIntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private PayOnceMetrics metrics;

    @Test
    void correlationIdIsGeneratedValidatedAndReturned() throws Exception {
        var res1 = mvc.perform(get("/v1/health"))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Correlation-ID"))
                .andReturn();
        assertThat(res1.getResponse().getHeader("X-Correlation-ID")).isNotBlank();

        // Valid incoming correlation ID is preserved
        mvc.perform(get("/v1/health").header("X-Correlation-ID", "req-abc-123"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Correlation-ID", "req-abc-123"));

        // Malformed/injection correlation ID is replaced
        var resBad = mvc.perform(get("/v1/health").header("X-Correlation-ID", "bad\ninjection"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(resBad.getResponse().getHeader("X-Correlation-ID")).doesNotContain("\n");
    }

    @Test
    void prometheusEndpointRequiresMonitoringTokenAndBoundsCardinality() throws Exception {
        mvc.perform(get("/actuator/prometheus")).andExpect(status().isUnauthorized());

        metrics.recordAttemptInitiated("SUCCESS");
        metrics.recordAttemptInitiated("arbitrary-user-id-12345");
        var prom = mvc.perform(get("/actuator/prometheus")
                        .header("X-Prometheus-Token", "dev-prometheus-scrape-token"))
                .andExpect(status().isOk())
                .andReturn();
        String body = prom.getResponse().getContentAsString();
        assertThat(body).contains("payonce_payments_attempts_initiated_total");
        assertThat(body).doesNotContain("arbitrary-user-id-12345");

        mvc.perform(get("/actuator/env")).andExpect(status().isUnauthorized());
    }
}
