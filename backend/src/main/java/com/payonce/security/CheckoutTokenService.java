package com.payonce.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class CheckoutTokenService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final JdbcTemplate jdbc;

    public CheckoutTokenService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public String issueTokenForOrder(UUID orderId, Instant expiresAt) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String rawToken = "chk_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String hash = sha256Hex(rawToken);
        jdbc.update("""
                UPDATE orders
                SET checkout_token_hash = COALESCE(checkout_token_hash, ?),
                    checkout_token_expires_at = COALESCE(checkout_token_expires_at, ?)
                WHERE id = ?
                """, hash, java.sql.Timestamp.from(expiresAt), orderId);
        return rawToken;
    }

    public boolean isValidForOrder(UUID orderId, String rawToken) {
        if (orderId == null || rawToken == null || rawToken.isBlank()) {
            return false;
        }
        String hash = sha256Hex(rawToken);
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM orders
                WHERE id = ?
                  AND checkout_token_hash = ?
                  AND (checkout_token_expires_at IS NULL OR checkout_token_expires_at > NOW())
                """, Integer.class, orderId, hash);
        return count != null && count == 1;
    }

    public static String sha256Hex(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
