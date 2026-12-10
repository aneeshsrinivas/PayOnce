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
                self.assertEqual(ver, 1)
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


if __name__ == "__main__":
    unittest.main()
