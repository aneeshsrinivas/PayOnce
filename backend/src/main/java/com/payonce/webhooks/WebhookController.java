package com.payonce.webhooks;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/v1/webhooks")
public class WebhookController {

    private final String webhookSecret;
    private final ObjectMapper objectMapper;
    private final WebhookService webhookService;

    public WebhookController(
            @Value("${WEBHOOK_SECRET:dev_sandbox_webhook_secret_change_me}") String webhookSecret,
            @Value("${payonce.webhook.require-explicit-secret:false}") boolean requireExplicitSecret,
            ObjectMapper objectMapper,
            WebhookService webhookService) {
        if (requireExplicitSecret && "dev_sandbox_webhook_secret_change_me".equals(webhookSecret)) {
            throw new IllegalStateException("Explicit non-default WEBHOOK_SECRET is required in deployment mode");
        }
        this.webhookSecret = webhookSecret;
        this.objectMapper = objectMapper;
        this.webhookService = webhookService;
    }

    @PostMapping("/processor")
    public ResponseEntity<Map<String, Object>> handleWebhook(
            @RequestHeader("X-Webhook-Signature") String signature,
            @RequestHeader("X-Webhook-Timestamp") String timestampHeader,
            @RequestBody String rawBody) {
        long ts;
        try {
            ts = Long.parseLong(timestampHeader);
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid timestamp");
        }
        if (Math.abs(Instant.now().getEpochSecond() - ts) > 300) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Webhook timestamp outside replay window");
        }
        String expected = hmacSha256(webhookSecret, timestampHeader + "." + rawBody);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), signature.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid webhook signature");
        }

        try {
            JsonNode json = objectMapper.readTree(rawBody);
            return ResponseEntity.ok(webhookService.processVerifiedWebhook(json, sha256(rawBody)));
        } catch (ResponseStatusException rse) {
            throw rse;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Malformed webhook payload");
        }
    }

    private static String hmacSha256(String secret, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
