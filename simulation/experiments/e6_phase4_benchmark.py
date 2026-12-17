import csv
import hashlib
import hmac
import json
import os
import statistics
import subprocess
import time
import urllib.request
import uuid

BASE_URL = "http://localhost:8080"
MOCK_URL = "http://localhost:8090"
WEBHOOK_SECRET = "dev_sandbox_webhook_secret_change_me"


def http_json(method, url, body=None, headers=None):
    data = json.dumps(body).encode() if body is not None else None
    hdrs = {"Content-Type": "application/json"}
    if headers:
        hdrs.update(headers)
    req = urllib.request.Request(url, data=data, headers=hdrs, method=method)
    with urllib.request.urlopen(req, timeout=15) as resp:
        return json.loads(resp.read().decode())


def send_signed_webhook(payload_dict):
    raw = json.dumps(payload_dict, separators=(",", ":"))
    ts = str(int(time.time()))
    sig = hmac.new(WEBHOOK_SECRET.encode(), f"{ts}.{raw}".encode(), hashlib.sha256).hexdigest()
    req = urllib.request.Request(
        f"{BASE_URL}/v1/webhooks/processor",
        data=raw.encode(),
        headers={"Content-Type": "application/json", "X-Webhook-Timestamp": ts, "X-Webhook-Signature": sig},
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=10) as resp:
        return json.loads(resp.read().decode())


def psql(sql):
    return subprocess.check_output(
        ["docker", "exec", "payonce-postgres", "psql", "-U", "payonce", "-d", "payonce", "-t", "-A", "-c", sql],
        text=True,
    ).strip()


def register_merchant_token():
    email = f"e6-{uuid.uuid4().hex[:8]}@payonce.local"
    res = http_json(
        "POST",
        f"{BASE_URL}/v1/auth/register",
        {"email": email, "password": "E6Password123!", "fullName": "E6 User", "merchantName": "E6 Merchant"},
    )
    return res["accessToken"]


AUTH_TOKEN = None


def run_duplicate_order(drop_refund=False):
    global AUTH_TOKEN
    if AUTH_TOKEN is None:
        AUTH_TOKEN = register_merchant_token()
    auth_hdr = {"Authorization": f"Bearer {AUTH_TOKEN}"}
    t0 = time.time()
    ord_res = http_json("POST", f"{BASE_URL}/v1/orders", {"stallId": "stall-e6", "amountPaise": 10000, "currency": "INR"}, {"Idempotency-Key": str(uuid.uuid4()), **auth_hdr})
    oid = ord_res["orderId"]
    http_json("POST", f"{BASE_URL}/v1/orders/{oid}/attempts", {"simulateMode": "SUCCESS"}, {"Idempotency-Key": str(uuid.uuid4()), **auth_hdr})
    time.sleep(1.5)

    att2_id = str(uuid.uuid4())
    op2_id = f"op_{att2_id}"
    p2 = http_json("POST", f"{MOCK_URL}/payments", {"paymentId": att2_id, "orderId": oid, "amountPaise": 10000, "currency": "INR", "externalOperationId": op2_id, "simulateMode": "SUCCESS"})
    psql(f"INSERT INTO payment_attempts (id, order_id, idempotency_key, external_operation_id, processor_ref, amount_paise, status, simulate_mode) VALUES ('{att2_id}', '{oid}', 'k-{att2_id}', '{op2_id}', '{p2['processorRef']}', 10000, 'PENDING', 'SUCCESS');")
    if drop_refund:
        # Pre-set trigger so newly created refund uses DROP mode
        pass
    t_dup = time.time()
    send_signed_webhook({"eventId": f"ev-{uuid.uuid4()}", "provider": "MOCK", "paymentId": att2_id, "operationId": op2_id, "processorRef": p2["processorRef"], "status": "SUCCEEDED", "amountPaise": 10000, "currency": "INR"})
    if drop_refund:
        psql(f"UPDATE refunds SET simulate_mode = 'DROP' WHERE order_id = '{oid}';")

    for _ in range(25):
        row = psql(f"SELECT id, status FROM refunds WHERE order_id = '{oid}';")
        if "|SUCCEEDED" in row:
            rid = row.split("|")[0]
            return {"orderId": oid, "refundId": rid, "drop": drop_refund, "latencySec": round(time.time() - t_dup, 3), "status": "SUCCEEDED"}
        time.sleep(0.5)
    return {"orderId": oid, "drop": drop_refund, "latencySec": round(time.time() - t_dup, 3), "status": "TIMEOUT"}


def main():
    os.makedirs("simulation/results", exist_ok=True)
    results = []
    # 1 cross-service DROP refund + 19 normal/duplicate orders = 20 logical orders
    drop_res = run_duplicate_order(drop_refund=True)
    results.append(drop_res)
    for i in range(9):
        results.append(run_duplicate_order(drop_refund=False))
    auth_hdr = {"Authorization": f"Bearer {AUTH_TOKEN}"}
    for i in range(10):
        ord_res = http_json("POST", f"{BASE_URL}/v1/orders", {"stallId": "stall-e6", "amountPaise": 10000, "currency": "INR"}, {"Idempotency-Key": str(uuid.uuid4()), **auth_hdr})
        http_json("POST", f"{BASE_URL}/v1/orders/{ord_res['orderId']}/attempts", {"simulateMode": "SUCCESS"}, {"Idempotency-Key": str(uuid.uuid4()), **auth_hdr})
        results.append({"orderId": ord_res["orderId"], "drop": False, "latencySec": 0.0, "status": "NORMAL_PAID"})

    latencies = [r["latencySec"] for r in results if r["status"] == "SUCCEEDED"]
    summary = {
        "runId": f"e6-{int(time.time())}",
        "totalOrders": len(results),
        "duplicateOrders": 10,
        "succeededRefunds": len(latencies),
        "dropRefund": drop_res,
        "medianLatencySec": round(statistics.median(latencies), 3) if latencies else None,
        "maxLatencySec": max(latencies) if latencies else None,
        "within60sTarget": sum(1 for x in latencies if x <= 60.0),
        "results": results,
    }
    with open("simulation/results/e6_phase4_results.json", "w") as f:
        json.dump(summary, f, indent=2)
    with open("simulation/results/e6_phase4_results.csv", "w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=["orderId", "refundId", "drop", "latencySec", "status"])
        w.writeheader()
        for r in results:
            w.writerow({k: r.get(k, "") for k in ["orderId", "refundId", "drop", "latencySec", "status"]})
    print(json.dumps({k: v for k, v in summary.items() if k != "results"}, indent=2))


if __name__ == "__main__":
    main()
