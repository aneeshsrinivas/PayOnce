# 02 — Elicitation: Approved Baseline, Assumption Register & Open Questions

> **Status:** Gate 2 Approved (5 rounds completed)  
> **Note:** Decisions here supersede the original planning prompt wherever conflicts exist.

---

## 2.1 Key Approved Elicitation Decisions
- **Stack:** Java 21 LTS + Spring Boot (Maven Wrapper), PostgreSQL 16 + Flyway, Redis 7, Spring Security, React + TypeScript + Vite, Python (`pandas`, `scikit-learn`) for fraud/experiments.
- **Hardware & Rollout:** Windows, 8 GB RAM, 50–100 GB disk, Docker installed. **Mock-first** incremental stages (Stage 1: Backend + Postgres + Mock Processor + minimal UI -> Stage 2: Redis + Toxiproxy + workers -> Stage 3: Hyperswitch adapter -> Stage 4: Prometheus/Grafana + Fraud + Vercel/Railway).
- **UI & Expiry:** Backend first, then Customer Pay Screen, then Merchant UI. Checkout validity = **15 minutes**. Abandoned unpaid orders expire at 15 min; unresolved submitted payments move to `NEEDS_RECONCILIATION` (never auto-failed), scanned every **30 seconds**, escalated for manual review after **60 minutes**. Merchant UI warns after **30 seconds** pending.
- **Currency & Limits:** INR only, stored as **integer paise** (`BIGINT`). Min: `2000` paise (INR 20), Max: `200000` paise (INR 2,000). No partial/split payments.

---

## 2.2 Assumption Register

| ID | Statement | Impact if Wrong | How to Verify |
| :--- | :--- | :--- | :--- |
| **A-01** | The local machine (8 GB RAM) can run Stage 1–2 (Spring Boot, Postgres, Mock Processor, Redis, Toxiproxy) comfortably using Docker memory limits. | Local development or load tests may OOM or swap heavily. | Measure Docker container RAM usage in Stage 1 & 2 with `docker stats`. |
| **A-02** | Hyperswitch can either run in a lightweight local profile or be accessed via a hosted sandbox/Railway without paid tiers. | Stage 3 Hyperswitch adapter integration may be blocked or require a fallback. | Investigate Hyperswitch Docker footprint & sandbox availability early in Stage 3. |
| **A-03** | Hyperswitch's `force_sync` / payment retrieve and refund APIs support idempotent keys or safe status lookup. | Duplicate external charges or duplicate refunds could occur on retries. | Inspect Hyperswitch API docs and test sandbox responses before writing the adapter. |
| **A-04** | Synthetic fraud dataset patterns (velocity, failed attempts, new device, multi-stall) can be modeled meaningfully without real PII. | ML model evaluation (`E7`) may be trivial or overfit. | Use time-based train/test split and compare against rules-only baseline honestly. |
| **A-05** | Railway free/hobby tier and Vercel free tier can host the deployed Spring Boot + Postgres + React demo without paid infrastructure. | Public deployment may require pausing or adjusting hosting plan. | Verify Railway/Vercel limits before Stage 4 deployment; ask user before any paid tier. |
| **A-06** | Java 21 LTS can be installed alongside or in place of the currently detected JDK 17.0.21.1 on the developer's Windows machine. | Maven build targeting Java 21 will fail until JDK 21 is installed. | Run `java -version` after installing JDK 21. |

---

## 2.3 Open Questions Log

| ID | Question | Owner | Status | Notes |
| :--- | :--- | :--- | :--- | :--- |
| **Q-01** | Where will Hyperswitch be hosted for Stage 3 (lightweight local Docker vs. hosted sandbox vs. Railway)? | Developer / Assistant | **Open** | Must be verified for RAM/cost feasibility before Stage 3. |
| **Q-02** | Which exact Spring Boot 3.x version (e.g., 3.3.x or 3.4.x) is best supported with Java 21, Spring Data JPA, Flyway, and Testcontainers? | Assistant | **Open** | Verify Maven Central compatibility before generating `pom.xml`. |
| **Q-03** | Is JDK 21 LTS installed elsewhere on the machine, or does it need to be installed? | Developer | **Open** | Currently `java -version` reports `17.0.21.1`. |
