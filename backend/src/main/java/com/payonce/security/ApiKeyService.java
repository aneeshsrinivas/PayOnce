package com.payonce.security;

import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class ApiKeyService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final JdbcTemplate jdbc;
    private final SecurityAuditLogger auditLogger;

    public ApiKeyService(JdbcTemplate jdbc, SecurityAuditLogger auditLogger) {
        this.jdbc = jdbc;
        this.auditLogger = auditLogger;
    }

    public record CreatedApiKey(UUID id, String keyPrefix, String fullKey, String scopes, Instant expiresAt) {}

    public record ApiKeySummary(UUID id, String keyPrefix, String scopes, String status, Instant expiresAt, Instant lastUsedAt, Instant createdAt) {}

    public record ApiKeyPrincipal(UUID keyId, UUID merchantId, String scopes) {}

    public CreatedApiKey createKey(UUID merchantId, String scopes, Instant expiresAt) {
        byte[] prefixBytes = new byte[6];
        byte[] secretBytes = new byte[24];
        RANDOM.nextBytes(prefixBytes);
        RANDOM.nextBytes(secretBytes);
        String prefix = "po_" + Base64.getUrlEncoder().withoutPadding().encodeToString(prefixBytes);
        String secret = Base64.getUrlEncoder().withoutPadding().encodeToString(secretBytes);
        String fullKey = prefix + "." + secret;
        String hash = CheckoutTokenService.sha256Hex(fullKey);
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO merchant_api_keys (id, merchant_id, key_prefix, key_hash, scopes, status, expires_at)
                VALUES (?, ?, ?, ?, ?, 'ACTIVE', ?)
                """, id, merchantId, prefix, hash, scopes, expiresAt != null ? Timestamp.from(expiresAt) : null);
        auditLogger.logEvent("API_KEY_CREATED", id.toString(), merchantId.toString(), "scopes=" + scopes);
        return new CreatedApiKey(id, prefix, fullKey, scopes, expiresAt);
    }

    public List<ApiKeySummary> listKeys(UUID merchantId) {
        return jdbc.query("""
                SELECT id, key_prefix, scopes, status, expires_at, last_used_at, created_at
                FROM merchant_api_keys
                WHERE merchant_id = ?
                ORDER BY created_at DESC
                """, (rs, i) -> new ApiKeySummary(
                rs.getObject("id", UUID.class),
                rs.getString("key_prefix"),
                rs.getString("scopes"),
                rs.getString("status"),
                rs.getTimestamp("expires_at") != null ? rs.getTimestamp("expires_at").toInstant() : null,
                rs.getTimestamp("last_used_at") != null ? rs.getTimestamp("last_used_at").toInstant() : null,
                rs.getTimestamp("created_at").toInstant()), merchantId);
    }

    public boolean revokeKey(UUID merchantId, UUID keyId) {
        int updated = jdbc.update("""
                UPDATE merchant_api_keys
                SET status = 'REVOKED', revoked_at = NOW()
                WHERE id = ? AND merchant_id = ? AND status = 'ACTIVE'
                """, keyId, merchantId);
        if (updated == 1) {
            auditLogger.logEvent("API_KEY_REVOKED", keyId.toString(), merchantId.toString(), "revoked");
            return true;
        }
        return false;
    }

    public Optional<ApiKeyPrincipal> authenticate(String rawKey) {
        if (rawKey == null || !rawKey.contains(".")) {
            return Optional.empty();
        }
        String prefix = rawKey.substring(0, rawKey.indexOf('.'));
        String hash = CheckoutTokenService.sha256Hex(rawKey);
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT id, merchant_id, scopes, status, expires_at
                FROM merchant_api_keys
                WHERE key_prefix = ? AND key_hash = ?
                """, prefix, hash);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        Map<String, Object> r = rows.getFirst();
        if (!"ACTIVE".equals(r.get("status"))) {
            return Optional.empty();
        }
        Timestamp exp = (Timestamp) r.get("expires_at");
        if (exp != null && exp.toInstant().isBefore(Instant.now())) {
            return Optional.empty();
        }
        UUID keyId = (UUID) r.get("id");
        jdbc.update("UPDATE merchant_api_keys SET last_used_at = NOW() WHERE id = ?", keyId);
        return Optional.of(new ApiKeyPrincipal(keyId, (UUID) r.get("merchant_id"), (String) r.get("scopes")));
    }
}
