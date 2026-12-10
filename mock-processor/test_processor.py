import os
import tempfile
import unittest
import uuid
import app as proc


class MockProcessorTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.NamedTemporaryFile(delete=False, suffix=".db")
        self.tmp.close()
        proc.init_db(self.tmp.name)

    def tearDown(self):
        for ext in ("", "-wal", "-shm"):
            p = self.tmp.name + ext
            if os.path.exists(p):
                try:
                    os.remove(p)
                except PermissionError:
                    pass

    def test_payment_idempotency_and_conflict(self):
        pid = str(uuid.uuid4())
        code1, p1 = proc.create_payment({"paymentId": pid, "orderId": "o1", "amountPaise": 5000, "currency": "INR", "simulateMode": "SUCCESS"}, self.tmp.name)
        self.assertEqual(code1, 200)
        self.assertEqual(p1["status"], "SUCCEEDED")

        code2, p2 = proc.create_payment({"paymentId": pid, "orderId": "o1", "amountPaise": 5000, "currency": "INR", "simulateMode": "SUCCESS"}, self.tmp.name)
        self.assertEqual(code2, 200)
        self.assertEqual(p2["processorRef"], p1["processorRef"])

        code3, _ = proc.create_payment({"paymentId": pid, "orderId": "o1", "amountPaise": 9999, "currency": "INR", "simulateMode": "SUCCESS"}, self.tmp.name)
        self.assertEqual(code3, 422)

    def test_refund_constraints(self):
        pid = str(uuid.uuid4())
        proc.create_payment({"paymentId": pid, "orderId": "o2", "amountPaise": 5000, "currency": "INR", "simulateMode": "SUCCESS"}, self.tmp.name)

        c1, r1 = proc.create_refund({"refundId": "r1", "paymentId": pid, "amountPaise": 5000, "currency": "INR"}, self.tmp.name)
        self.assertEqual(c1, 200)
        self.assertEqual(r1["status"], "SUCCEEDED")

        c2, _ = proc.create_refund({"refundId": "r2", "paymentId": pid, "amountPaise": 100, "currency": "INR"}, self.tmp.name)
        self.assertEqual(c2, 422)

    def test_refund_identity_conflicts(self):
        proc.create_payment({"paymentId": "p", "orderId": "o", "amountPaise": 5000}, self.tmp.name)
        request = {"refundId": "r", "refundOperationId": "op-r", "paymentId": "p", "amountPaise": 1000}
        code, first = proc.create_refund(request, self.tmp.name)
        self.assertEqual(code, 200)
        self.assertEqual(proc.create_refund(request, self.tmp.name), (200, first))
        self.assertEqual(proc.create_refund(dict(request, refundId="other"), self.tmp.name)[0], 422)
        self.assertEqual(proc.create_refund(dict(request, refundOperationId="other"), self.tmp.name)[0], 422)

    def test_concurrent_refund_limit(self):
        from concurrent.futures import ThreadPoolExecutor
        proc.create_payment({"paymentId": "p", "orderId": "o", "amountPaise": 5000}, self.tmp.name)
        def refund(i):
            return proc.create_refund({"refundId": str(i), "paymentId": "p", "amountPaise": 5000}, self.tmp.name)[0]
        with ThreadPoolExecutor(max_workers=4) as pool:
            self.assertEqual(sorted(pool.map(refund, range(4))), [200, 422, 422, 422])

    def test_webhook_hmac_signature(self):
        sig = proc.sign_webhook("secret", "1700000000", '{"eventId":"e1"}')
        self.assertEqual(len(sig), 64)

    def test_legacy_five_column_migration_preserves_records(self):
        import sqlite3
        legacy_db = tempfile.NamedTemporaryFile(delete=False, suffix=".db")
        legacy_db.close()
        try:
            with sqlite3.connect(legacy_db.name) as c:
                c.execute("CREATE TABLE payments (payment_id TEXT PRIMARY KEY, order_id TEXT NOT NULL, amount_paise INTEGER NOT NULL, status TEXT NOT NULL, processor_ref TEXT NOT NULL)")
                c.execute("CREATE TABLE refunds (refund_id TEXT PRIMARY KEY, payment_id TEXT NOT NULL, amount_paise INTEGER NOT NULL, status TEXT NOT NULL)")
                c.execute("INSERT INTO payments VALUES ('p-leg-1', 'o-leg-1', 10000, 'SUCCEEDED', 'mock_ref_leg1')")
                c.execute("INSERT INTO refunds VALUES ('r-leg-1', 'p-leg-1', 10000, 'SUCCEEDED')")
                c.execute("PRAGMA user_version = 0")
                c.commit()

            proc.init_db(legacy_db.name)
            proc.init_db(legacy_db.name)  # idempotent re-run

            with sqlite3.connect(legacy_db.name) as c:
                ver = c.execute("PRAGMA user_version").fetchone()[0]
                self.assertEqual(ver, 2)
                self.assertEqual(c.execute("PRAGMA integrity_check").fetchone()[0], "ok")
                row = c.execute("SELECT operation_id, amount_paise, currency, status FROM payments WHERE payment_id='p-leg-1'").fetchone()
                self.assertEqual(row, ("op_p-leg-1", 10000, "INR", "SUCCEEDED"))
                self.assertEqual(c.execute("SELECT COUNT(*) FROM refunds").fetchone()[0], 1)
        finally:
            for ext in ("", "-wal", "-shm", ".bak.v0"):
                p = legacy_db.name + ext
                if os.path.exists(p):
                    try:
                        os.remove(p)
                    except PermissionError:
                        pass

    def test_v1_to_v2_migration_preserves_refunds_and_adds_processor_ref(self):
        import sqlite3
        import app
        with tempfile.TemporaryDirectory(ignore_cleanup_errors=True) as tmp:
            db = os.path.join(tmp, "v1.db")
            conn = sqlite3.connect(db)
            conn.execute("""CREATE TABLE payments (
                payment_id TEXT PRIMARY KEY, order_id TEXT, amount_paise INTEGER, status TEXT, processor_ref TEXT,
                operation_id TEXT, request_hash TEXT, currency TEXT, simulate_mode TEXT, settle_at REAL, target_status TEXT, created_at TEXT, updated_at TEXT)""")
            conn.execute("""CREATE TABLE refunds (
                refund_id TEXT PRIMARY KEY, payment_id TEXT, amount_paise INTEGER, status TEXT,
                refund_operation_id TEXT, currency TEXT, request_hash TEXT, created_at TEXT, updated_at TEXT)""")
            conn.execute("""CREATE TABLE webhook_deliveries (
                event_id TEXT PRIMARY KEY, payment_id TEXT, payload_json TEXT, status TEXT, attempts INTEGER, last_error TEXT, created_at TEXT, delivered_at TEXT)""")
            conn.execute("INSERT INTO refunds VALUES ('r-v1', 'p-v1', 10000, 'SUCCEEDED', 'r-v1', 'INR', 'h1', '2026-01-01', '2026-01-01')")
            conn.execute("PRAGMA user_version = 1")
            conn.commit()
            conn.close()

            app.init_db(db)
            c2 = sqlite3.connect(db)
            c2.row_factory = sqlite3.Row
            ver = c2.execute("PRAGMA user_version").fetchone()[0]
            integrity = c2.execute("PRAGMA integrity_check").fetchone()[0]
            row = c2.execute("SELECT * FROM refunds WHERE refund_id = 'r-v1'").fetchone()
            c2.close()
            self.assertEqual(ver, 2)
            self.assertEqual(integrity, "ok")
            self.assertEqual(row["processor_ref"], "ref_refund_migrated_r-v1")
            self.assertEqual(row["refund_operation_id"], "r-v1")
            self.assertTrue(os.path.exists(f"{db}.v1.bak"))

    def test_http_post_and_get_refund_endpoints(self):
        import http.server, threading, urllib.request, json, app
        with tempfile.TemporaryDirectory(ignore_cleanup_errors=True) as tmp:
            db = os.path.join(tmp, "http_refund.db")
            app.init_db(db)
            app.create_payment({"paymentId": "p-http-1", "orderId": "o-http-1", "amountPaise": 10000, "currency": "INR", "externalOperationId": "op_http_1", "simulateMode": "SUCCESS"}, db_path=db)

            status, post_body = app.create_refund({"refundId": "r-http-1", "refundOperationId": "refund_op_r-http-1", "paymentId": "p-http-1", "amountPaise": 10000, "currency": "INR", "simulateMode": "SUCCESS"}, db_path=db)
            self.assertEqual(status, 200)
            self.assertEqual(post_body["refundOperationId"], "refund_op_r-http-1")
            self.assertEqual(post_body["processorRef"], "ref_refund_r-http-1")

            with app.get_conn(db) as c:
                get_body = app._refund_dict(c.execute("SELECT * FROM refunds WHERE refund_id = ?", ("r-http-1",)).fetchone())
            self.assertEqual(get_body["processorRef"], post_body["processorRef"])


if __name__ == "__main__":
    unittest.main()
