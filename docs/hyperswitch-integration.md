# Hyperswitch Sandbox Integration Guide (INR 0 Budget)

- **Status:** `IMPLEMENTED AND CONTRACT-TESTED` (`PENDING_OWNER` for live external sandbox credentials).
- **Official Contract:** `https://docs.hyperswitch.io/` (`POST /payments`, `GET /payments/{id}`, `POST /refunds`, `GET /refunds/{id}`, `api-key` + `Idempotency-Key` headers).
- **Adapter & Routing:** `HyperswitchPaymentProcessorAdapter.java` (`HYPERSWITCH_SANDBOX`) + `PaymentProcessorRegistry.java` (`MOCK` `@Primary` default, immutable per attempt, no automatic cross-provider fallback).

## Free Sandbox Onboarding (INR 0)
1. Create a free account at `https://app.hyperswitch.io/` (no credit card or paid plan required).
2. In the Hyperswitch Sandbox Dashboard, configure the free **Fauxpay** dummy connector.
3. Copy your **Sandbox API Key** and **Profile ID** (do not commit them).
4. Add them to your local `.env` (gitignored):
   ```env
   PAYONCE_HYPERSWITCH_ENABLED=true
   PAYONCE_HYPERSWITCH_BASE_URL=https://sandbox.hyperswitch.io
   PAYONCE_HYPERSWITCH_API_KEY=<your-sandbox-api-key>
   PAYONCE_HYPERSWITCH_PROFILE_ID=<your-profile-id>
   ```
5. Restart the backend: `docker compose up -d --build backend`
