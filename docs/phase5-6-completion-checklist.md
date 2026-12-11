# PayOnce Phases 5 & 6 Completion Checklist

- [x] Preliminary financial safety gate (3.1–3.3): `completeCheckFenced` checks `locked_until > NOW()`, mutations moved inside TX after ownership validation, targeted `claimRefundTaskById` implemented.
- [x] Task S01–S02: Endpoint inventory, `SecurityConfig` (`SecurityFilterChain`, stateless, JSON 401/403).
- [x] Task S03–S06: `V14__security_and_multitenancy.sql`, registration, login, `BCrypt`, `JwtService`, refresh-token rotation & replay detection.
- [x] Task S07–S10: RBAC (`MERCHANT`, `ADMIN`), cross-merchant isolation, scoped `X-Checkout-Token`, `ApiKeyService` & `ApiKeyController`.
- [x] Task S11–S15: Webhook HMAC/timestamp preserved, CORS & security headers, `SecurityAuditLogger`, minimal frontend `X-Checkout-Token` integration.
- [x] Task R01–R07: Redis 7.4 in `docker-compose.yml`, Lua token-bucket `RedisRateLimiterService`, `RateLimitFilter`, 429/503 failure policies, distributed concurrency test.
- [x] Task S16–S17 & Verification: `scripts/verify-phase5-6.ps1` and docs created.
