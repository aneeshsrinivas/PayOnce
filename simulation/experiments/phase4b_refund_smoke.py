import hashlib
import hmac
import json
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
        headers={
            "Content-Type": "application/json",
            "X-Webhook-Timestamp": ts,
            "X-Webhook-Signature": sig,
        },
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=10) as resp:
        return json.loads(resp.read().decode())


def psql(sql):
    out = subprocess.check_output(
        ["docker", "exec", "payonce-postgres", "psql", "-U", "payonce", "-d", "payonce", "-t", "-A", "-c", sql],
        text=True,
    )
    return out.strip()


def main():
    # Scenario A: Genuine duplicate collection -> automatic corrective refund
    ord_res = http_json("POST", f"{BASE_URL}/v1/orders", {"stallId": "stall-4b-smoke", "amountPaise": 10000, "currency": "INR"}, {"Idempotency-Key": str(uuid.uuid4())})
    order_id = ord_res["orderId"]
    att1 = http_json("POST", f"{BASE_URL}/v1/orders/{order_id}/attempts", {"simulateMode": "SUCCESS"}, {"Idempotency-Key": str(uuid.uuid4())})
    att1_id = att1["attemptId"]
    time.sleep(3)

    # Create a distinct additional successful collection in mock processor + local attempt row
    att2_id = str(uuid.uuid4())
    op2_id = f"op_{att2_id}"
    p2 = http_json("POST", f"{MOCK_URL}/payments", {"paymentId": att2_id, "orderId": order_id, "amountPaise": 10000, "currency": "INR", "externalOperationId": op2_id, "simulateMode": "SUCCESS"})
    psql(f"INSERT INTO payment_attempts (id, order_id, idempotency_key, external_operation_id, processor_ref, amount_paise, status, simulate_mode) VALUES ('{att2_id}', '{order_id}', 'k-{att2_id}', '{op2_id}', '{p2['processorRef']}', 10000, 'PENDING', 'SUCCESS');")

    # Deliver signed webhook for the additional collection (Scenario A)
    wh_payload = {"eventId": f"ev-{uuid.uuid4()}", "provider": "MOCK", "paymentId": att2_id, "operationId": op2_id, "processorRef": p2["processorRef"], "status": "SUCCEEDED", "amountPaise": 10000, "currency": "INR"}
    wh_res1 = send_signed_webhook(wh_payload)
    # Scenario B: Replay equivalent observation
    wh_res2 = send_signed_webhook(wh_payload)

    time.sleep(4)
    refund_row = psql(f"SELECT id, status, external_operation_id, processor_ref FROM refunds WHERE order_id = '{order_id}';")
    print(json.dumps({"orderId": order_id, "acceptedAttemptId": att1_id, "duplicateAttemptId": att2_id, "wh1": wh_res1, "wh2": wh_res2, "refund": refund_row}, indent=2))


if __name__ == "__main__":
    main()
