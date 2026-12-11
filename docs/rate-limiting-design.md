# PayOnce Distributed Rate-Limiting Design (Phase 6)

- **Infrastructure:** Redis 7.4 (`payonce-redis`, `127.0.0.1:6379`) with `spring-boot-starter-data-redis` (500ms command timeout).
- **Algorithm:** Atomic **Token Bucket** implemented in a single Redis Lua script (`RedisRateLimiterService.java`) using Redis `TIME` and bounded 120s key TTL (`EXPIRE`).
- **Policies (per minute):**
  - `login`: 5/min per client IP (fail-closed -> HTTP 503 if Redis unavailable)
  - `register`: 5/min per client IP (fail-closed -> HTTP 503)
  - `refresh`: 10/min per client IP (fail-closed -> HTTP 503)
  - `checkout`: 20/min per `X-Checkout-Token` or client IP (fail-open)
  - `merchant`: 120/min per `merchant_id` (fail-open)
  - `admin`: 120/min per `merchant_id`/user (fail-open)
- **Proxy Safety:** `X-Forwarded-For` is only trusted when `remoteAddr` is in `payonce.security.trusted-proxies` (`127.0.0.1,::1` by default).
- **Headers:** `X-RateLimit-Limit`, `X-RateLimit-Remaining`, `X-RateLimit-Policy`, and `Retry-After` on HTTP 429.
