import { useEffect, useRef, useState } from "react";

const API_BASE = import.meta.env.VITE_API_BASE_URL || "http://localhost:8080";
const STORAGE_KEY = "payonce_active_checkout";
const PAY_ALLOWED_STATES = new Set(["CREATED", "FAILED"]);
const POLL_STATES = new Set(["PENDING", "NEEDS_RECONCILIATION"]);

interface StoredCheckout {
  orderIdempotencyKey: string;
  orderId: string | null;
  attemptIdempotencyKey: string | null;
  submissionUncertain?: boolean;
  amountPaise: number;
}

export function App() {
  const [backendStatus, setBackendStatus] = useState<string>("checking...");
  const [orderId, setOrderId] = useState<string | null>(null);
  const [orderStatus, setOrderStatus] = useState<string | null>(null);
  const [amountPaise, setAmountPaise] = useState<number>(10000);
  const [uncertain, setUncertain] = useState(false);
  const [recovering, setRecovering] = useState<boolean>(false);
  const [busy, setBusy] = useState<boolean>(false);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);
  const inFlightRef = useRef<boolean>(false);
  const checkoutEpochRef = useRef<number>(0);

  useEffect(() => {
    fetch(`${API_BASE}/v1/health`)
      .then((res) => res.json())
      .then((data) => setBackendStatus(`${data.status} (${data.mode})`))
      .catch(() => setBackendStatus("unreachable"));
  }, []);

  // Recover checkout across page refreshes / tab reopen (even if orderId was not yet saved)
  useEffect(() => {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) return;
    const epoch = checkoutEpochRef.current;
    try {
      const saved: StoredCheckout = JSON.parse(raw);
      setUncertain(Boolean(saved.submissionUncertain));
      setAmountPaise(saved.amountPaise || 10000);
      if (saved.orderId) {
        setOrderId(saved.orderId);
        setRecovering(true);
        fetch(`${API_BASE}/v1/orders/${saved.orderId}`)
          .then((r) => (r.ok ? r.json() : Promise.reject(r.status)))
          .then((d) => {
            if (checkoutEpochRef.current !== epoch) return;
            setOrderStatus(d.status);
            setRecovering(false);
          })
          .catch(() => {
            if (checkoutEpochRef.current !== epoch) return;
            setUncertain(true); // Connectivity is not processor evidence
            setRecovering(false);
            setErrorMsg("Backend unavailable while recovering checkout; retrying...");
          });
      }
    } catch {
      localStorage.removeItem(STORAGE_KEY);
    }
  }, []);

  // Exponential backoff polling (2s, 4s, 8s, 16s, max 30s + bounded jitter) for PENDING & NEEDS_RECONCILIATION
  useEffect(() => {
    if (!orderId || (!uncertain && (!orderStatus || !POLL_STATES.has(orderStatus)))) return;
    const epoch = checkoutEpochRef.current;
    const delays = [2000, 4000, 8000, 16000, 30000];
    let attempt = 0;
    let timer: number | undefined;
    let cancelled = false;

    const poll = () => {
      if (cancelled || checkoutEpochRef.current !== epoch) return;
      fetch(`${API_BASE}/v1/orders/${orderId}`)
        .then((r) => (r.ok ? r.json() : Promise.reject(r.status)))
        .then((d) => {
          if (cancelled || checkoutEpochRef.current !== epoch) return;
          setErrorMsg(null);
          setOrderStatus(d.status);
          // Resolve uncertainty automatically only when the server confirms a
          // non-retryable state. FAILED/CREATED require replay of the saved key.
          if (!PAY_ALLOWED_STATES.has(d.status)) {
            const raw = localStorage.getItem(STORAGE_KEY);
            if (raw) {
              const saved: StoredCheckout = JSON.parse(raw);
              if (saved.orderId === orderId) {
                saved.submissionUncertain = false;
                localStorage.setItem(STORAGE_KEY, JSON.stringify(saved));
              }
            }
            setUncertain(false);
          }
          if (POLL_STATES.has(d.status) || (uncertain && PAY_ALLOWED_STATES.has(d.status))) {
            const base = delays[Math.min(attempt++, delays.length - 1)];
            const jitter = Math.floor(Math.random() * 500);
            const delay = Math.min(30000, base + jitter);
            timer = window.setTimeout(poll, delay);
          }
        })
        .catch(() => {
          if (cancelled || checkoutEpochRef.current !== epoch) return;
          setErrorMsg("Backend temporarily unreachable; still checking...");
          timer = window.setTimeout(poll, 4000);
        });
    };
    timer = window.setTimeout(poll, delays[0]);
    return () => {
      cancelled = true;
      if (timer !== undefined) window.clearTimeout(timer);
    };
  }, [orderId, orderStatus, uncertain]);

  const createAndPay = async () => {
    if (inFlightRef.current || recovering) return;
    if (orderStatus && !PAY_ALLOWED_STATES.has(orderStatus) && !uncertain) return;
    inFlightRef.current = true;
    setBusy(true);
    setErrorMsg(null);
    const epoch = checkoutEpochRef.current;

    try {
      const raw = localStorage.getItem(STORAGE_KEY);
      let stored: StoredCheckout = raw
        ? JSON.parse(raw)
        : { orderIdempotencyKey: crypto.randomUUID(), orderId: null, attemptIdempotencyKey: null, amountPaise };

      // Persist orderIdempotencyKey BEFORE sending POST /v1/orders (DEF-005)
      if (!raw) {
        localStorage.setItem(STORAGE_KEY, JSON.stringify(stored));
      }

      if (!stored.orderId) {
        const ordRes = await fetch(`${API_BASE}/v1/orders`, {
          method: "POST",
          headers: { "Content-Type": "application/json", "Idempotency-Key": stored.orderIdempotencyKey },
          body: JSON.stringify({ stallId: "stall-demo", amountPaise: stored.amountPaise }),
        });
        if (!ordRes.ok) throw new Error(`Order creation failed: ${ordRes.status}`);
        const ord = await ordRes.json();
        if (checkoutEpochRef.current !== epoch) return;
        stored.orderId = ord.orderId;
        setOrderId(ord.orderId);
        setOrderStatus(ord.status);
        localStorage.setItem(STORAGE_KEY, JSON.stringify(stored));
      }

      // Persist attemptIdempotencyKey BEFORE sending POST /attempts (DEF-006)
      if (!stored.attemptIdempotencyKey || (orderStatus === "FAILED" && !stored.submissionUncertain)) {
        stored.attemptIdempotencyKey = crypto.randomUUID();
        localStorage.setItem(STORAGE_KEY, JSON.stringify(stored));
      }

      stored.submissionUncertain = true;
      localStorage.setItem(STORAGE_KEY, JSON.stringify(stored));
      setUncertain(true);
      const attRes = await fetch(`${API_BASE}/v1/orders/${stored.orderId}/attempts`, {
        method: "POST",
        headers: { "Content-Type": "application/json", "Idempotency-Key": stored.attemptIdempotencyKey },
        body: JSON.stringify({ simulateMode: "SUCCESS" }),
      });
      if (!attRes.ok && attRes.status !== 409) {
        throw new Error(`Payment initiation failed: ${attRes.status}`);
      }
      const att = await attRes.json();
      if (checkoutEpochRef.current !== epoch) return;
      if (att.orderStatus) setOrderStatus(att.orderStatus);
      stored.submissionUncertain = false;
      localStorage.setItem(STORAGE_KEY, JSON.stringify(stored));
      setUncertain(false);
    } catch {
      setErrorMsg("Unable to reach backend. Payment outcome is unknown; please wait or refresh.");
    } finally {
      setBusy(false);
      inFlightRef.current = false;
    }
  };

  const startNewCheckout = () => {
    checkoutEpochRef.current += 1;
    localStorage.removeItem(STORAGE_KEY);
    setOrderId(null);
    setOrderStatus(null);
    setErrorMsg(null);
    setRecovering(false);
    setUncertain(false);
  };

  const canPay = !recovering && !busy && (!orderId || (orderStatus !== null && PAY_ALLOWED_STATES.has(orderStatus)));
  const isUnresolved = orderStatus !== null && POLL_STATES.has(orderStatus);
  const canStartNew = orderStatus === "PAID" || orderStatus === "EXPIRED" || orderStatus === "CANCELLED";

  return (
    <main style={{ fontFamily: "system-ui, sans-serif", maxWidth: 480, margin: "2rem auto", padding: "1rem" }}>
      <p style={{ fontSize: 12, color: "#666", textTransform: "uppercase" }}>Sandbox Simulation — No Real Money</p>
      <h1>PayOnce Stall Checkout</h1>
      <p>Backend Health: <strong>{backendStatus}</strong></p>
      <hr />
      <p>Amount: <strong>INR {(amountPaise / 100).toFixed(2)}</strong></p>
      {orderId && <p>Order ID: <code data-testid="order-id">{orderId}</code></p>}
      {orderStatus && <p>Status: <strong data-testid="order-status">{orderStatus}</strong></p>}
      {(isUnresolved || uncertain) && <p style={{ color: "#b45309" }}>Checking your payment. Please do not pay again.</p>}
      {errorMsg && <p style={{ color: "#b91c1c" }}>{errorMsg}</p>}
      <div style={{ display: "flex", gap: "0.75rem", marginTop: "1rem" }}>
        {orderStatus !== "PAID" && (
          <button onClick={createAndPay} disabled={!canPay} data-testid="pay-button">
            {isUnresolved ? "Checking payment..." : uncertain ? "Recover existing payment" : orderStatus === "FAILED" ? "Retry Payment (Sandbox)" : "Pay Now (Sandbox)"}
          </button>
        )}
        {canStartNew && (
          <button onClick={startNewCheckout} data-testid="new-checkout-button">
            New Checkout
          </button>
        )}
      </div>
    </main>
  );
}

export default App;
