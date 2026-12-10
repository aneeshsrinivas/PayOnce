"""Experiment E6: Duplicate success injection & corrective refund recovery."""
import json
import os
import time
import urllib.request
import uuid

PROCESSOR_URL = os.environ.get("MOCK_PROCESSOR_URL", "http://localhost:8090")
N_CASES = 20
AMOUNT_PAISE = 10000


def post_json(url: str, payload: dict):
    data = json.dumps(payload).encode("utf-8")
    req = urllib.request.Request(url, data=data, headers={"Content-Type": "application/json"}, method="POST")
    with urllib.request.urlopen(req, timeout=5.0) as resp:
        return json.loads(resp.read().decode("utf-8"))


def main():
    start = time.time()
    order_ids = []
    refunded_count = 0

    for i in range(N_CASES):
        oid = f"e6-ord-{i}-{uuid.uuid4().hex[:6]}"
        order_ids.append(oid)
        # 1. Original intended payment
        post_json(f"{PROCESSOR_URL}/payments", {
            "paymentId": str(uuid.uuid4()),
            "orderId": oid,
            "amountPaise": AMOUNT_PAISE,
            "simulateMode": "SUCCESS",
        })
        # 2. Injected duplicate successful payment
        dup_pid = str(uuid.uuid4())
        post_json(f"{PROCESSOR_URL}/payments", {
            "paymentId": dup_pid,
            "orderId": oid,
            "amountPaise": AMOUNT_PAISE,
            "simulateMode": "SUCCESS",
        })
        # 3. Corrective refund for the duplicate payment only
        ref = post_json(f"{PROCESSOR_URL}/refunds", {
            "refundId": str(uuid.uuid4()),
            "paymentId": dup_pid,
            "amountPaise": AMOUNT_PAISE,
            "simulateMode": "SUCCESS",
        })
        if ref.get("status") == "SUCCEEDED":
            refunded_count += 1

    with urllib.request.urlopen(f"{PROCESSOR_URL}/ledger", timeout=5.0) as resp:
        ledger = json.loads(resp.read().decode("utf-8"))

    gross_paise = sum(
        p["amountPaise"] for p in ledger.get("payments", {}).values()
        if p.get("orderId") in order_ids and p.get("status") == "SUCCEEDED"
    )
    refunded_paise = refunded_count * AMOUNT_PAISE
    net_paise = gross_paise - refunded_paise

    os.makedirs("results", exist_ok=True)
    result = {
        "experiment": "E6_DUPLICATE_REFUNDS",
        "n_orders": N_CASES,
        "injected_duplicates": N_CASES,
        "completed_refunds": refunded_count,
        "gross_collected_paise": gross_paise,
        "refunded_paise": refunded_paise,
        "net_collected_paise": net_paise,
        "expected_net_paise": N_CASES * AMOUNT_PAISE,
        "duration_seconds": round(time.time() - start, 3),
    }
    with open("results/e6_refunds.json", "w", encoding="utf-8") as f:
        json.dump(result, f, indent=2)
    print(json.dumps(result, indent=2))


if __name__ == "__main__":
    main()
