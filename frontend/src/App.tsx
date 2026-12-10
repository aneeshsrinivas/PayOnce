import { useEffect, useRef, useState } from "react";

const API_BASE = import.meta.env.VITE_API_BASE_URL || "http://localhost:8080";
const STORAGE_KEY = "payonce_active_checkout";

interface StoredCheckout {
  orderId: string;
  idempotencyKey: string;
  amountPaise: number;
}

export function App() {
  const [backendStatus, setBackendStatus] = useState<string>("checking...");
  const [orderId, setOrderId] = useState<string | null>(null);
  const [orderStatus, setOrderStatus] = useState<string | null>(null);
  const [amountPaise, setAmountPaise] = useState<number>(10000);
  const [busy, setBusy] = useState<boolean>(false);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);
  const inFlightRef = useRef<boolean>(false);

  useEffect(() => {
    fetch(`${API_BASE}/v1/health`)
      .then((res) => res.json())
      .then((data) => setBackendStatus(`${data.status} (${data.mode})`))
      .catch(() => setBackendStatus("unreachable"));
  }, []);

  // Recover checkout across page refreshes / tab reopen
  useEffect(() => {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) return;
    try {
      const saved: StoredCheckout = JSON.parse(raw);
      if (saved.orderId) {
        setOrderId(saved.orderId);
        setAmountPaise(saved.amountPaise || 10000);
        fetch(`${API_BASE}/v1/orders/${saved.orderId}`)
          .then((r) => (r.ok ? r.json() : Promise.reject(r.status)))
          .then((d) => setOrderStatus(d.status))
          .catch(() => setErrorMsg("Backend unavailable while recovering checkout. Please wait."));
      }
    } catch {
      localStorage.removeItem(STORAGE_KEY);
    }
  }, []);

  // Exponential backoff polling while PENDING
  useEffect(() => {
    if (!orderId || orderStatus !== "PENDING") return;
    const delays = [2000, 4000, 8000, 16000, 30000];
    let attempt = 0;
    let timer: number;

    const poll = () => {
      fetch(`${API_BASE}/v1/orders/${orderId}`)
        .then((r) => (r.ok ? r.json() : Promise.reject(r.status)))
        .then((d) => {
          setErrorMsg(null);
          setOrderStatus(d.status);
          if (d.status === "PENDING") {
            const delay = delays[Math.min(attempt++, delays.length - 1)] + Math.floor(Math.random() * 500);
            timer = window.setTimeout(poll, delay);
          }
        })
        .catch(() => {
          setErrorMsg("Backend temporarily unreachable; still checking...");
          timer = window.setTimeout(poll, 4000);
        });
    };
    timer = window.setTimeout(poll, delays[0]);
    return () => window.clearTimeout(timer);
  }, [orderId, orderStatus]);

  const createAndPay = async () => {
    if (inFlightRef.current || orderStatus === "PAID" || orderStatus === "PENDING") return;
    inFlightRef.current = true;
    setBusy(true);
    setErrorMsg(null);
    try {
      let currentOrderId = orderId;
      if (!currentOrderId) {
        const ordKey = crypto.randomUUID();
        const ordRes = await fetch(`${API_BASE}/v1/orders`, {
          method: "POST",
          headers: { "Content-Type": "application/json", "Idempotency-Key": ordKey },
          body: JSON.stringify({ stallId: "stall-demo", amountPaise }),
        });
        if (!ordRes.ok) throw new Error(`Order creation failed: ${ordRes.status}`);
        const ord = await ordRes.json();
        currentOrderId = ord.orderId;
        setOrderId(currentOrderId);
        setOrderStatus(ord.status);
        localStorage.setItem(STORAGE_KEY, JSON.stringify({ orderId: currentOrderId, idempotencyKey: ordKey, amountPaise }));
      }

      const attRes = await fetch(`${API_BASE}/v1/orders/${currentOrderId}/attempts`, {
        method: "POST",
        headers: { "Content-Type": "application/json", "Idempotency-Key": crypto.randomUUID() },
        body: JSON.stringify({ simulateMode: "SUCCESS" }),
      });
      if (!attRes.ok && attRes.status !== 409) {
        throw new Error(`Payment initiation failed: ${attRes.status}`);
      }
      const att = await attRes.json();
      if (att.orderStatus) setOrderStatus(att.orderStatus);
    } catch {
      setErrorMsg("Unable to reach backend. Payment outcome is unknown; please wait or refresh.");
    } finally {
      setBusy(false);
      inFlightRef.current = false;
    }
  };

  const startNewCheckout = () => {
    localStorage.removeItem(STORAGE_KEY);
    setOrderId(null);
    setOrderStatus(null);
    setErrorMsg(null);
  };

  const isPending = orderStatus === "PENDING";
  const isPaid = orderStatus === "PAID";
  const isTerminal = isPaid || orderStatus === "EXPIRED" || orderStatus === "NEEDS_RECONCILIATION";

  return (
    <main style={{ fontFamily: "system-ui, sans-serif", maxWidth: 480, margin: "2rem auto", padding: "1rem" }}>
      <p style={{ fontSize: 12, color: "#666", textTransform: "uppercase" }}>Sandbox Simulation — No Real Money</p>
      <h1>PayOnce Stall Checkout</h1>
      <p>Backend Health: <strong>{backendStatus}</strong></p>
      <hr />
      <p>Amount: <strong>INR {(amountPaise / 100).toFixed(2)}</strong></p>
      {orderId && <p>Order ID: <code data-testid="order-id">{orderId}</code></p>}
      {orderStatus && <p>Status: <strong data-testid="order-status">{orderStatus}</strong></p>}
      {isPending && <p style={{ color: "#b45309" }}>Checking your payment. Please do not pay again.</p>}
      {errorMsg && <p style={{ color: "#b91c1c" }}>{errorMsg}</p>}
      <div style={{ display: "flex", gap: "0.75rem", marginTop: "1rem" }}>
        {!isPaid && (
          <button onClick={createAndPay} disabled={busy || isPending || isPaid} data-testid="pay-button">
            {isPending ? "Checking payment..." : orderStatus === "FAILED" ? "Retry Payment (Sandbox)" : "Pay Now (Sandbox)"}
          </button>
        )}
        {isTerminal && (
          <button onClick={startNewCheckout} data-testid="new-checkout-button">
            New Checkout
          </button>
        )}
      </div>
    </main>
  );
}

export default App;
