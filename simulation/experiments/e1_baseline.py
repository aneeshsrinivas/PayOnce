"""Experiment E1 (Baseline): Intentionally unsafe naive checkout.
Submits a payment, treats a forced timeout (DROP/DELAY) as a failure,
and immediately submits a second payment for the same order.
Measures actual duplicate charges from the independent mock-processor ledger.
"""
import json
import os
import random
import time
import urllib.error
import urllib.request
import uuid

PROCESSOR_URL = os.environ.get("MOCK_PROCESSOR_URL", "http://localhost:8090")
SEED = 42
N_RUNS = 100
AMOUNT_PAISE = 10000  # INR 100


def post_json(url: str, payload: dict, timeout_s: float = 0.5):
    data = json.dumps(payload).encode("utf-8")
    req = urllib.request.Request(url, data=data, headers={"Content-Type": "application/json"}, method="POST")
    with urllib.request.urlopen(req, timeout=timeout_s) as resp:
        return json.loads(resp.read().decode("utf-8"))


def main():
    rng = random.Random(SEED)
    start = time.time()
    orders = []
    submitted_attempts = 0

    for i in range(N_RUNS):
        order_id = f"baseline-ord-{i}-{uuid.uuid4().hex[:8]}"
        orders.append(order_id)
        # Attempt 1: forced timeout (DROP = processor succeeds, drops reply)
        pid1 = str(uuid.uuid4())
        submitted_attempts += 1
        try:
            post_json(f"{PROCESSOR_URL}/payments", {
                "paymentId": pid1,
                "orderId": order_id,
                "amountPaise": AMOUNT_PAISE,
                "simulateMode": "DROP",
            }, timeout_s=0.5)
        except Exception:
            # Naive client treats timeout as failure and immediately retries with a NEW paymentId
            pid2 = str(uuid.uuid4())
            submitted_attempts += 1
            post_json(f"{PROCESSOR_URL}/payments", {
                "paymentId": pid2,
                "orderId": order_id,
                "amountPaise": AMOUNT_PAISE,
                "simulateMode": "SUCCESS",
            }, timeout_s=2.0)

    # Query independent processor ledger
    with urllib.request.urlopen(f"{PROCESSOR_URL}/ledger", timeout=5.0) as resp:
        ledger = json.loads(resp.read().decode("utf-8"))

    by_order = {}
    for p in ledger.get("payments", {}).values():
        oid = p.get("orderId")
        if oid in orders and p.get("status") == "SUCCEEDED":
            by_order[oid] = by_order.get(oid, 0) + 1

    double_charged_orders = sum(1 for c in by_order.values() if c >= 2)
    total_succeeded = sum(by_order.values())
    gross_duplicate_paise = sum((c - 1) * AMOUNT_PAISE for c in by_order.values() if c >= 2)
    duration_s = round(time.time() - start, 3)

    os.makedirs("results", exist_ok=True)
    result = {
        "experiment": "E1_BASELINE",
        "seed": SEED,
        "n_orders": N_RUNS,
        "submitted_attempts": submitted_attempts,
        "total_succeeded_payments": total_succeeded,
        "double_charged_orders": double_charged_orders,
        "gross_duplicate_paise": gross_duplicate_paise,
        "duration_seconds": duration_s,
    }
    with open("results/e1_baseline.json", "w", encoding="utf-8") as f:
        json.dump(result, f, indent=2)
    print(json.dumps(result, indent=2))


if __name__ == "__main__":
    main()
