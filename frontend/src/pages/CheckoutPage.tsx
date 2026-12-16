import { useEffect, useRef, useState } from 'react';
import { useParams, useSearchParams } from 'react-router-dom';
import { PublicLayout } from '../components/layout/PublicLayout';
import { PageMeta } from '../components/seo/PageMeta';
import { apiRequest, ApiError, formatPaise } from '../lib/api/client';

const KEY = 'payonce_active_checkout';
const PENDING_STATES = new Set(['PENDING', 'NEEDS_RECONCILIATION', 'INITIATED', 'SUBMITTING', 'UNKNOWN']);

type CheckoutState = {
  orderIdempotencyKey: string;
  orderId: string | null;
  checkoutToken?: string | null;
  attemptIdempotencyKey: string | null;
  amountPaise: number;
  submissionUncertain?: boolean;
};

type OrderView = {
  orderId: string;
  stallId: string;
  status: string;
  amountPaise: number;
  currency: string;
  expiresAt: string;
  paymentAllowed: boolean;
  retryAllowed: boolean;
  checkoutToken?: string;
};

function loadCheckout(): CheckoutState | null {
  try {
    const raw = localStorage.getItem(KEY);
    if (!raw) return null;
    const c = JSON.parse(raw);
    c.orderIdempotencyKey ||= c.idempotencyKey;
    if (!c.orderIdempotencyKey || !Number.isSafeInteger(c.amountPaise)) return null;
    return c;
  } catch {
    return null;
  }
}

function saveCheckout(c: CheckoutState) {
  localStorage.setItem(KEY, JSON.stringify(c));
}

export function CheckoutPage() {
  const { orderId: paramOrderId } = useParams();
  const [searchParams] = useSearchParams();
  const tokenParam = searchParams.get('token');

  const [order, setOrder] = useState<OrderView | null>(null);
  const [simulateMode, setSimulateMode] = useState<'SUCCESS' | 'SETTLE_SUCCESS' | 'SETTLE_FAILURE' | 'DROP'>('SUCCESS');
  const [busy, setBusy] = useState(false);
  const [ready, setReady] = useState(false);
  const [error, setError] = useState('');
  const running = useRef(false);
  const mounted = useRef(true);

  async function exclusive<T>(fn: () => Promise<T>): Promise<T | undefined> {
    if (running.current) return undefined;
    running.current = true;
    if (mounted.current) setBusy(true);
    try {
      const locks = (navigator as any).locks;
      return locks ? await locks.request('payonce-checkout', fn) : await fn();
    } finally {
      running.current = false;
      if (mounted.current) setBusy(false);
    }
  }

  async function resolveCheckout(c: CheckoutState) {
    if (!c.orderId) {
      const created = await apiRequest<OrderView>('/v1/orders', {
        method: 'POST',
        headers: { 'Idempotency-Key': c.orderIdempotencyKey },
        body: JSON.stringify({ stallId: 'stall-demo', amountPaise: c.amountPaise }),
      });
      c.orderId = created.orderId;
      c.checkoutToken = created.checkoutToken || c.checkoutToken;
      saveCheckout(c);
    }
    if (c.submissionUncertain && c.attemptIdempotencyKey) {
      try {
        await apiRequest(`/v1/orders/${c.orderId}/attempts`, {
          method: 'POST',
          checkoutToken: c.checkoutToken,
          headers: { 'Idempotency-Key': c.attemptIdempotencyKey },
          body: JSON.stringify({ simulateMode }),
        });
        c.submissionUncertain = false;
        saveCheckout(c);
      } catch (err) {
        if (!(err instanceof ApiError && err.status === 409)) {
          throw err;
        }
      }
    }
    let current: OrderView;
    try {
      current = await apiRequest<OrderView>(`/v1/orders/${c.orderId}`, {
        checkoutToken: c.checkoutToken,
      });
    } catch (err) {
      if (!paramOrderId && err instanceof ApiError && (err.status === 401 || err.status === 403)) {
        c.orderIdempotencyKey = crypto.randomUUID();
        c.orderId = null;
        c.checkoutToken = null;
        c.attemptIdempotencyKey = null;
        c.submissionUncertain = false;
        saveCheckout(c);
        const created = await apiRequest<OrderView>('/v1/orders', {
          method: 'POST',
          headers: { 'Idempotency-Key': c.orderIdempotencyKey },
          body: JSON.stringify({ stallId: 'stall-demo', amountPaise: c.amountPaise }),
        });
        c.orderId = created.orderId;
        c.checkoutToken = created.checkoutToken || null;
        saveCheckout(c);
        current = created;
      } else {
        throw err;
      }
    }
    if (mounted.current) {
      setOrder(current);
      setReady(!c.submissionUncertain);
      setError(c.submissionUncertain ? 'Payment recovery needs verification; do not pay again.' : '');
    }
  }

  useEffect(() => {
    mounted.current = true;
    let cancelled = false;
    let timer: number;
    let delay = 2000;

    const tick = async () => {
      if (cancelled) return;
      await exclusive(async () => {
        let c = loadCheckout();
        if (paramOrderId && (!c || c.orderId !== paramOrderId)) {
          c = {
            orderIdempotencyKey: `ext-${paramOrderId}`,
            orderId: paramOrderId,
            checkoutToken: tokenParam,
            attemptIdempotencyKey: null,
            amountPaise: 10000,
          };
          saveCheckout(c);
        } else if (!c) {
          c = {
            orderIdempotencyKey: crypto.randomUUID(),
            orderId: null,
            attemptIdempotencyKey: null,
            amountPaise: 10000,
          };
          saveCheckout(c);
        }
        try {
          await resolveCheckout(c);
        } catch (err) {
          if (mounted.current) {
            setError(err instanceof ApiError ? err.message : 'Unable to reach checkout service');
          }
        }
      });
      if (!cancelled) {
        timer = window.setTimeout(tick, delay);
        delay = Math.min(delay * 2, 30000);
      }
    };

    tick();
    return () => {
      mounted.current = false;
      cancelled = true;
      window.clearTimeout(timer);
    };
  }, [paramOrderId, tokenParam]);

  async function onPay() {
    await exclusive(async () => {
      const c = loadCheckout();
      if (!c?.orderId) return;
      if (!c.attemptIdempotencyKey || (order?.retryAllowed && !c.submissionUncertain)) {
        c.attemptIdempotencyKey = crypto.randomUUID();
      }
      c.submissionUncertain = true;
      saveCheckout(c);
      setError('');
      try {
        await apiRequest(`/v1/orders/${c.orderId}/attempts`, {
          method: 'POST',
          checkoutToken: c.checkoutToken,
          headers: { 'Idempotency-Key': c.attemptIdempotencyKey },
          body: JSON.stringify({ simulateMode }),
        });
        c.submissionUncertain = false;
        saveCheckout(c);
        await resolveCheckout(c);
      } catch (err) {
        setError(err instanceof ApiError ? err.message : 'Network error. Checking payment status.');
      }
    });
  }

  async function onNewCheckout() {
    await exclusive(async () => {
      const c: CheckoutState = {
        orderIdempotencyKey: crypto.randomUUID(),
        orderId: null,
        checkoutToken: null,
        attemptIdempotencyKey: null,
        amountPaise: 10000,
      };
      saveCheckout(c);
      setOrder(null);
      await resolveCheckout(c);
    });
  }

  const canPay = Boolean(order && ready && (order.paymentAllowed || order.retryAllowed) && !busy);

  return (
    <PublicLayout>
      <PageMeta title="Sandbox Checkout — PayOnce" description="Scoped customer checkout with idempotent recovery." noindex />
      <div className="container" style={{ padding: '48px 20px', maxWidth: 520 }}>
        <div className="surface" style={{ padding: 28 }}>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 16 }}>
            <span className="badge badge-neutral">SANDBOX SIMULATION — NO REAL MONEY</span>
            {order && (
              <span className={`badge ${order.status === 'PAID' ? 'badge-success' : order.status === 'FAILED' ? 'badge-error' : 'badge-warning'}`}>
                {order.status}
              </span>
            )}
          </div>

          <h1 style={{ fontSize: '1.65rem', marginBottom: 6 }}>Stall Checkout</h1>
          {order ? (
            <>
              <div className="tabular-nums" style={{ fontSize: '2.2rem', fontWeight: 700, margin: '14px 0' }}>
                {formatPaise(order.amountPaise)}
              </div>
              <div className="mono" style={{ fontSize: '0.8rem', color: 'var(--text-muted)', marginBottom: 18 }}>
                Order: {order.orderId}
              </div>
            </>
          ) : (
            <p style={{ color: 'var(--text-secondary)' }}>Loading checkout...</p>
          )}

          {order && PENDING_STATES.has(order.status) && (
            <div role="status" style={{ padding: 12, background: 'var(--status-warning-bg)', borderRadius: 'var(--radius-sm)', marginBottom: 16, fontSize: '0.9rem' }}>
              Checking your payment. Please do not pay again.
            </div>
          )}

          {order?.status === 'PAID' && (
            <div role="status" style={{ padding: 14, background: 'var(--status-success-bg)', borderRadius: 'var(--radius-sm)', marginBottom: 16 }}>
              <strong style={{ color: 'var(--status-success)' }}>Payment Confirmed (Sandbox Receipt)</strong>
              <div style={{ fontSize: '0.86rem', marginTop: 4 }}>
                Amount {formatPaise(order.amountPaise)} confirmed for order <span className="mono">{order.orderId}</span>.
              </div>
              <button type="button" className="btn btn-secondary" onClick={() => window.print()} style={{ marginTop: 10, padding: '6px 12px', fontSize: '0.82rem' }}>
                Print receipt
              </button>
            </div>
          )}

          <label style={{ display: 'block', fontSize: '0.86rem', color: 'var(--text-secondary)', marginBottom: 14 }}>
            Sandbox Simulation Mode
            <select value={simulateMode} onChange={(e) => setSimulateMode(e.target.value as any)} style={{ width: '100%', padding: 8, marginTop: 4 }}>
              <option value="SUCCESS">SUCCESS (Immediate)</option>
              <option value="SETTLE_SUCCESS">SETTLE_SUCCESS (Async Webhook)</option>
              <option value="SETTLE_FAILURE">SETTLE_FAILURE (Async Failure)</option>
              <option value="DROP">DROP (Lost Response Recovery)</option>
            </select>
          </label>

          {error && <div role="alert" style={{ color: 'var(--status-error)', fontSize: '0.88rem', marginBottom: 12 }}>{error}</div>}

          <div style={{ display: 'flex', gap: 10, flexWrap: 'wrap' }}>
            <button type="button" className="btn btn-primary" disabled={!canPay} onClick={onPay} style={{ flex: 1 }}>
              {busy ? 'Processing...' : order?.retryAllowed ? 'Retry Payment' : 'Pay Now'}
            </button>
            <button type="button" className="btn btn-secondary" disabled={busy} onClick={onNewCheckout}>
              New Checkout
            </button>
          </div>
        </div>
      </div>
    </PublicLayout>
  );
}
