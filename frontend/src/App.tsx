import { useEffect, useRef, useState } from "react";

const API = import.meta.env.VITE_API_BASE_URL || "http://localhost:8080";
const KEY = "payonce_active_checkout";
const pending = new Set(["PENDING", "NEEDS_RECONCILIATION", "INITIATED", "SUBMITTING", "UNKNOWN"]);
type Checkout = { orderIdempotencyKey: string; orderId: string | null; checkoutToken?: string | null; attemptIdempotencyKey: string | null; amountPaise: number; submissionUncertain?: boolean };
type Order = { orderId: string; status: string; amountPaise: number; paymentAllowed: boolean; retryAllowed: boolean };
function load(): Checkout | null {
  const raw = localStorage.getItem(KEY);
  if (!raw) return null;
  const c = JSON.parse(raw);
  c.orderIdempotencyKey ||= c.idempotencyKey;
  if (!c.orderIdempotencyKey || !Number.isSafeInteger(c.amountPaise)) throw new Error("Stored checkout needs review");
  return c;
}
function save(c: Checkout) { localStorage.setItem(KEY, JSON.stringify(c)); }
async function request(path: string, init?: RequestInit) {
  const controller = new AbortController();
  const timer = window.setTimeout(() => controller.abort(), 10000);
  try {
    const res = await fetch(API + path, { ...init, signal: controller.signal });
    const data = await res.json();
    return { res, data };
  } finally { window.clearTimeout(timer); }
}
async function getOrder(id: string, checkoutToken?: string | null): Promise<Order> {
  const headers: Record<string, string> = {};
  if (checkoutToken) headers["X-Checkout-Token"] = checkoutToken;
  const { res, data } = await request(`/v1/orders/${id}`, { headers });
  if (res.status === 429) throw new Error(`Rate limited. Retry after ${res.headers.get("Retry-After") || "a few"}s.`);
  if (!res.ok) throw new Error(`Order lookup: ${res.status}`);
  return data;
}
export function App() {
  const [order, setOrder] = useState<Order | null>(null);
  const [health, setHealth] = useState("checking...");
  const [busy, setBusy] = useState(false);
  const [ready, setReady] = useState(false);
  const [error, setError] = useState("");
  const [revision, setRevision] = useState(0);
  const running = useRef(false);
  const mounted = useRef(true);
  useEffect(() => { mounted.current = true; return () => { mounted.current = false; }; }, []);
  async function exclusive(action: () => Promise<void>) {
    if (running.current) return;
    running.current = true;
    setBusy(true);
    try {
      // Fail closed on browsers without cross-tab locking support.
      if (!navigator.locks) throw new Error("Use a browser with Web Locks support for sandbox checkout.");
      await navigator.locks.request(KEY, action);
    } catch (e) { if (mounted.current) { setError(String(e)); setReady(false); } }
    finally { running.current = false; if (mounted.current) setBusy(false); }
  }
  async function resolve(c: Checkout) {
    if (!c.orderId) {
      const {res, data} = await request("/v1/orders", {method:"POST", headers:{"Content-Type":"application/json", "Idempotency-Key":c.orderIdempotencyKey}, body:JSON.stringify({stallId:"stall-demo",amountPaise:c.amountPaise})});
      if (res.status === 429) throw new Error(`Rate limited. Retry after ${res.headers.get("Retry-After") || "a few"}s.`);
      if (!res.ok) throw new Error(`Order creation: ${res.status}`);
      c.orderId = data.orderId;
      c.checkoutToken = data.checkoutToken;
      save(c);
    }
    if (c.submissionUncertain && c.attemptIdempotencyKey) {
      const headers: Record<string, string> = {"Content-Type":"application/json","Idempotency-Key":c.attemptIdempotencyKey};
      if (c.checkoutToken) headers["X-Checkout-Token"] = c.checkoutToken;
      const {res} = await request(`/v1/orders/${c.orderId}/attempts`, {method:"POST",headers,body:JSON.stringify({simulateMode:"SUCCESS"})});
      if (res.status === 429) throw new Error(`Rate limited. Retry after ${res.headers.get("Retry-After") || "a few"}s.`);
      if (!res.ok && res.status !== 409) throw new Error(`Payment recovery: ${res.status}; saved key retained`);
      // A conflict is not proof of failure. Keep the key until a successful replay.
      if (res.ok) { c.submissionUncertain = false; save(c); }
    }
    const current = await getOrder(c.orderId!, c.checkoutToken);
    if (mounted.current) { setOrder(current); setReady(!c.submissionUncertain); setError(c.submissionUncertain ? "Payment recovery needs verification; do not pay again." : ""); }
  }
  useEffect(() => {
    let cancelled = false;
    let timer: number;
    let delay = 2000;
    const tick = async () => {
      if (cancelled) return;
      await exclusive(async () => {
        const c = load();
        if (c) await resolve(c); else { setOrder(null); setReady(true); setError(""); }
      });
      if (!cancelled) { timer = window.setTimeout(tick, Math.min(30000, delay + Math.random()*400)); delay = Math.min(30000, delay*2); }
    };
    void tick();
    const changed = (e: StorageEvent) => { if (e.key === KEY) { setReady(false); setRevision(v => v+1); } };
    window.addEventListener("storage", changed);
    return () => { cancelled = true; window.clearTimeout(timer); window.removeEventListener("storage", changed); };
  }, [revision]);
  useEffect(() => { request("/v1/health").then(({res,data}) => setHealth(res.ok ? `${data.status} (${data.mode})` : "unreachable")).catch(() => setHealth("unreachable")); }, []);
  const pay = () => exclusive(async () => {
    let c = load();
    if (c?.orderId && c.orderId !== order?.orderId) return;
    if (!c) { c = {orderIdempotencyKey:crypto.randomUUID(),orderId:null,attemptIdempotencyKey:null,amountPaise:10000}; save(c); }
    await resolve(c);
    if (c.submissionUncertain) return;
    const current = await getOrder(c.orderId!);
    if (current.retryAllowed && (!order?.retryAllowed || order.orderId !== current.orderId)) return;
    if (!current.paymentAllowed && !current.retryAllowed) return;
    c.attemptIdempotencyKey = crypto.randomUUID();
    c.submissionUncertain = true;
    save(c);
    setReady(false);
    await resolve(c);
  });
  const newCheckout = () => exclusive(async () => {
    const c = load();
    if (!c?.orderId || c.submissionUncertain) return;
    const current = await getOrder(c.orderId);
    if (!["PAID","EXPIRED","CANCELLED"].includes(current.status)) return;
    localStorage.removeItem(KEY); setOrder(null); setReady(true); setError("");
  });
  return <main style={{fontFamily:"system-ui, sans-serif",maxWidth:480,margin:"2rem auto",padding:"1rem"}}>
    <p>Sandbox Simulation — No Real Money</p><h1>PayOnce Stall Checkout</h1>
    <p>Backend Health: <strong>{health}</strong></p><hr />
    <p>Amount: INR {((order?.amountPaise ?? 10000)/100).toFixed(2)}</p>
    {order && <><p>Order ID: <code data-testid="order-id">{order.orderId}</code></p><p>Status: <strong data-testid="order-status">{order.status}</strong></p></>}
    {(!ready || (order && pending.has(order.status))) && <p>Checking your payment. Please do not pay again.</p>}
    {error && <p role="alert">{error}</p>}
    {order?.status !== "PAID" && <button data-testid="pay-button" disabled={busy || !ready || Boolean(order && !order.paymentAllowed && !order.retryAllowed)} onClick={pay}>{order?.retryAllowed ? "Retry Payment (Sandbox)" : "Pay Now (Sandbox)"}</button>}
    {order && ["PAID","EXPIRED","CANCELLED"].includes(order.status) && <button data-testid="new-checkout-button" disabled={busy || !ready} onClick={newCheckout}>New Checkout</button>}
  </main>;
}
export default App;
