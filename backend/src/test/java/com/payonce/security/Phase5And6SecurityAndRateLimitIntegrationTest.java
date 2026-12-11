package com.payonce.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class Phase5And6SecurityAndRateLimitIntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private StringRedisTemplate redis;
    @Autowired private RedisRateLimiterService rateLimiter;

    @BeforeEach
    void cleanRateLimits() {
        var keys = redis.keys("rl:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
    }

    @Test
    void registrationLoginRefreshReplayLogoutAndRbac() throws Exception {
        String email = "m-" + UUID.randomUUID() + "@example.com";
        var regRes = mvc.perform(post("/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"StrongPass123!\",\"merchantName\":\"Stall A\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.refreshToken").isNotEmpty())
                .andReturn();
        JsonNode regJson = mapper.readTree(regRes.getResponse().getContentAsString());
        String access1 = regJson.get("accessToken").asText();
        String refresh1 = regJson.get("refreshToken").asText();

        // Duplicate registration -> 409
        mvc.perform(post("/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"StrongPass123!\",\"merchantName\":\"Stall A\"}"))
                .andExpect(status().isConflict());

        // Merchant cannot access admin endpoint -> 403
        mvc.perform(get("/v1/admin/overview").header("Authorization", "Bearer " + access1))
                .andExpect(status().isForbidden());

        // Refresh rotation succeeds
        var refRes = mvc.perform(post("/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + refresh1 + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.refreshToken").isNotEmpty())
                .andReturn();
        String refresh2 = mapper.readTree(refRes.getResponse().getContentAsString()).get("refreshToken").asText();

        // Replay of refresh1 -> 401 and revokes family
        mvc.perform(post("/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + refresh1 + "\"}"))
                .andExpect(status().isUnauthorized());

        // refresh2 is now also revoked due to family revocation
        mvc.perform(post("/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + refresh2 + "\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void crossMerchantIsolationAndScopedCheckout() throws Exception {
        String emailA = "a-" + UUID.randomUUID() + "@example.com";
        String emailB = "b-" + UUID.randomUUID() + "@example.com";
        String tokA = mapper.readTree(mvc.perform(post("/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + emailA + "\",\"password\":\"StrongPass123!\",\"merchantName\":\"Merchant A\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).get("accessToken").asText();
        String tokB = mapper.readTree(mvc.perform(post("/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + emailB + "\",\"password\":\"StrongPass123!\",\"merchantName\":\"Merchant B\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).get("accessToken").asText();

        // Merchant A creates order
        var ordRes = mvc.perform(post("/v1/orders")
                        .header("Authorization", "Bearer " + tokA)
                        .header("Idempotency-Key", "ord-a-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"stallId\":\"stall-a\",\"amountPaise\":10000}"))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode ordJson = mapper.readTree(ordRes.getResponse().getContentAsString());
        String orderId = ordJson.get("orderId").asText();
        String checkoutToken = ordJson.get("checkoutToken").asText();

        // Merchant B cannot read Merchant A's order -> 404
        mvc.perform(get("/v1/orders/" + orderId).header("Authorization", "Bearer " + tokB))
                .andExpect(status().isNotFound());
        mvc.perform(get("/v1/merchant/orders/" + orderId).header("Authorization", "Bearer " + tokB))
                .andExpect(status().isNotFound());

        // Customer without checkout token -> 401; with valid checkout token -> 200
        mvc.perform(get("/v1/orders/" + orderId)).andExpect(status().isUnauthorized());
        mvc.perform(get("/v1/orders/" + orderId).header("X-Checkout-Token", checkoutToken))
                .andExpect(status().isOk());

        // API key lifecycle
        var keyRes = mvc.perform(post("/v1/merchant/api-keys")
                        .header("Authorization", "Bearer " + tokA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scopes\":\"orders:read\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode keyJson = mapper.readTree(keyRes.getResponse().getContentAsString());
        String fullKey = keyJson.get("fullKey").asText();
        String keyId = keyJson.get("id").asText();

        mvc.perform(get("/v1/merchant/orders").header("X-API-Key", fullKey)).andExpect(status().isOk());
        mvc.perform(delete("/v1/merchant/api-keys/" + keyId).header("Authorization", "Bearer " + tokA))
                .andExpect(status().isOk());
        mvc.perform(get("/v1/merchant/orders").header("X-API-Key", fullKey)).andExpect(status().isUnauthorized());
    }

    @Test
    void distributedRateLimiterEnforcesAtomicBurstAcrossTwoInstances() throws Exception {
        RedisRateLimiterService instance1 = new RedisRateLimiterService(redis);
        RedisRateLimiterService instance2 = new RedisRateLimiterService(redis);
        String key = "burst-" + UUID.randomUUID();
        var pool = Executors.newFixedThreadPool(8);
        List<Callable<Boolean>> tasks = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            final int idx = i;
            tasks.add(() -> (idx % 2 == 0 ? instance1 : instance2).check("test", key, 10).allowed());
        }
        List<Future<Boolean>> futures = pool.invokeAll(tasks);
        int admitted = 0;
        for (var f : futures) {
            if (f.get()) admitted++;
        }
        pool.shutdown();
        assertThat(admitted).isEqualTo(10);
    }

    @Test
    void loginRateLimitReturns429AfterFiveAttempts() throws Exception {
        String email = "rl-" + UUID.randomUUID() + "@example.com";
        for (int i = 0; i < 5; i++) {
            mvc.perform(post("/v1/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"email\":\"" + email + "\",\"password\":\"WrongPass123!\"}"))
                    .andExpect(status().isUnauthorized());
        }
        mvc.perform(post("/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"WrongPass123!\"}"))
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void jwtValidationRejectsExpiredWrongIssuerAudienceTamperedAndMalformed() throws Exception {
        // Expired JWT
        String expired = issueCustomJwt("payonce", "payonce-api", java.time.Instant.now().minusSeconds(60), "MERCHANT", "dev-only-jwt-secret-key-at-least-32-bytes-long-2026");
        mvc.perform(get("/v1/auth/me").header("Authorization", "Bearer " + expired)).andExpect(status().isUnauthorized());

        // Wrong issuer
        String wrongIss = issueCustomJwt("evil-issuer", "payonce-api", java.time.Instant.now().plusSeconds(300), "MERCHANT", "dev-only-jwt-secret-key-at-least-32-bytes-long-2026");
        mvc.perform(get("/v1/auth/me").header("Authorization", "Bearer " + wrongIss)).andExpect(status().isUnauthorized());

        // Wrong audience
        String wrongAud = issueCustomJwt("payonce", "other-api", java.time.Instant.now().plusSeconds(300), "MERCHANT", "dev-only-jwt-secret-key-at-least-32-bytes-long-2026");
        mvc.perform(get("/v1/auth/me").header("Authorization", "Bearer " + wrongAud)).andExpect(status().isUnauthorized());

        // Invalid signature
        String badSig = issueCustomJwt("payonce", "payonce-api", java.time.Instant.now().plusSeconds(300), "ADMIN", "wrong-secret-key-that-is-at-least-32-bytes-long-9999");
        mvc.perform(get("/v1/auth/me").header("Authorization", "Bearer " + badSig)).andExpect(status().isUnauthorized());

        // Malformed
        mvc.perform(get("/v1/auth/me").header("Authorization", "Bearer not.a.jwt")).andExpect(status().isUnauthorized());
    }

    @Test
    void concurrentRefreshLogoutAndDisabledAccount() throws Exception {
        String email = "conc-" + UUID.randomUUID() + "@example.com";
        var reg = mapper.readTree(mvc.perform(post("/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"StrongPass123!\",\"merchantName\":\"Stall C\",\"role\":\"ADMIN\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("MERCHANT"))
                .andExpect(jsonPath("$.passwordHash").doesNotExist())
                .andReturn().getResponse().getContentAsString());
        String refresh = reg.get("refreshToken").asText();

        // Concurrent refresh: at most 1 succeeds
        var pool = Executors.newFixedThreadPool(2);
        List<Callable<Integer>> calls = List.of(
                () -> mvc.perform(post("/v1/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + refresh + "\"}")).andReturn().getResponse().getStatus(),
                () -> mvc.perform(post("/v1/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + refresh + "\"}")).andReturn().getResponse().getStatus()
        );
        var results = pool.invokeAll(calls);
        pool.shutdown();
        int s1 = results.get(0).get();
        int s2 = results.get(1).get();
        assertThat(List.of(s1, s2)).containsExactlyInAnyOrder(200, 401);

        // Logout revokes session
        var login = mapper.readTree(mvc.perform(post("/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"StrongPass123!\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        String rt2 = login.get("refreshToken").asText();
        mvc.perform(post("/v1/auth/logout").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + rt2 + "\"}"))
                .andExpect(status().isOk());
        mvc.perform(post("/v1/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + rt2 + "\"}"))
                .andExpect(status().isUnauthorized());

        // Disabled account cannot login
        jdbc.update("UPDATE users SET status = 'DISABLED' WHERE email = ?", email);
        mvc.perform(post("/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"StrongPass123!\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void fortyConcurrentRequestsObeyTokenBucketAndIsolateTenants() throws Exception {
        RedisRateLimiterService i1 = new RedisRateLimiterService(redis);
        RedisRateLimiterService i2 = new RedisRateLimiterService(redis);
        String keyA = "burst40-" + UUID.randomUUID();
        String keyB = "burst40-other-" + UUID.randomUUID();
        var pool = Executors.newFixedThreadPool(10);
        List<Callable<Boolean>> tasks = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            final int idx = i;
            tasks.add(() -> (idx % 2 == 0 ? i1 : i2).check("test40", keyA, 10).allowed());
        }
        int admitted = 0;
        for (var f : pool.invokeAll(tasks)) {
            if (f.get()) admitted++;
        }
        pool.shutdown();
        assertThat(admitted).isEqualTo(10);
        // Tenant B is unaffected
        assertThat(i1.check("test40", keyB, 10).allowed()).isTrue();
    }

    private String issueCustomJwt(String issuer, String audience, java.time.Instant exp, String role, String secret) {
        var key = new javax.crypto.spec.SecretKeySpec(secret.getBytes(java.nio.charset.StandardCharsets.UTF_8), "HmacSHA256");
        var encoder = new org.springframework.security.oauth2.jwt.NimbusJwtEncoder(new com.nimbusds.jose.jwk.source.ImmutableSecret<>(key));
        var claims = org.springframework.security.oauth2.jwt.JwtClaimsSet.builder()
                .issuer(issuer)
                .audience(List.of(audience))
                .issuedAt(exp.minusSeconds(300))
                .expiresAt(exp)
                .subject(UUID.randomUUID().toString())
                .claim("merchant_id", UUID.randomUUID().toString())
                .claim("role", role)
                .claim("token_type", "access")
                .build();
        return encoder.encode(org.springframework.security.oauth2.jwt.JwtEncoderParameters.from(
                org.springframework.security.oauth2.jwt.JwsHeader.with(org.springframework.security.oauth2.jose.jws.MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }
}
