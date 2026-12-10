"""Independent HTTP Mock Payment Processor for PayOnce (Stage 1-2).
Uses SQLite for transactional, crash-safe ledger persistence across restarts
and container recreation.
"""
import json
import os
import sqlite3
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PORT = int(os.environ.get("MOCK_PROCESSOR_PORT", "8090"))
DB_PATH = os.environ.get("MOCK_LEDGER_DB", "/data/mock_ledger.db")
LOCK = threading.Lock()


def init_db():
    os.makedirs(os.path.dirname(DB_PATH), exist_ok=True)
    with sqlite3.connect(DB_PATH) as conn:
        conn.execute("""
            CREATE TABLE IF NOT EXISTS payments (
                payment_id TEXT PRIMARY KEY,
                order_id TEXT NOT NULL,
                amount_paise INTEGER NOT NULL,
                status TEXT NOT NULL,
                processor_ref TEXT NOT NULL
            )
        """)
        conn.execute("""
            CREATE TABLE IF NOT EXISTS refunds (
                refund_id TEXT PRIMARY KEY,
                payment_id TEXT NOT NULL,
                amount_paise INTEGER NOT NULL,
                status TEXT NOT NULL
            )
        """)
        conn.commit()


init_db()


class MockProcessorHandler(BaseHTTPRequestHandler):
    def _send_json(self, status: int, payload: dict):
        body = json.dumps(payload).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _read_json(self) -> dict:
        length = int(self.headers.get("Content-Length", "0"))
        raw = self.rfile.read(length) if length > 0 else b"{}"
        return json.loads(raw.decode("utf-8"))

    def do_GET(self):
        if self.path == "/health":
            return self._send_json(200, {"status": "UP", "service": "mock-processor", "storage": "sqlite"})
        if self.path == "/ledger":
            with LOCK, sqlite3.connect(DB_PATH) as conn:
                payments = {
                    r[0]: {"paymentId": r[0], "orderId": r[1], "amountPaise": r[2], "status": r[3], "processorRef": r[4]}
                    for r in conn.execute("SELECT payment_id, order_id, amount_paise, status, processor_ref FROM payments")
                }
                refunds = {
                    r[0]: {"refundId": r[0], "paymentId": r[1], "amountPaise": r[2], "status": r[3]}
                    for r in conn.execute("SELECT refund_id, payment_id, amount_paise, status FROM refunds")
                }
            return self._send_json(200, {"payments": payments, "refunds": refunds})
        if self.path.startswith("/payments/"):
            pid = self.path.split("/payments/", 1)[1]
            with LOCK, sqlite3.connect(DB_PATH) as conn:
                r = conn.execute(
                    "SELECT payment_id, order_id, amount_paise, status, processor_ref FROM payments WHERE payment_id = ?",
                    (pid,),
                ).fetchone()
            if not r:
                return self._send_json(404, {"error": "payment_not_found"})
            return self._send_json(200, {"paymentId": r[0], "orderId": r[1], "amountPaise": r[2], "status": r[3], "processorRef": r[4]})
        return self._send_json(404, {"error": "not_found"})

    def do_POST(self):
        data = self._read_json()
        if self.path == "/payments":
            pid = data.get("paymentId") or str(uuid.uuid4())
            mode = data.get("simulateMode", "SUCCESS")
            delay_ms = int(data.get("delayMs", 0))
            if delay_ms > 0:
                time.sleep(delay_ms / 1000.0)
            if mode == "UNAVAILABLE":
                return self._send_json(503, {"error": "processor_unavailable"})
            status = "SUCCEEDED" if mode in ("SUCCESS", "DROP") else ("FAILED" if mode == "FAILURE" else "PENDING")
            pref = f"mock_ref_{pid[:8]}"
            with LOCK, sqlite3.connect(DB_PATH) as conn:
                conn.execute(
                    "INSERT OR IGNORE INTO payments (payment_id, order_id, amount_paise, status, processor_ref) VALUES (?, ?, ?, ?, ?)",
                    (pid, data.get("orderId", ""), int(data.get("amountPaise", 0)), status, pref),
                )
                conn.commit()
            record = {"paymentId": pid, "orderId": data.get("orderId"), "amountPaise": data.get("amountPaise"), "status": status, "processorRef": pref}
            if mode == "DROP":
                self.connection.close()
                return
            return self._send_json(200, record)

        if self.path == "/refunds":
            rid = data.get("refundId") or str(uuid.uuid4())
            mode = data.get("simulateMode", "SUCCESS")
            if mode == "TIMEOUT":
                time.sleep(2.0)
                return self._send_json(504, {"error": "refund_timeout"})
            status = "SUCCEEDED" if mode == "SUCCESS" else "FAILED"
            with LOCK, sqlite3.connect(DB_PATH) as conn:
                conn.execute(
                    "INSERT OR IGNORE INTO refunds (refund_id, payment_id, amount_paise, status) VALUES (?, ?, ?, ?)",
                    (rid, data.get("paymentId", ""), int(data.get("amountPaise", 0)), status),
                )
                conn.commit()
            return self._send_json(200, {"refundId": rid, "paymentId": data.get("paymentId"), "amountPaise": data.get("amountPaise"), "status": status})

        return self._send_json(404, {"error": "not_found"})


if __name__ == "__main__":
    server = ThreadingHTTPServer(("0.0.0.0", PORT), MockProcessorHandler)
    print(f"Mock processor (SQLite) listening on port {PORT}", flush=True)
    server.serve_forever()
