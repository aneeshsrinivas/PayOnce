package com.payonce.lab;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.payonce.security.JwtService;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class Phase11ReliabilityLabIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void labEnforcesAuthValidationAndMerchantIsolation() throws Exception {
        mockMvc.perform(get("/v1/merchant/lab/scenarios")).andExpect(status().isUnauthorized());

        UUID m1 = UUID.randomUUID();
        UUID m2 = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO merchants (id, name, status) VALUES (?, 'Lab M1', 'ACTIVE')", m1);
        jdbcTemplate.update("INSERT INTO merchants (id, name, status) VALUES (?, 'Lab M2', 'ACTIVE')", m2);
        String t1 = jwtService.issueAccessToken(UUID.randomUUID(), m1, "MERCHANT", "lab1@example.com");
        String t2 = jwtService.issueAccessToken(UUID.randomUUID(), m2, "MERCHANT", "lab2@example.com");

        mockMvc.perform(get("/v1/merchant/lab/scenarios").header("Authorization", "Bearer " + t1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sandboxNotice").value("SANDBOX SIMULATION — NO REAL MONEY"))
                .andExpect(jsonPath("$.scenarios").isArray());

        mockMvc.perform(post("/v1/merchant/lab/runs")
                        .header("Authorization", "Bearer " + t1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scenarioType\":\"INVALID_SCENARIO\",\"amountPaise\":25000}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/v1/merchant/lab/runs")
                        .header("Authorization", "Bearer " + t1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scenarioType\":\"NORMAL_PAYMENT\",\"amountPaise\":100}"))
                .andExpect(status().isBadRequest());

        String body = mockMvc.perform(post("/v1/merchant/lab/runs")
                        .header("Authorization", "Bearer " + t1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scenarioType\":\"NORMAL_PAYMENT\",\"amountPaise\":25000}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.runId").exists())
                .andReturn().getResponse().getContentAsString();

        String runId = new com.fasterxml.jackson.databind.ObjectMapper().readTree(body).get("runId").asText();

        mockMvc.perform(get("/v1/merchant/lab/runs/" + runId).header("Authorization", "Bearer " + t1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.timeline").isArray());

        mockMvc.perform(get("/v1/merchant/lab/runs/" + runId).header("Authorization", "Bearer " + t2))
                .andExpect(status().isNotFound());
    }
}
