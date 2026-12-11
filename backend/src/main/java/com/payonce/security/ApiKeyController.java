package com.payonce.security;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/v1/merchant/api-keys")
public class ApiKeyController {
    private final ApiKeyService apiKeyService;

    public ApiKeyController(ApiKeyService apiKeyService) {
        this.apiKeyService = apiKeyService;
    }

    public record CreateApiKeyRequest(String scopes, Instant expiresAt) {}

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiKeyService.CreatedApiKey create(@AuthenticationPrincipal Jwt jwt, @RequestBody(required = false) CreateApiKeyRequest req) {
        UUID merchantId = UUID.fromString(jwt.getClaimAsString("merchant_id"));
        String scopes = (req != null && req.scopes() != null && !req.scopes().isBlank()) ? req.scopes() : "orders:read,orders:write";
        return apiKeyService.createKey(merchantId, scopes, req != null ? req.expiresAt() : null);
    }

    @GetMapping
    public List<ApiKeyService.ApiKeySummary> list(@AuthenticationPrincipal Jwt jwt) {
        UUID merchantId = UUID.fromString(jwt.getClaimAsString("merchant_id"));
        return apiKeyService.listKeys(merchantId);
    }

    @DeleteMapping("/{id}")
    public Map<String, String> revoke(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        UUID merchantId = UUID.fromString(jwt.getClaimAsString("merchant_id"));
        if (!apiKeyService.revokeKey(merchantId, id)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "API key not found");
        }
        return Map.of("status", "revoked");
    }
}
