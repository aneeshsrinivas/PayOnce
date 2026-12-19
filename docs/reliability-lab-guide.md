# Payment Reliability Lab Guide

1. Start PayOnce: `docker compose --profile observability up -d --build`
2. Open `http://localhost:5173/dashboard/reliability-lab`
3. Run scenarios:
   - **Normal Payment** (`PAID`)
   - **Lost Processor Response (DROP)** (`PAID` via outbox/polling recovery)
   - **Delayed Settlement (Success / Failure)** (`PAID` / `FAILED`)
   - **Idempotent Retry** (3 submissions -> 1 persisted attempt)
   - **Duplicate Webhook Delivery** (2 deliveries -> 1 financial effect)
   - **Duplicate Collection & Corrective Refund** (2 collections -> corrective refund -> net equals intended amount)
