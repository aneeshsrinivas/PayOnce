from contextlib import closing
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
        for ext in ("", "-wal", "-shm", ".bak.v0", ".v1.bak"):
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
            with closing(sqlite3.connect(legacy_db.name)) as c:
                c.execute("CREATE TABLE payments (payment_id TEXT PRIMARY KEY, order_id TEXT NOT NULL, amount_paise INTEGER NOT NULL, status TEXT NOT NULL, processor_ref TEXT NOT NULL)")
                c.execute("CREATE TABLE refunds (refund_id TEXT PRIMARY KEY, payment_id TEXT NOT NULL, amount_paise INTEGER NOT NULL, status TEXT NOT NULL)")
                c.execute("INSERT INTO payments VALUES ('p-leg-1', 'o-leg-1', 10000, 'SUCCEEDED', 'mock_ref_leg1')")
                c.execute("INSERT INTO refunds VALUES ('r-leg-1', 'p-leg-1', 10000, 'SUCCEEDED')")
                c.execute("PRAGMA user_version = 0")
                c.commit()

            proc.init_db(legacy_db.name)
            proc.init_db(legacy_db.name)  # idempotent re-run

            with closing(sqlite3.connect(legacy_db.name)) as c:
                ver = c.execute("PRAGMA user_version").fetchone()[0]
                self.assertEqual(ver, 2)
                self.assertEqual(c.execute("PRAGMA integrity_check").fetchone()[0], "ok")
                row = c.execute("SELECT operation_id, amount_paise, currency, status FROM payments WHERE payment_id='p-leg-1'").fetchone()
                self.assertEqual(row, ("op_p-leg-1", 10000, "INR", "SUCCEEDED"))
                self.assertEqual(c.execute("SELECT COUNT(*) FROM refunds").fetchone()[0], 1)
        finally:
            for ext in ("", "-wal", "-shm", ".bak.v0", ".v1.bak"):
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
        self._exercise_http_refund("SUCCESS")

    def test_http_refund_response_loss_and_replay(self):
        self._exercise_http_refund("DROP")

    def _exercise_http_refund(self, mode):
        import http.client
        import json
        import threading
        from unittest.mock import patch
        original_conn = proc.get_conn
        original_payment = proc.create_payment
        original_refund = proc.create_refund
        db = self.tmp.name
        original_payment({"paymentId": "p-http", "orderId": "o-http", "amountPaise": 10000}, db)
        with patch.object(proc, "get_conn", side_effect=lambda path=db: original_conn(path)), \
             patch.object(proc, "create_refund", side_effect=lambda data: original_refund(data, db)):
            server = proc.ThreadingHTTPServer(("127.0.0.1", 0), proc.MockProcessorHandler)
            thread = threading.Thread(target=server.serve_forever, daemon=True)
            thread.start()
            try:
                request = {"refundId": "r-http", "refundOperationId": "refund_op_r-http", "paymentId": "p-http", "amountPaise": 10000, "simulateMode": mode}
                def call(method, path, payload=None):
                    with closing(http.client.HTTPConnection("127.0.0.1", server.server_port, timeout=5)) as client:
                        client.request(method, path, json.dumps(payload) if payload is not None else None, {"Content-Type": "application/json"})
                        response = client.getresponse()
                        return response.status, json.loads(response.read())
                if mode == "DROP":
                    with self.assertRaises(http.client.RemoteDisconnected):
                        call("POST", "/refunds", request)
                else:
                    self.assertEqual(call("POST", "/refunds", request)[0], 200)
                status, evidence = call("GET", "/refunds/r-http")
                self.assertEqual(status, 200)
                self.assertEqual(evidence["status"], "SUCCEEDED")
                self.assertEqual(evidence["refundOperationId"], "refund_op_r-http")
                self.assertEqual(evidence["paymentId"], "p-http")
                self.assertEqual(evidence["processorRef"], "ref_refund_r-http")
                self.assertEqual(call("POST", "/refunds", dict(request, simulateMode="SUCCESS")), (200, evidence))
                with closing(original_conn(db)) as conn:
                    self.assertEqual(conn.execute("SELECT COUNT(*) FROM refunds WHERE status='SUCCEEDED'").fetchone()[0], 1)
            finally:
                server.shutdown()
                server.server_close()
                thread.join(timeout=5)

    def test_ledger_pagination_and_invalid_cursor(self):
        import app
        with tempfile.TemporaryDirectory(ignore_cleanup_errors=True) as tmp:
            db = os.path.join(tmp, "page.db")
            app.init_db(db)
            for i in range(3):
                app.create_payment({"paymentId": f"p-{i}", "orderId": f"o-{i}", "amountPaise": 5000, "currency": "INR", "externalOperationId": f"op_{i}", "simulateMode": "SUCCESS"}, db_path=db)

            c1, b1 = app.list_ledger_items("payments", cursor=0, limit=2, db_path=db)
            self.assertEqual(c1, 200)
            self.assertEqual(len(b1["items"]), 2)
            self.assertTrue(b1["hasMore"])
            self.assertEqual(b1["nextCursor"], "2")

            c2, b2 = app.list_ledger_items("payments", cursor=2, limit=2, db_path=db)
            self.assertEqual(c2, 200)
            self.assertEqual(len(b2["items"]), 1)
            self.assertFalse(b2["hasMore"])

            c_bad, _ = app.list_ledger_items("payments", cursor=-1, limit=10, db_path=db)
            self.assertEqual(c_bad, 400)
            c_big, _ = app.list_ledger_items("payments", cursor=0, limit=101, db_path=db)
            self.assertEqual(c_big, 400)

    def test_server_span_context_manager_does_not_fail(self):
        from telemetry import start_server_span
        tid = "a" * 32
        psid = "b" * 16
        with start_server_span("POST", "/payments", {"traceparent": f"00-{tid}-{psid}-01"}):
            pass

    def test_server_span_in_memory_exporter_preserves_trace_and_parent(self):
        import telemetry
        from opentelemetry.sdk.trace import TracerProvider
        from opentelemetry.sdk.trace.export import SimpleSpanProcessor
        from opentelemetry.sdk.trace.export.in_memory_span_exporter import InMemorySpanExporter
        from opentelemetry.trace import SpanKind

        exporter = InMemorySpanExporter()
        provider = TracerProvider()
        provider.add_span_processor(SimpleSpanProcessor(exporter))
        orig_tracer = telemetry._tracer
        telemetry._tracer = provider.get_tracer("test.tracer")
        try:
            tid = "11112222333344445555666677778888"
            psid = "9999aaaabbbbcccc"
            with telemetry.start_server_span("POST", "/payments?foo=bar", {"traceparent": f"00-{tid}-{psid}-01"}) as span:
                self.assertIsNotNone(span)
            spans = exporter.get_finished_spans()
            self.assertEqual(len(spans), 1)
            finished = spans[0]
            self.assertEqual(finished.kind, SpanKind.SERVER)
            self.assertEqual(finished.name, "POST /payments")
            self.assertEqual(format(finished.context.trace_id, "032x"), tid)
            self.assertIsNotNone(finished.parent)
            self.assertEqual(format(finished.parent.span_id, "016x"), psid)
            self.assertTrue(finished.context.trace_flags.sampled)
        finally:
            telemetry._tracer = orig_tracer
            provider.shutdown()

    def test_telemetry_failure_does_not_interrupt_payment_processing(self):
        import app
        import telemetry

        class BrokenTracer:
            def start_as_current_span(self, *args, **kwargs):
                raise RuntimeError("simulated_otel_failure")

        orig_tracer = telemetry._tracer
        telemetry._tracer = BrokenTracer()
        try:
            with tempfile.TemporaryDirectory(ignore_cleanup_errors=True) as tmp:
                db = os.path.join(tmp, "otel_fail.db")
                app.init_db(db)
                with telemetry.start_server_span("POST", "/payments", {}) as span:
                    self.assertIsNone(span)
                    code, body = app.create_payment(
                        {"paymentId": "p-otel", "orderId": "o-otel", "amountPaise": 5000, "currency": "INR", "externalOperationId": "op-otel", "simulateMode": "SUCCESS"},
                        db_path=db,
                    )
                self.assertEqual(code, 200)
                self.assertEqual(body["status"], "SUCCEEDED")
        finally:
            telemetry._tracer = orig_tracer


if __name__ == "__main__":
    unittest.main()
