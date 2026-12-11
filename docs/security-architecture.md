# PayOnce Security Architecture (Phases 5 & 6)

- **Authentication:** Stateless JWT (`HS256`, 15-minute access token) issued by `JwtService` via Spring Security `NimbusJwtEncoder` / `NimbusJwtDecoder`, plus high-entropy `X-API-Key` (`po_<prefix>.<secret>`, SHA-256 hashed in `merchant_api_keys`).
- **Refresh Tokens:** Cryptographically random `rt_...` tokens stored as SHA-256 hashes in `refresh_tokens` with `family_id`, atomic rotation (`FOR UPDATE`), and replay detection (revoking the entire `family_id` on reuse).
- **Merchant Isolation:** Every order is owned by `orders.merchant_id` (legacy records assigned to `00000000-0000-0000-0000-000000000001`). Authenticated merchants derive `merchant_id` from server-side `Jwt` or `ApiKeyPrincipal` via `MerchantContext`.
- **Scoped Customer Checkout:** `POST /v1/orders` issues a cryptographically random `checkoutToken` (`chk_...`, SHA-256 hashed on `orders.checkout_token_hash` with `checkout_token_expires_at`). Unauthenticated checkout callers must present `X-Checkout-Token` for that specific `orderId`.
- **RBAC:** `ROLE_MERCHANT` and `ROLE_ADMIN` enforced via `SecurityFilterChain` and `@PreAuthorize("hasRole('ADMIN')")`.
- **Audit Logging:** `SecurityAuditLogger` logs `REGISTER_SUCCESS`, `LOGIN_SUCCESS`, `LOGIN_FAILURE`, `REFRESH_REPLAY`, `LOGOUT`, `API_KEY_CREATED`, `API_KEY_REVOKED`, `ACCESS_DENIED`, and `RATE_LIMIT_EXCEEDED` without logging secrets.
