"""Experiment E1 (Improved): PayOnce end-to-end forced-timeout test.
Creates 100 orders via POST /v1/orders, initiates payment with simulateMode='DROP'
(processor succeeds, drops reply), retries initiation with same Idempotency-Key,
polls GET /v1/orders/{id}, and measures duplicate charges from the independent
mock-processor ledger.
"""
import json
import os
import time
import urllib.error
import urllib.request
import uuid

BACKEND_URL = os.environ.get("BACKEND_URL", "http://localhost:8080")
PROCESSOR_URL = os.environ.get("MOCK_PROCESSOR_URL", "http://localhost:8090")
SEED = 42
N_RUNS = 100
AMOUNT_PAISE = 10000


def req_json(method: str, url: str, payload: dict | None = None, headers: dict | None = None, timeout_s: float = 5.0):
    data = json.dumps(payload).encode("utf-8") if payload is not None else None
    hdrs = {"Content-Type": "application/json", **(headers or {})}
    req = urllib.request.Request(url, data=data, headers=hdrs, method=method)
    with urllib.request.urlopen(req, timeout=timeout_s) as resp:
        return resp.status, json.loads(resp.read().decode("utf-8"))


def main():
    start = time.time()
    order_ids = []
    initiation_requests = 0

    for i in range(N_RUNS):
        idem_order = f"e1-imp-ord-{SEED}-{i}-{uuid.uuid4().hex[:6]}"
        _, order = req_json("POST", f"{BACKEND_URL}/v1/orders", {
            "stallId": "stall-e1",
            "amountPaise": AMOUNT_PAISE,
        }, headers={"Idempotency-Key": idem_order})
        oid = order["orderId"]
        order_ids.append(oid)

        idem_attempt = f"e1-imp-att-{SEED}-{i}"
        initiation_requests += 1
        req_json("POST", f"{BACKEND_URL}/v1/orders/{oid}/attempts", {
            "simulateMode": "DROP",
        }, headers={"Idempotency-Key": idem_attempt})

        # Simulate client retry with same Idempotency-Key after timeout
        initiation_requests += 1
        req_json("POST", f"{BACKEND_URL}/v1/orders/{oid}/attempts", {
            "simulateMode": "DROP",
        }, headers={"Idempotency-Key": idem_attempt})

    # Wait briefly for OutboxWorker to process & force-sync PENDING orders
    deadline = time.time() + 20.0
    resolved_paid = 0
    while time.time() < deadline:
        resolved_paid = 0
        for oid in order_ids:
            _, st = req_json("GET", f"{BACKEND_URL}/v1/orders/{oid}")
            if st["status"] == "PAID":
                resolved_paid += 1
        if resolved_paid == N_RUNS:
            break
        time.sleep(1.0)

    with urllib.request.urlopen(f"{PROCESSOR_URL}/ledger", timeout=5.0) as resp:
        ledger = json.loads(resp.read().decode("utf-8"))

    by_order = {}
    for p in ledger.get("payments", {}).values():
        oid = p.get("orderId")
        if oid in order_ids and p.get("status") == "SUCCEEDED":
            by_order[oid] = by_order.get(oid, 0) + 1

    double_charged = sum(1 for c in by_order.values() if c >= 2)
    total_succeeded = sum(by_order.values())
    gross_dup_paise = sum((c - 1) * AMOUNT_PAISE for c in by_order.values() if c >= 2)
    duration_s = round(time.time() - start, 3)

    os.makedirs("results", exist_ok=True)
    result = {
        "experiment": "E1_IMPROVED",
        "seed": SEED,
        "n_orders": N_RUNS,
        "initiation_requests": initiation_requests,
        "total_succeeded_payments": total_succeeded,
        "resolved_paid_orders": resolved_paid,
        "double_charged_orders": double_charged,
        "gross_duplicate_paise": gross_dup_paise,
        "duration_seconds": duration_s,
    }
    with open("results/e1_improved.json", "w", encoding="utf-8") as f:
        json.dump(result, f, indent=2)
    print(json.dumps(result, indent=2))


if __name__ == "__main__":
    main()
