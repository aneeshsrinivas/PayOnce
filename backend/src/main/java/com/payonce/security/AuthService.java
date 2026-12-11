package com.payonce.security;

import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AuthService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final JdbcTemplate jdbc;
    private final TransactionTemplate txTemplate;
    private final JwtService jwtService;
    private final SecurityAuditLogger auditLogger;
    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder(10);
    private final long refreshTtlSeconds;

    public AuthService(
            JdbcTemplate jdbc,
            TransactionTemplate txTemplate,
            JwtService jwtService,
            SecurityAuditLogger auditLogger,
            @Value("${payonce.security.refresh-token-ttl-seconds:604800}") long refreshTtlSeconds) {
        this.jdbc = jdbc;
        this.txTemplate = txTemplate;
        this.jwtService = jwtService;
        this.auditLogger = auditLogger;
        this.refreshTtlSeconds = refreshTtlSeconds;
    }

    public record AuthTokens(
            String accessToken,
            String refreshToken,
            String tokenType,
            long expiresInSeconds,
            UUID userId,
            UUID merchantId,
            String role,
            String email) {}

    public record UserProfile(UUID userId, String email, String role, UUID merchantId, String merchantName) {}

    public AuthTokens register(String rawEmail, String rawPassword, String merchantName) {
        String email = normalizeEmail(rawEmail);
        String hash = passwordEncoder.encode(rawPassword);
        UUID merchantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        try {
            txTemplate.executeWithoutResult(status -> {
                jdbc.update("INSERT INTO merchants (id, name, status) VALUES (?, ?, 'ACTIVE')",
                        merchantId, merchantName.trim());
                jdbc.update("""
                        INSERT INTO users (id, email, password_hash, role, merchant_id, status)
                        VALUES (?, ?, ?, 'MERCHANT', ?, 'ACTIVE')
                        """, userId, email, hash, merchantId);
            });
        } catch (DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Account already exists");
        }
        String access = jwtService.issueAccessToken(userId, merchantId, "MERCHANT", email);
        String refresh = issueRefreshToken(userId, UUID.randomUUID());
        auditLogger.logEvent("REGISTER_SUCCESS", userId.toString(), merchantId.toString(), "role=MERCHANT");
        return new AuthTokens(access, refresh, "Bearer", jwtService.getAccessTtlSeconds(), userId, merchantId, "MERCHANT", email);
    }

    public AuthTokens login(String rawEmail, String rawPassword) {
        String email = normalizeEmail(rawEmail);
        var rows = jdbc.queryForList("""
                SELECT id, email, password_hash, role, merchant_id, status
                FROM users WHERE email = ?
                """, email);
        if (rows.isEmpty()) {
            auditLogger.logEvent("LOGIN_FAILURE", "unknown", "none", "reason=invalid_credentials");
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid credentials");
        }
        Map<String, Object> u = rows.getFirst();
        if (!"ACTIVE".equals(u.get("status"))) {
            auditLogger.logEvent("LOGIN_FAILURE", u.get("id").toString(), u.get("merchant_id").toString(), "reason=disabled");
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid credentials");
        }
        if (!passwordEncoder.matches(rawPassword, (String) u.get("password_hash"))) {
            auditLogger.logEvent("LOGIN_FAILURE", u.get("id").toString(), u.get("merchant_id").toString(), "reason=bad_password");
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid credentials");
        }
        UUID userId = (UUID) u.get("id");
        UUID merchantId = (UUID) u.get("merchant_id");
        String role = (String) u.get("role");
        String access = jwtService.issueAccessToken(userId, merchantId, role, email);
        String refresh = issueRefreshToken(userId, UUID.randomUUID());
        auditLogger.logEvent("LOGIN_SUCCESS", userId.toString(), merchantId.toString(), "role=" + role);
        return new AuthTokens(access, refresh, "Bearer", jwtService.getAccessTtlSeconds(), userId, merchantId, role, email);
    }

    public AuthTokens refresh(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid refresh token");
        }
        String hash = CheckoutTokenService.sha256Hex(rawRefreshToken);
        AuthTokens result = txTemplate.execute(status -> {
            var rows = jdbc.queryForList("""
                    SELECT rt.id, rt.user_id, rt.family_id, rt.expires_at, rt.revoked_at, rt.replaced_by_id,
                           u.email, u.role, u.merchant_id, u.status AS user_status
                    FROM refresh_tokens rt
                    JOIN users u ON u.id = rt.user_id
                    WHERE rt.token_hash = ?
                    FOR UPDATE
                    """, hash);
            if (rows.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid refresh token");
            }
            Map<String, Object> r = rows.getFirst();
            UUID tokenId = (UUID) r.get("id");
            UUID userId = (UUID) r.get("user_id");
            UUID familyId = (UUID) r.get("family_id");
            UUID merchantId = (UUID) r.get("merchant_id");
            String role = (String) r.get("role");
            String email = (String) r.get("email");
            Instant expiresAt = ((Timestamp) r.get("expires_at")).toInstant();

            if (r.get("revoked_at") != null || r.get("replaced_by_id") != null) {
                return null;
            }
            if (expiresAt.isBefore(Instant.now()) || !"ACTIVE".equals(r.get("user_status"))) {
                jdbc.update("UPDATE refresh_tokens SET revoked_at = NOW() WHERE id = ?", tokenId);
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Refresh token expired or account disabled");
            }

            UUID newTokenId = UUID.randomUUID();
            String newRaw = generateRefreshToken();
            String newHash = CheckoutTokenService.sha256Hex(newRaw);
            jdbc.update("INSERT INTO refresh_tokens (id, user_id, family_id, token_hash, expires_at) VALUES (?, ?, ?, ?, ?)",
                    newTokenId, userId, familyId, newHash, Timestamp.from(Instant.now().plusSeconds(refreshTtlSeconds)));
            jdbc.update("UPDATE refresh_tokens SET revoked_at = NOW(), replaced_by_id = ? WHERE id = ?", newTokenId, tokenId);

            String access = jwtService.issueAccessToken(userId, merchantId, role, email);
            return new AuthTokens(access, newRaw, "Bearer", jwtService.getAccessTtlSeconds(), userId, merchantId, role, email);
        });
        if (result == null) {
            jdbc.update("""
                    UPDATE refresh_tokens SET revoked_at = COALESCE(revoked_at, NOW())
                    WHERE family_id = (SELECT family_id FROM refresh_tokens WHERE token_hash = ?)
                    """, hash);
            auditLogger.logEvent("REFRESH_REPLAY", "unknown", "none", "family_revoked");
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Refresh token replay detected");
        }
        return result;
    }

    public void logout(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            return;
        }
        String hash = CheckoutTokenService.sha256Hex(rawRefreshToken);
        var rows = jdbc.queryForList("SELECT user_id, family_id FROM refresh_tokens WHERE token_hash = ?", hash);
        if (!rows.isEmpty()) {
            UUID familyId = (UUID) rows.getFirst().get("family_id");
            UUID userId = (UUID) rows.getFirst().get("user_id");
            jdbc.update("UPDATE refresh_tokens SET revoked_at = COALESCE(revoked_at, NOW()) WHERE family_id = ?", familyId);
            auditLogger.logEvent("LOGOUT", userId.toString(), "none", "family=" + familyId);
        }
    }

    public UserProfile me(UUID userId) {
        var rows = jdbc.queryForList("""
                SELECT u.id, u.email, u.role, u.merchant_id, m.name AS merchant_name
                FROM users u JOIN merchants m ON m.id = u.merchant_id
                WHERE u.id = ? AND u.status = 'ACTIVE'
                """, userId);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "User not found");
        }
        Map<String, Object> r = rows.getFirst();
        return new UserProfile((UUID) r.get("id"), (String) r.get("email"), (String) r.get("role"),
                (UUID) r.get("merchant_id"), (String) r.get("merchant_name"));
    }

    private String issueRefreshToken(UUID userId, UUID familyId) {
        String raw = generateRefreshToken();
        String hash = CheckoutTokenService.sha256Hex(raw);
        jdbc.update("INSERT INTO refresh_tokens (id, user_id, family_id, token_hash, expires_at) VALUES (?, ?, ?, ?, ?)",
                UUID.randomUUID(), userId, familyId, hash, Timestamp.from(Instant.now().plusSeconds(refreshTtlSeconds)));
        return raw;
    }

    private String generateRefreshToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return "rt_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static String normalizeEmail(String email) {
        if (email == null) return "";
        return email.trim().toLowerCase(Locale.ROOT);
    }
}
