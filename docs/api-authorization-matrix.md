# PayOnce API Authorization Matrix

| Endpoint | Method | Auth Mechanism | Authorization Rule | Resource Ownership |
|---|---|---|---|---|
| `/v1/health`, `/actuator/health` | GET | Public | `permitAll()` | N/A |
| `/actuator/**` | GET | Bearer JWT | `hasRole('ADMIN')` | N/A |
| `/v1/auth/register`, `/login`, `/refresh`, `/logout` | POST | Public | `permitAll()` (rate-limited) | N/A |
| `/v1/auth/me` | GET | Bearer JWT | `authenticated()` | `jwt.subject` |
| `/v1/webhooks/**` | POST | HMAC-SHA256 | `permitAll()` + signature/timestamp | Processor webhook |
| `/v1/orders` | POST | Public or Merchant JWT/API Key | `permitAll()` | Sets `merchant_id` if authenticated; issues `X-Checkout-Token` |
| `/v1/orders/{orderId}` | GET | Merchant JWT/API Key or `X-Checkout-Token` | Owner merchant or valid checkout token | `orders.merchant_id` or `checkout_token_hash` |
| `/v1/orders/{orderId}/attempts` | POST | Merchant JWT/API Key or `X-Checkout-Token` | Owner merchant or valid checkout token | `orders.merchant_id` or `checkout_token_hash` |
| `/v1/merchant/**` | GET/POST/DELETE | Merchant JWT or `X-API-Key` | `hasAnyRole('MERCHANT','ADMIN')` | `orders.merchant_id = merchantId` |
| `/v1/admin/**` | GET | Bearer JWT | `hasRole('ADMIN')` | Global admin |
