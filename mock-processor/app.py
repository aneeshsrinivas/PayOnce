"""Independent HTTP Mock Payment Processor for PayOnce (Phase 2).
Uses SQLite WAL mode for transactional ledger persistence, atomic idempotency,
refund constraints, asynchronous settlement, and HMAC-SHA256 signed webhooks.
"""
from contextlib import closing
import hashlib
import hmac
import json
import os
import sqlite3
import threading
import time
import urllib.request
import uuid
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from telemetry import start_server_span

PORT = int(os.environ.get("MOCK_PROCESSOR_PORT", "8090"))
DB_PATH = os.environ.get("MOCK_LEDGER_DB", "/data/mock_ledger.db")
WEBHOOK_URL = os.environ.get("WEBHOOK_CALLBACK_URL", "http://host.docker.internal:8080/v1/webhooks/processor")
WEBHOOK_SECRET = os.environ.get("WEBHOOK_SECRET", "dev_sandbox_webhook_secret_change_me")
ALLOWED_MODES = {"SUCCESS", "FAILURE", "PENDING", "DROP", "UNAVAILABLE", "SETTLE_SUCCESS", "SETTLE_FAILURE"}
MAX_BODY_BYTES = 65536


def utc_now() -> str:
    return datetime.now(timezone.utc).isoformat()


def sha256(text: str) -> str:
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def sign_webhook(secret: str, ts: str, raw_body: str) -> str:
    msg = f"{ts}.{raw_body}".encode("utf-8")
    return hmac.new(secret.encode("utf-8"), msg, hashlib.sha256).hexdigest()


def get_conn(db_path: str = DB_PATH) -> sqlite3.Connection:
    conn = sqlite3.connect(db_path, timeout=5.0, isolation_level=None)
    conn.row_factory = sqlite3.Row
    conn.execute("PRAGMA foreign_keys = ON;")
    conn.execute("PRAGMA journal_mode = WAL;")
    conn.execute("PRAGMA busy_timeout = 5000;")
    return conn


def init_db(db_path: str = DB_PATH):
    os.makedirs(os.path.dirname(db_path) or ".", exist_ok=True)
    with closing(get_conn(db_path)) as conn:
        version = conn.execute("PRAGMA user_version").fetchone()[0]
        conn.execute("""
            CREATE TABLE IF NOT EXISTS payments (
                payment_id TEXT PRIMARY KEY,
                operation_id TEXT UNIQUE NOT NULL,
                order_id TEXT NOT NULL,
                amount_paise INTEGER NOT NULL CHECK (amount_paise > 0),
                currency TEXT NOT NULL CHECK (currency = 'INR'),
                status TEXT NOT NULL,
                processor_ref TEXT NOT NULL,
                request_hash TEXT NOT NULL,
                simulate_mode TEXT NOT NULL,
                settle_at REAL,
                target_status TEXT,
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL
            )
        """)
        conn.execute("""
            CREATE TABLE IF NOT EXISTS refunds (
                refund_id TEXT PRIMARY KEY,
                refund_operation_id TEXT UNIQUE NOT NULL,
                payment_id TEXT NOT NULL REFERENCES payments(payment_id),
                amount_paise INTEGER NOT NULL CHECK (amount_paise > 0),
                currency TEXT NOT NULL CHECK (currency = 'INR'),
                status TEXT NOT NULL,
                request_hash TEXT NOT NULL,
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL
            )
        """)
        conn.execute("""
            CREATE TABLE IF NOT EXISTS webhook_deliveries (
                event_id TEXT PRIMARY KEY,
                event_type TEXT NOT NULL,
                payment_id TEXT NOT NULL,
                payload TEXT NOT NULL,
                status TEXT NOT NULL DEFAULT 'PENDING',
                retry_count INTEGER NOT NULL DEFAULT 0,
                next_retry_at REAL NOT NULL,
                last_error TEXT,
                created_at TEXT NOT NULL
            )
        """)

        if version < 1:
            # Backup existing database before migrating legacy 5-column tables
            backup_path = f"{db_path}.bak.v{version}"
            if os.path.exists(db_path) and not os.path.exists(backup_path):
                with closing(sqlite3.connect(backup_path)) as bkp:
                    conn.backup(bkp)

            p_cols = {r["name"] for r in conn.execute("PRAGMA table_info(payments)").fetchall()}
            now = utc_now()
            if "operation_id" not in p_cols:
                conn.execute("ALTER TABLE payments ADD COLUMN operation_id TEXT")
                conn.execute("UPDATE payments SET operation_id = 'op_' || payment_id WHERE operation_id IS NULL")
            if "currency" not in p_cols:
                conn.execute("ALTER TABLE payments ADD COLUMN currency TEXT NOT NULL DEFAULT 'INR'")
            if "request_hash" not in p_cols:
                conn.execute("ALTER TABLE payments ADD COLUMN request_hash TEXT NOT NULL DEFAULT 'LEGACY'")
                conn.execute("UPDATE payments SET request_hash = 'LEGACY_' || payment_id WHERE request_hash = 'LEGACY'")
            if "simulate_mode" not in p_cols:
                conn.execute("ALTER TABLE payments ADD COLUMN simulate_mode TEXT NOT NULL DEFAULT 'LEGACY'")
            if "settle_at" not in p_cols:
                conn.execute("ALTER TABLE payments ADD COLUMN settle_at REAL")
            if "target_status" not in p_cols:
                conn.execute("ALTER TABLE payments ADD COLUMN target_status TEXT")
            if "created_at" not in p_cols:
                conn.execute("ALTER TABLE payments ADD COLUMN created_at TEXT NOT NULL DEFAULT ''")
                conn.execute("UPDATE payments SET created_at = ? WHERE created_at = ''", (now,))
            if "updated_at" not in p_cols:
                conn.execute("ALTER TABLE payments ADD COLUMN updated_at TEXT NOT NULL DEFAULT ''")
                conn.execute("UPDATE payments SET updated_at = ? WHERE updated_at = ''", (now,))
            conn.execute("CREATE UNIQUE INDEX IF NOT EXISTS uq_payments_operation_id ON payments(operation_id)")

            r_cols = {r["name"] for r in conn.execute("PRAGMA table_info(refunds)").fetchall()}
            if "refund_operation_id" not in r_cols:
                conn.execute("ALTER TABLE refunds ADD COLUMN refund_operation_id TEXT")
                conn.execute("UPDATE refunds SET refund_operation_id = refund_id WHERE refund_operation_id IS NULL")
            if "currency" not in r_cols:
                conn.execute("ALTER TABLE refunds ADD COLUMN currency TEXT NOT NULL DEFAULT 'INR'")
            if "request_hash" not in r_cols:
                conn.execute("ALTER TABLE refunds ADD COLUMN request_hash TEXT NOT NULL DEFAULT 'LEGACY'")
                conn.execute("UPDATE refunds SET request_hash = 'LEGACY_' || refund_id WHERE request_hash = 'LEGACY'")
            if "created_at" not in r_cols:
                conn.execute("ALTER TABLE refunds ADD COLUMN created_at TEXT NOT NULL DEFAULT ''")
                conn.execute("UPDATE refunds SET created_at = ? WHERE created_at = ''", (now,))
            if "updated_at" not in r_cols:
                conn.execute("ALTER TABLE refunds ADD COLUMN updated_at TEXT NOT NULL DEFAULT ''")
                conn.execute("UPDATE refunds SET updated_at = ? WHERE updated_at = ''", (now,))
            conn.execute("CREATE UNIQUE INDEX IF NOT EXISTS uq_refunds_operation_id ON refunds(refund_operation_id)")
            conn.execute("PRAGMA user_version = 1")

        version = conn.execute("PRAGMA user_version").fetchone()[0]
        if version < 2:
            if db_path != ":memory:" and os.path.exists(db_path):
                with closing(sqlite3.connect(f"{db_path}.v1.bak")) as bak_conn:
                    conn.backup(bak_conn)
            conn.execute("BEGIN IMMEDIATE")
            try:
                r_cols = {r["name"] for r in conn.execute("PRAGMA table_info(refunds)").fetchall()}
                if "processor_ref" not in r_cols:
                    conn.execute("ALTER TABLE refunds ADD COLUMN processor_ref TEXT")
                conn.execute("UPDATE refunds SET processor_ref = 'ref_refund_migrated_' || refund_id WHERE processor_ref IS NULL")
                conn.execute("PRAGMA user_version = 2")
                conn.execute("COMMIT")
            except Exception:
                conn.execute("ROLLBACK")
                raise


def create_payment(data: dict, db_path: str = DB_PATH) -> tuple[int, dict]:
    pid = data.get("paymentId") or str(uuid.uuid4())
    op_id = data.get("externalOperationId") or pid
    order_id = data.get("orderId")
    amount = data.get("amountPaise")
    currency = data.get("currency", "INR")
    mode = data.get("simulateMode", "SUCCESS")

    if not order_id or type(amount) is not int or amount <= 0 or currency != "INR" or mode not in ALLOWED_MODES:
        return 400, {"error": "invalid_payment_request"}
    if mode == "UNAVAILABLE":
        return 503, {"error": "processor_unavailable"}

    req_hash = sha256(f"{op_id}:{order_id}:{amount}:{currency}:{mode}")
    now = utc_now()

    with closing(get_conn(db_path)) as conn:
        conn.execute("BEGIN IMMEDIATE")
        try:
            row = conn.execute("SELECT * FROM payments WHERE operation_id = ?", (op_id,)).fetchone()
            if row is not None:
                conn.execute("COMMIT")
                if row["request_hash"] != req_hash:
                    return 422, {"error": "conflicting_operation_id"}
                return 200, _payment_dict(row)

            if mode in ("SUCCESS", "DROP"):
                status, settle_at, target = "SUCCEEDED", None, None
            elif mode == "FAILURE":
                status, settle_at, target = "FAILED", None, None
            elif mode in ("SETTLE_SUCCESS", "SETTLE_FAILURE"):
                delay_s = float(data.get("settleDelayMs", 500)) / 1000.0
                status, settle_at, target = "PENDING", time.time() + delay_s, ("SUCCEEDED" if mode == "SETTLE_SUCCESS" else "FAILED")
            else:
                status, settle_at, target = "PENDING", None, None

            pref = f"mock_ref_{pid[:8]}"
            conn.execute("""
                INSERT INTO payments (payment_id, operation_id, order_id, amount_paise, currency, status, processor_ref, request_hash, simulate_mode, settle_at, target_status, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """, (pid, op_id, order_id, amount, currency, status, pref, req_hash, mode, settle_at, target, now, now))
            row = conn.execute("SELECT * FROM payments WHERE payment_id = ?", (pid,)).fetchone()
            conn.execute("COMMIT")
            return 200, _payment_dict(row)
        except Exception:
            conn.execute("ROLLBACK")
            raise


def create_refund(data: dict, db_path: str = DB_PATH) -> tuple[int, dict]:
    rid = data.get("refundId") or str(uuid.uuid4())
    op_id = data.get("refundOperationId") or rid
    pid = data.get("paymentId")
    amount = data.get("amountPaise")
    currency = data.get("currency", "INR")
    mode = data.get("simulateMode", "SUCCESS")

    if not pid or type(amount) is not int or amount <= 0 or currency != "INR" or mode not in {"SUCCESS", "FAILURE", "PENDING", "DROP"}:
        return 400, {"error": "invalid_refund_request"}

    req_hash = sha256(f"{op_id}:{pid}:{amount}:{currency}")
    now = utc_now()

    with closing(get_conn(db_path)) as conn:
        conn.execute("BEGIN IMMEDIATE")
        try:
            existing = conn.execute("SELECT * FROM refunds WHERE refund_operation_id = ?", (op_id,)).fetchone()
            if existing is not None:
                conn.execute("COMMIT")
                if existing["request_hash"] != req_hash or existing["refund_id"] != rid:
                    return 422, {"error": "conflicting_refund_operation_id"}
                return 200, _refund_dict(existing)

            if conn.execute("SELECT 1 FROM refunds WHERE refund_id = ?", (rid,)).fetchone():
                conn.execute("COMMIT")
                return 422, {"error": "conflicting_refund_id"}
            pay = conn.execute("SELECT * FROM payments WHERE payment_id = ?", (pid,)).fetchone()
            if pay is None or pay["status"] != "SUCCEEDED":
                conn.execute("COMMIT")
                return 422, {"error": "original_payment_not_succeeded"}

            used = conn.execute(
                "SELECT COALESCE(SUM(amount_paise), 0) AS total FROM refunds WHERE payment_id = ? AND status IN ('SUCCEEDED', 'PENDING')",
                (pid,),
            ).fetchone()["total"]
            if used + amount > pay["amount_paise"]:
                conn.execute("COMMIT")
                return 422, {"error": "refund_exceeds_original_amount"}

            status = "SUCCEEDED" if mode in ("SUCCESS", "DROP") else ("FAILED" if mode == "FAILURE" else "PENDING")
            pref = f"ref_refund_{rid}"
            conn.execute("""
                INSERT INTO refunds (refund_id, refund_operation_id, payment_id, amount_paise, currency, status, processor_ref, request_hash, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """, (rid, op_id, pid, amount, currency, status, pref, req_hash, now, now))
            row = conn.execute("SELECT * FROM refunds WHERE refund_id = ?", (rid,)).fetchone()
            conn.execute("COMMIT")
            return 200, _refund_dict(row)
        except Exception:
            conn.execute("ROLLBACK")
            raise


def settle_and_deliver_once(db_path: str = DB_PATH, webhook_url: str = WEBHOOK_URL, secret: str = WEBHOOK_SECRET):
    now_ts = time.time()
    now_iso = utc_now()
    with closing(get_conn(db_path)) as conn:
        conn.execute("BEGIN IMMEDIATE")
        due = conn.execute(
            "SELECT * FROM payments WHERE status = 'PENDING' AND settle_at IS NOT NULL AND settle_at <= ? LIMIT 10",
            (now_ts,),
        ).fetchall()
        for p in due:
            conn.execute("UPDATE payments SET status = ?, updated_at = ? WHERE payment_id = ?",
                         (p["target_status"], now_iso, p["payment_id"]))
            ev_id = f"evt_{uuid.uuid4().hex[:12]}"
            payload = json.dumps({
                "eventId": ev_id,
                "provider": "MOCK",
                "eventType": "PAYMENT_" + p["target_status"],
                "paymentId": p["payment_id"],
                "operationId": p["operation_id"],
                "processorRef": p["processor_ref"],
                "amountPaise": p["amount_paise"],
                "currency": p["currency"],
                "status": p["target_status"],
            })
            conn.execute("""
                INSERT INTO webhook_deliveries (event_id, event_type, payment_id, payload, status, retry_count, next_retry_at, created_at)
                VALUES (?, ?, ?, ?, 'PENDING', 0, ?, ?)
            """, (ev_id, "PAYMENT_" + p["target_status"], p["payment_id"], payload, now_ts, now_iso))
        conn.execute("COMMIT")

    with closing(get_conn(db_path)) as conn:
        deliveries = conn.execute(
            "SELECT * FROM webhook_deliveries WHERE status = 'PENDING' AND next_retry_at <= ? LIMIT 10",
            (time.time(),),
        ).fetchall()
    for d in deliveries:
        ts_str = str(int(time.time()))
        sig = sign_webhook(secret, ts_str, d["payload"])
        req = urllib.request.Request(
            webhook_url,
            data=d["payload"].encode("utf-8"),
            headers={"Content-Type": "application/json", "X-Webhook-Signature": sig, "X-Webhook-Timestamp": ts_str},
            method="POST",
        )
        try:
            with urllib.request.urlopen(req, timeout=3.0) as resp:
                if 200 <= resp.status < 300:
                    with closing(get_conn(db_path)) as conn:
                        conn.execute("UPDATE webhook_deliveries SET status = 'DELIVERED' WHERE event_id = ?", (d["event_id"],))
        except Exception as e:
            retries = d["retry_count"] + 1
            backoff = min(30, 2 ** retries)
            with closing(get_conn(db_path)) as conn:
                conn.execute(
                    "UPDATE webhook_deliveries SET retry_count = ?, next_retry_at = ?, last_error = ? WHERE event_id = ?",
                    (retries, time.time() + backoff, str(e)[:200], d["event_id"]),
                )


def _payment_dict(r) -> dict:
    return {
        "provider": "MOCK",
        "paymentId": r["payment_id"],
        "operationId": r["operation_id"],
        "orderId": r["order_id"],
        "amountPaise": r["amount_paise"],
        "currency": r["currency"],
        "status": r["status"],
        "processorRef": r["processor_ref"],
        "createdAt": r["created_at"],
        "updatedAt": r["updated_at"],
    }


def _refund_dict(r) -> dict:
    return {
        "provider": "MOCK",
        "refundId": r["refund_id"],
        "refundOperationId": r["refund_operation_id"],
        "paymentId": r["payment_id"],
        "amountPaise": r["amount_paise"],
        "currency": r["currency"],
        "status": r["status"],
        "processorRef": r["processor_ref"],
        "createdAt": r["created_at"],
        "updatedAt": r["updated_at"],
    }


def list_ledger_items(table: str, cursor: int = 0, limit: int = 50, db_path: str = DB_PATH) -> tuple[int, dict]:
    if cursor < 0 or limit < 1 or limit > 100:
        return 400, {"error": "invalid_pagination_params"}
    order_col = "payment_id" if table == "payments" else "refund_id"
    mapper = _payment_dict if table == "payments" else _refund_dict
    with closing(get_conn(db_path)) as conn:
        rows = conn.execute(
            f"SELECT * FROM {table} ORDER BY created_at ASC, {order_col} ASC LIMIT ? OFFSET ?",
            (limit + 1, cursor),
        ).fetchall()
    has_more = len(rows) > limit
    items = [mapper(r) for r in rows[:limit]]
    next_cursor = str(cursor + limit) if has_more else None
    return 200, {"items": items, "nextCursor": next_cursor, "hasMore": has_more}


class MockProcessorHandler(BaseHTTPRequestHandler):
    def _send_json(self, status: int, payload: dict):
        body = json.dumps(payload).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _read_json(self) -> dict | None:
        length = int(self.headers.get("Content-Length", "0"))
        if length > MAX_BODY_BYTES:
            return None
        raw = self.rfile.read(length) if length > 0 else b"{}"
        return json.loads(raw.decode("utf-8"))

    def do_GET(self):
        with start_server_span("GET", self.path, self.headers):
            self._do_GET_inner()

    def _do_GET_inner(self):
        try:
            if self.path == "/health":
                return self._send_json(200, {"status": "UP", "service": "mock-processor", "storage": "sqlite-wal"})
            if self.path == "/ledger":
                with closing(get_conn()) as conn:
                    payments = {r["payment_id"]: _payment_dict(r) for r in conn.execute("SELECT * FROM payments")}
                    refunds = {r["refund_id"]: _refund_dict(r) for r in conn.execute("SELECT * FROM refunds")}
                return self._send_json(200, {"payments": payments, "refunds": refunds})
            if self.path.startswith("/internal/ledger/payments") or self.path.startswith("/internal/ledger/refunds"):
                expected_token = os.environ.get("INTERNAL_LEDGER_TOKEN", "dev_internal_ledger_token_change_me")
                provided_token = self.headers.get("X-Internal-Token", "")
                if not provided_token or not hmac.compare_digest(provided_token, expected_token):
                    return self._send_json(401, {"error": "unauthorized_internal_ledger_access"})
                from urllib.parse import urlparse, parse_qs
                parsed = urlparse(self.path)
                qs = parse_qs(parsed.query)
                try:
                    cursor = int(qs.get("cursor", ["0"])[0])
                    limit = int(qs.get("limit", ["50"])[0])
                except ValueError:
                    return self._send_json(400, {"error": "invalid_pagination_params"})
                table = "payments" if parsed.path.endswith("/payments") else "refunds"
                code, body = list_ledger_items(table, cursor=cursor, limit=limit)
                return self._send_json(code, body)
            if self.path.startswith("/payments/"):
                pid = self.path.split("/payments/", 1)[1]
                with closing(get_conn()) as conn:
                    r = conn.execute("SELECT * FROM payments WHERE payment_id = ? OR operation_id = ?", (pid, pid)).fetchone()
                return self._send_json(200, _payment_dict(r)) if r else self._send_json(404, {"error": "payment_not_found"})
            if self.path.startswith("/refunds/"):
                rid = self.path.split("/refunds/", 1)[1]
                with closing(get_conn()) as conn:
                    r = conn.execute("SELECT * FROM refunds WHERE refund_id = ? OR refund_operation_id = ?", (rid, rid)).fetchone()
                return self._send_json(200, _refund_dict(r)) if r else self._send_json(404, {"error": "refund_not_found"})
            return self._send_json(404, {"error": "not_found"})
        except Exception as e:
            print(f"GET {self.path} error: {e}", flush=True)
            return self._send_json(500, {"error": "internal_processor_error"})

    def do_POST(self):
        with start_server_span("POST", self.path, self.headers):
            self._do_POST_inner()

    def _do_POST_inner(self):
        try:
            data = self._read_json()
            if data is None:
                return self._send_json(413, {"error": "payload_too_large"})
            if self.path == "/payments":
                delay_ms = int(data.get("delayMs", 0))
                if delay_ms > 0:
                    time.sleep(delay_ms / 1000.0)
                code, body = create_payment(data)
                if code == 200 and data.get("simulateMode") == "DROP":
                    self.connection.close()
                    return
                return self._send_json(code, body)
            if self.path == "/refunds":
                code, body = create_refund(data)
                if code == 200 and data.get("simulateMode") == "DROP":
                    self.close_connection = True
                    return
                return self._send_json(code, body)
            return self._send_json(404, {"error": "not_found"})
        except Exception as e:
            print(f"POST {self.path} error: {e}", flush=True)
            return self._send_json(500, {"error": "internal_processor_error"})


def background_loop():
    while True:
        try:
            settle_and_deliver_once()
        except Exception:
            pass
        time.sleep(0.5)


if __name__ == "__main__":
    init_db()
    threading.Thread(target=background_loop, daemon=True).start()
    server = ThreadingHTTPServer(("0.0.0.0", PORT), MockProcessorHandler)
    print(f"Mock processor (SQLite WAL + signed webhooks) listening on port {PORT}", flush=True)
    server.serve_forever()
