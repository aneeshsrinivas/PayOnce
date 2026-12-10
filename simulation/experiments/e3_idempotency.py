"""Experiment E3: Idempotency 3x Replay against live PayOnce backend."""
import json
import os
import time
import urllib.error
import urllib.request
import uuid

BACKEND_URL = os.environ.get("BACKEND_URL", "http://localhost:8080")
PROCESSOR_URL = os.environ.get("MOCK_PROCESSOR_URL", "http://localhost:8090")
N_ORDERS = 20
AMOUNT_PAISE = 10000


def req_json(method: str, url: str, payload: dict | None = None, headers: dict | None = None):
    data = json.dumps(payload).encode("utf-8") if payload is not None else None
    hdrs = {"Content-Type": "application/json", **(headers or {})}
    req = urllib.request.Request(url, data=data, headers=hdrs, method=method)
    try:
        with urllib.request.urlopen(req, timeout=5.0) as resp:
            return resp.status, json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        return e.code, {}


def main():
    start = time.time()
    order_ids = set()
    attempt_ids = set()
    conflict_422_count = 0

    for i in range(N_ORDERS):
        k_ord = f"e3-ord-{i}-{uuid.uuid4().hex[:6]}"
        oid_first = None
        for r in range(3):
            status, body = req_json("POST", f"{BACKEND_URL}/v1/orders", {
                "stallId": "stall-e3",
                "amountPaise": AMOUNT_PAISE,
            }, headers={"Idempotency-Key": k_ord})
            if r == 0:
                oid_first = body["orderId"]
            order_ids.add(body["orderId"])

        # Conflicting payload with same key -> 422
        c_status, _ = req_json("POST", f"{BACKEND_URL}/v1/orders", {
            "stallId": "stall-e3",
            "amountPaise": AMOUNT_PAISE + 500,
        }, headers={"Idempotency-Key": k_ord})
        if c_status == 422:
            conflict_422_count += 1

        k_att = f"e3-att-{i}"
        for _ in range(3):
            _, att = req_json("POST", f"{BACKEND_URL}/v1/orders/{oid_first}/attempts", {
                "simulateMode": "SUCCESS",
            }, headers={"Idempotency-Key": k_att})
            if "attemptId" in att:
                attempt_ids.add(att["attemptId"])

    time.sleep(3.0)
    with urllib.request.urlopen(f"{PROCESSOR_URL}/ledger", timeout=5.0) as resp:
        ledger = json.loads(resp.read().decode("utf-8"))

    succeeded_for_e3 = sum(
        1 for p in ledger.get("payments", {}).values()
        if p.get("orderId") in order_ids and p.get("status") == "SUCCEEDED"
    )

    os.makedirs("results", exist_ok=True)
    result = {
        "experiment": "E3_IDEMPOTENCY_REPLAY",
        "n_logical_orders": N_ORDERS,
        "replays_per_request": 3,
        "unique_orders_created": len(order_ids),
        "unique_attempts_created": len(attempt_ids),
        "processor_succeeded_collections": succeeded_for_e3,
        "conflicting_422_responses": conflict_422_count,
        "duration_seconds": round(time.time() - start, 3),
    }
    with open("results/e3_idempotency.json", "w", encoding="utf-8") as f:
        json.dump(result, f, indent=2)
    print(json.dumps(result, indent=2))


if __name__ == "__main__":
    main()
