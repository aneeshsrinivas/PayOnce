# 01 — Inception: Problem, Vision, Objectives & Scope

> **Project:** PayOnce (`payonce`) — UPI Stall Checkout That Never Double-Charges  
> **Status:** Gate 1 Approved  
> **Scope Notice:** This is a **student portfolio sandbox simulation**. No real money, real UPI VPAs, real cards, real bank integrations, or real customer PII are processed. No PCI-DSS, RBI certification, or production readiness is claimed.

---

## 1.1 Problem Statement
At a busy market stall, mobile network quality is poor. A customer pays by UPI, the request times out on the phone, the app shows "pending" or "failed", and the customer pays again. Both payments can succeed. The stall now owes a refund, the customer waits days, and trust drops.

The root cause is not the payment processor—it is treating a **network timeout** as a **definitive failure**. A timeout only means **unknown outcome**. The system must handle unknown outcomes safely.

## 1.2 Vision Statement
Build a stall-side checkout system where a customer is never charged twice (net) for the same order, even when networks drop requests, replies arrive late, webhooks repeat or arrive out of order, or the customer taps "Pay" multiple times.

## 1.3 SMART Objectives
All numeric targets below are **acceptance targets**, not achieved results. Every resume or report number must come from a reproducible experiment script with committed output.

| ID | Objective | Measure | Target |
| :--- | :--- | :--- | :--- |
| **O1** | Eliminate double charges for one order | Orders with 2+ net successful payments in forced-timeout test (`E1`) and 3x replay (`E3`) | `0` in 100 forced-timeout runs; `0` in 3x replay |
| **O2** | Make concurrent state updates safe | Invalid state transitions under concurrency storm (`E2`, `N = 10,000` races) | `0` invalid transitions |
| **O3** | Reduce user double-tap and pending wait time | Time in `PENDING` state; double-tap rate (`E4`) | Measured & reported (webhook-only vs. webhook + backoff poll) |
| **O4** | Flag suspicious payments with a measured model | Precision, recall, F1, false-alarm rate on normal customers (`E7`) | Reported with confusion matrix & PR curve vs. rules baseline |
| **O5** | Produce an explainable, reproducible system | Architecture docs, ADRs, runbook, test report, one-command experiments | All delivered and reproducible |

## 1.4 Stakeholders & Users
- **Customer (Primary):** Pays at a stall on weak mobile data; needs clear "Checking your payment" feedback and protection from double-charging.
- **Stall Owner / Merchant (Primary):** Creates orders, monitors paid/pending/failed orders, sees >30s pending warnings, and views automatic refunds & reconciliation alerts.
- **Operator / Admin:** Reviews held (fraud-flagged) payments and 60-minute escalated reconciliation cases.
- **Developer / Reviewer:** Needs reproducible experiments (`E1`–`E7`), clear ADRs, and traceable requirements.

## 1.5 Scope

### In Scope
- Java 21 + Spring Boot modular monolith backend with PostgreSQL 16, Flyway, Redis 7, Spring Security.
- Independent HTTP Mock Payment Processor (Stage 1–2) with processor-side ledger and fault simulation.
- Hyperswitch sandbox integration via a dedicated processor adapter (Stage 3).
- Idempotent order creation, single-active-attempt enforcement, central Transition Engine, transactional outbox, polling with exponential backoff + jitter, webhook verification/deduplication, 30s reconciliation, 60m escalation, and durable auto-refunds.
- Minimal React + TypeScript + Vite customer pay screen and merchant/admin interface.
- Python (`pandas`, `scikit-learn`) synthetic fraud dataset, rules baseline, and ML model.
- Toxiproxy fault injection, k6 load testing, Prometheus/Grafana observability, and CI/CD with secret & dependency scanning.

### Out of Scope
- Real UPI, NPCI, PSP, or bank integrations; real money or real VPAs.
- PCI-DSS or RBI compliance/certification.
- Partial payments, split bills, multi-tenant SaaS, native mobile apps, or offline-first mode.
- Kafka, RabbitMQ, Kubernetes, or microservices (unless a compelling technical need is approved).
