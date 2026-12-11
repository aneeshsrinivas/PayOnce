package com.payonce.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class RateLimitFilter extends OncePerRequestFilter {
    private final RedisRateLimiterService limiter;
    private final SecurityAuditLogger auditLogger;
    private final boolean enabled;
    private final int loginPerMin;
    private final int registerPerMin;
    private final int refreshPerMin;
    private final int checkoutPerMin;
    private final int merchantPerMin;
    private final int adminPerMin;
    private final Set<String> trustedProxies;

    public RateLimitFilter(
            RedisRateLimiterService limiter,
            SecurityAuditLogger auditLogger,
            @Value("${payonce.rate-limit.enabled:true}") boolean enabled,
            @Value("${payonce.rate-limit.login-per-min:5}") int loginPerMin,
            @Value("${payonce.rate-limit.register-per-min:5}") int registerPerMin,
            @Value("${payonce.rate-limit.refresh-per-min:10}") int refreshPerMin,
            @Value("${payonce.rate-limit.checkout-per-min:20}") int checkoutPerMin,
            @Value("${payonce.rate-limit.merchant-per-min:120}") int merchantPerMin,
            @Value("${payonce.rate-limit.admin-per-min:120}") int adminPerMin,
            @Value("${payonce.security.trusted-proxies:127.0.0.1,::1}") String trustedProxies) {
        this.limiter = limiter;
        this.auditLogger = auditLogger;
        this.enabled = enabled;
        this.loginPerMin = loginPerMin;
        this.registerPerMin = registerPerMin;
        this.refreshPerMin = refreshPerMin;
        this.checkoutPerMin = checkoutPerMin;
        this.merchantPerMin = merchantPerMin;
        this.adminPerMin = adminPerMin;
        this.trustedProxies = Arrays.stream(trustedProxies.split(",")).map(String::trim).filter(s -> !s.isEmpty()).collect(Collectors.toSet());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        if (!enabled) {
            chain.doFilter(req, res);
            return;
        }
        String path = req.getRequestURI();
        if (path.startsWith("/v1/health") || path.startsWith("/actuator") || path.startsWith("/v1/webhooks")) {
            chain.doFilter(req, res);
            return;
        }

        String policy;
        int limit;
        String keySuffix;
        boolean failClosed = false;
        String clientIp = resolveClientIp(req);

        if (path.equals("/v1/auth/login")) {
            policy = "login";
            limit = loginPerMin;
            keySuffix = CheckoutTokenService.sha256Hex(clientIp);
            failClosed = true;
        } else if (path.equals("/v1/auth/register")) {
            policy = "register";
            limit = registerPerMin;
            keySuffix = CheckoutTokenService.sha256Hex(clientIp);
            failClosed = true;
        } else if (path.equals("/v1/auth/refresh")) {
            policy = "refresh";
            limit = refreshPerMin;
            keySuffix = CheckoutTokenService.sha256Hex(clientIp);
            failClosed = true;
        } else if (path.startsWith("/v1/admin")) {
            policy = "admin";
            limit = adminPerMin;
            keySuffix = resolveActorKey(clientIp);
        } else if (path.startsWith("/v1/merchant")) {
            policy = "merchant";
            limit = merchantPerMin;
            keySuffix = resolveActorKey(clientIp);
        } else if (path.startsWith("/v1/orders")) {
            policy = "checkout";
            limit = checkoutPerMin;
            String tok = req.getHeader("X-Checkout-Token");
            keySuffix = CheckoutTokenService.sha256Hex(tok != null && !tok.isBlank() ? tok : clientIp);
        } else {
            chain.doFilter(req, res);
            return;
        }

        try {
            var decision = limiter.check(policy, keySuffix, limit);
            res.setHeader("X-RateLimit-Limit", String.valueOf(decision.limit()));
            res.setHeader("X-RateLimit-Remaining", String.valueOf(decision.remaining()));
            res.setHeader("X-RateLimit-Policy", decision.policy());
            if (!decision.allowed()) {
                res.setStatus(429);
                res.setHeader("Retry-After", String.valueOf(decision.retryAfterSeconds()));
                res.setContentType(MediaType.APPLICATION_JSON_VALUE);
                auditLogger.logEvent("RATE_LIMIT_EXCEEDED", keySuffix, "none", "policy=" + policy);
                res.getWriter().write("{\"error\":\"RATE_LIMIT_EXCEEDED\",\"message\":\"Too many requests\",\"retryAfterSeconds\":" + decision.retryAfterSeconds() + "}");
                return;
            }
        } catch (Exception e) {
            if (failClosed) {
                res.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
                res.setContentType(MediaType.APPLICATION_JSON_VALUE);
                res.getWriter().write("{\"error\":\"SERVICE_UNAVAILABLE\",\"message\":\"Security rate-limit infrastructure unavailable\"}");
                return;
            }
        }
        chain.doFilter(req, res);
    }

    private String resolveActorKey(String fallbackIp) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof Jwt jwt) {
            String m = jwt.getClaimAsString("merchant_id");
            if (m != null) return m;
        }
        if (auth != null && auth.getPrincipal() instanceof ApiKeyService.ApiKeyPrincipal ak) {
            return ak.merchantId().toString();
        }
        return CheckoutTokenService.sha256Hex(fallbackIp);
    }

    private String resolveClientIp(HttpServletRequest req) {
        String remote = req.getRemoteAddr();
        if (trustedProxies.contains(remote)) {
            String fwd = req.getHeader("X-Forwarded-For");
            if (fwd != null && !fwd.isBlank()) {
                return fwd.split(",")[0].trim();
            }
        }
        return remote;
    }
}
