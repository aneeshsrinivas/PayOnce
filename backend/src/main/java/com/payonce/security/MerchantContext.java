package com.payonce.security;

import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class MerchantContext {
    public UUID requireMerchantId(Authentication auth) {
        if (auth == null || !auth.isAuthenticated()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        if (auth.getPrincipal() instanceof Jwt jwt) {
            String m = jwt.getClaimAsString("merchant_id");
            if (m != null) {
                return UUID.fromString(m);
            }
        }
        if (auth.getPrincipal() instanceof ApiKeyService.ApiKeyPrincipal apiKey) {
            return apiKey.merchantId();
        }
        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Merchant identity required");
    }
}
