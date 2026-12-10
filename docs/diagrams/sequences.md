The Java 21 environment blocker has been successfully resolved.

Verified environment:

- Java distribution: Eclipse Temurin OpenJDK.
- Java version: 21.0.13.1 LTS.
- Javac version: 21.0.13.1.
- JAVA_HOME: C:\Program Files\Eclipse Adoptium\jdk-21.0.13.10002-hotspot\
- PATH correctly prioritizes Java 21.

Please independently verify the Java environment from your integrated terminal.

Continue with the previously approved PayOnce master requirements and architecture decisions.

First, complete the specification audit and corrections requested in my previous message. Then proceed with Stage 1 — Project Foundation.

Implement:

1. Java 21 Spring Boot project scaffolding.
2. Maven Wrapper for Windows and Linux.
3. PostgreSQL 16 configuration.
4. Flyway database migrations.
5. Resource-conscious Docker Compose configuration suitable for my 8 GB RAM laptop.
6. Independent HTTP mock processor foundation.
7. Minimal React and TypeScript frontend.
8. Environment configuration and .env.example.
9. Spring Boot Actuator health endpoints.
10. Initial automated tests.
11. Actual build, database migration and service startup verification.

Verify Node.js and Python dependency compatibility before selecting runtime versions.

Do not restart requirements elicitation or ask me to reconfirm previously approved decisions.

Do not install Maven globally. Use Maven Wrapper.

Execute actual commands, inspect errors, fix root causes and verify that the services work.

Preserve all previously approved requirements, including Vercel frontend deployment, Railway backend deployment, PostgreSQL row locking, transactional outbox, mock-first integration and minimal frontend complexity.

Keep the student's conceptual Gate 3 assessment separate from implementation readiness. Do not falsely mark the independent learning assessment as completed.

At the end of Stage 1, report actual build results, test results, running services, health endpoint responses, files created and remaining blockers.

Proceed with implementation preparation and Stage 1 now.# Sequence Diagrams (Mermaid)

## 1. Happy Path (UC1)
```mermaid
sequenceDiagram
    participant C as Customer UI
    participant API as Stall Order API
    participant DB as PostgreSQL
    participant P as Processor (Mock/Hyperswitch)

    C->>API: POST /v1/orders (Idempotency-Key)
    API->>DB: TX: Insert Order (CREATED) + Attempt (INITIATED) + Outbox
    DB-->>API: Committed
    API->>P: Submit Payment (payment_id)
    P-->>API: 200 SUCCEEDED
    API->>DB: TX: SELECT FOR UPDATE -> Order=PAID, Attempt=SUCCEEDED
    API-->>C: 200 OK (PAID)
```

## 2. Timeout Then Poll (UC2, F1, F3)
```mermaid
sequenceDiagram
    participant C as Customer UI
    participant API as Stall Order API
    participant DB as PostgreSQL
    participant P as Processor

    C->>API: POST /v1/orders/{id}/attempts
    API->>DB: TX: Attempt=PENDING + Outbox
    API->>P: Submit Payment (payment_id)
    P--xAPI: Network Timeout (Unknown Outcome)
    API-->>C: 202 Accepted (PENDING)
    Note over C: Shows "Checking your payment. Please do not pay again."
    loop Backoff 2s, 4s, 8s, 16s, 30s + jitter
        C->>API: GET /v1/orders/{id}
        API->>P: force_sync(payment_id)
        P-->>API: SUCCEEDED
        API->>DB: TX: SELECT FOR UPDATE -> PAID
        API-->>C: 200 OK (PAID)
    end
```

## 3. Webhook & Poll Race (UC5, F4)
```mermaid
sequenceDiagram
    participant W as Webhook Receiver
    participant Poll as Poller / Force Sync
    participant TE as Transition Engine
    participant DB as PostgreSQL

    par Concurrent Arrival
        W->>TE: Transition(order_id, PAID)
    and
        Poll->>TE: Transition(order_id, PAID)
    end
    TE->>DB: SELECT * FROM orders WHERE id=$1 FOR UPDATE
    Note over DB: Row lock serializes writers
    DB-->>TE: Winner sees PENDING -> updates to PAID
    DB-->>TE: Loser sees PAID -> no-op (returns already PAID)
```

## 4. Duplicate Success & Auto-Refund (UC6, F8)
```mermaid
sequenceDiagram
    participant W as Webhook / Recon
    participant TE as Transition Engine
    participant DB as PostgreSQL
    participant R as Refund Worker
    participant P as Processor

    W->>TE: Second SUCCEEDED for order_id
    TE->>DB: SELECT FOR UPDATE -> Order is already PAID
    TE->>DB: Insert Refund (REQUESTED) + Outbox Task (same TX)
    TE-->>W: 200 OK (Order stays PAID)
    R->>P: POST /refunds (stable refund_id, duplicate amount)
    P-->>R: 200 SUCCEEDED
    R->>DB: Update Refund=SUCCEEDED
```

## 5. Server Crash & Recovery (UC7, F7)
```mermaid
sequenceDiagram
    participant API as Stall Order API
    participant DB as PostgreSQL
    participant OB as Outbox / Recon Worker (30s)
    participant P as Processor

    API->>DB: TX: Insert Attempt (PENDING) + Outbox Task
    DB-->>API: Committed
    Note over API: Server crashes before calling Processor!
    OB->>DB: Poll pending Outbox tasks / PENDING orders
    OB->>P: force_sync(payment_id) or submit
    P-->>OB: Status (SUCCEEDED / FAILED)
    OB->>DB: Transition Engine -> PAID / FAILED
```
