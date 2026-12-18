import { useEffect, useRef, useState } from 'react';
import { useParams, useSearchParams } from 'react-router-dom';
import { PublicLayout } from '../components/layout/PublicLayout';
import { PageMeta } from '../components/seo/PageMeta';
import { apiRequest, ApiError, formatPaise } from '../lib/api/client';

const PENDING_STATES = new Set(['PENDING', 'NEEDS_RECONCILIATION', 'INITIATED', 'SUBMITTING', 'UNKNOWN']);
const PRESET_AMOUNTS_INR = [249.75, 785.5, 1875.25] as const;

type SimMode = 'SUCCESS' | 'SETTLE_SUCCESS' | 'SETTLE_FAILURE' | 'DROP';

type CheckoutState = {
  orderIdempotencyKey: string;
  orderId: string | null;
  checkoutToken?: string | null;
  attemptIdempotencyKey: string | null;
  attemptSimulateMode?: SimMode | null;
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

function storageKeyFor(paramOrderId?: string): string {
  return paramOrderId ? `payonce_checkout_${paramOrderId}` : 'payonce_demo_checkout';
}

function lockNameFor(paramOrderId?: string): string {
  return paramOrderId ? `payonce-checkout-${paramOrderId}` : 'payonce-checkout-demo';
}

function loadCheckout(key: string, isDemo: boolean): CheckoutState | null {
  try {
    let raw = localStorage.getItem(key);
    if (!raw && isDemo) {
      const legacy = localStorage.getItem('payonce_active_checkout');
      if (legacy) {
        localStorage.setItem(key, legacy);
        localStorage.removeItem('payonce_active_checkout');
        raw = legacy;
      }
    }
    if (!raw) return null;
    const c = JSON.parse(raw);
    c.orderIdempotencyKey ||= c.idempotencyKey;
    if (!c.orderIdempotencyKey || !Number.isSafeInteger(c.amountPaise)) return null;
    return c;
  } catch {
    return null;
  }
}

function saveCheckout(key: string, c: CheckoutState) {
  localStorage.setItem(key, JSON.stringify(c));
}

function parseCustomAmountPaise(raw: string): number | null {
  const trimmed = raw.trim();
  if (!/^\d+(\.\d{1,2})?$/.test(trimmed)) return null;
  const paise = Math.round(Number(trimmed) * 100);
  if (!Number.isSafeInteger(paise) || paise < 2000 || paise > 200000) return null;
  return paise;
}

export function CheckoutPage() {
  const { orderId: paramOrderId } = useParams();
  const [searchParams] = useSearchParams();
  const tokenParam = searchParams.get('token');

  const storageKey = storageKeyFor(paramOrderId);
  const lockName = lockNameFor(paramOrderId);

  const [order, setOrder] = useState<OrderView | null>(null);
  const [simulateMode, setSimulateMode] = useState<SimMode>('SUCCESS');
  const [customAmount, setCustomAmount] = useState('249.75');
  const [amountError, setAmountError] = useState('');
  const [busy, setBusy] = useState(false);
  const [ready, setReady] = useState(false);
  const [authorizationLost, setAuthorizationLost] = useState(false);
  const [error, setError] = useState('');
  const running = useRef(false);
  const mounted = useRef(true);
  const activeScope = useRef(storageKey);
  activeScope.current = storageKey;

  async function exclusive<T>(fn: () => Promise<T>): Promise<T | undefined> {
    if (running.current) return undefined;
    running.current = true;
    if (mounted.current) setBusy(true);
    try {
      const locks = (navigator as any).locks;
      return locks ? await locks.request(lockName, fn) : await fn();
    } finally {
      running.current = false;
      if (mounted.current) setBusy(false);
    }
  }

  async function resolveCheckout(c: CheckoutState, scopeKey: string) {
    if (!c.orderId) {
      const created = await apiRequest<OrderView>('/v1/orders', {
        method: 'POST',
        headers: { 'Idempotency-Key': c.orderIdempotencyKey },
        body: JSON.stringify({ stallId: 'stall-demo', amountPaise: c.amountPaise }),
      });
      c.orderId = created.orderId;
      c.checkoutToken = created.checkoutToken || c.checkoutToken;
      saveCheckout(scopeKey, c);
    }

    if (c.submissionUncertain && c.attemptIdempotencyKey) {
      if (!c.attemptSimulateMode) {
        if (mounted.current && activeScope.current === scopeKey) {
          setError('Original submission payload is unavailable; checking authoritative order status without re-submitting.');
        }
      } else {
        const recoveryMode: SimMode = c.attemptSimulateMode;
        try {
          await apiRequest(`/v1/orders/${c.orderId}/attempts`, {
            method: 'POST',
            checkoutToken: c.checkoutToken,
            headers: { 'Idempotency-Key': c.attemptIdempotencyKey },
            body: JSON.stringify({ simulateMode: recoveryMode }),
          });
          c.submissionUncertain = false;
          saveCheckout(scopeKey, c);
        } catch (err) {
          if (err instanceof ApiError && (err.status === 401 || err.status === 403)) {
            if (mounted.current && activeScope.current === scopeKey) {
              setAuthorizationLost(true);
              setReady(false);
              setError('Checkout authorization expired or is invalid. Original order and attempt identity are preserved; request a fresh checkout link.');
            }
            return;
          }
          if (!(err instanceof ApiError && err.status === 409)) {
            throw err;
          }
        }
      }
    }

    let current: OrderView;
    try {
      current = await apiRequest<OrderView>(`/v1/orders/${c.orderId}`, {
        checkoutToken: c.checkoutToken,
      });
    } catch (err) {
      if (err instanceof ApiError && (err.status === 401 || err.status === 403)) {
        const isUnusedDemo = !paramOrderId && !c.attemptIdempotencyKey && !c.submissionUncertain;
        if (isUnusedDemo) {
          c.orderIdempotencyKey = crypto.randomUUID();
          c.orderId = null;
          c.checkoutToken = null;
          saveCheckout(scopeKey, c);
          const created = await apiRequest<OrderView>('/v1/orders', {
            method: 'POST',
            headers: { 'Idempotency-Key': c.orderIdempotencyKey },
            body: JSON.stringify({ stallId: 'stall-demo', amountPaise: c.amountPaise }),
          });
          c.orderId = created.orderId;
          c.checkoutToken = created.checkoutToken || null;
          saveCheckout(scopeKey, c);
          current = created;
        } else {
          if (mounted.current && activeScope.current === scopeKey) {
            setAuthorizationLost(true);
            setReady(false);
            setError('Checkout authorization expired or is invalid. Original order and attempt identity are preserved; request a fresh checkout link.');
          }
          return;
        }
      } else {
        throw err;
      }
    }

    if (mounted.current && activeScope.current === scopeKey) {
      setAuthorizationLost(false);
      setOrder(current);
      setReady(!c.submissionUncertain);
      setError(c.submissionUncertain ? 'Payment recovery needs verification; do not pay again.' : '');
    }
  }

  useEffect(() => {
    mounted.current = true;
    let cancelled = false;
    let timer: number;
    const pollIntervalMs = 2000;
    const scopeKey = storageKey;

    const tick = async () => {
      if (cancelled) return;
      await exclusive(async () => {
        let c = loadCheckout(scopeKey, !paramOrderId);
        if (paramOrderId) {
          if (!c || c.orderId !== paramOrderId) {
            c = {
              orderIdempotencyKey: `ext-${paramOrderId}`,
              orderId: paramOrderId,
              checkoutToken: tokenParam,
              attemptIdempotencyKey: null,
              attemptSimulateMode: null,
              amountPaise: 0,
            };
            saveCheckout(scopeKey, c);
          } else if (tokenParam && c.checkoutToken !== tokenParam) {
            c.checkoutToken = tokenParam;
            saveCheckout(scopeKey, c);
          }
        } else if (!c) {
          c = {
            orderIdempotencyKey: crypto.randomUUID(),
            orderId: null,
            attemptIdempotencyKey: null,
            attemptSimulateMode: null,
            amountPaise: 24975,
          };
          saveCheckout(scopeKey, c);
        }
        try {
          await resolveCheckout(c, scopeKey);
        } catch (err) {
          if (mounted.current && activeScope.current === scopeKey) {
            setError(err instanceof ApiError ? err.message : 'Unable to reach checkout service');
          }
        }
      });
      if (!cancelled) {
        // Keep polling briskly while the customer is on the checkout page so a
        // completed payment (including async processor recovery) is reflected
        // promptly instead of waiting behind an exponential backoff.
        timer = window.setTimeout(tick, pollIntervalMs);
      }
    };

    tick();
    return () => {
      mounted.current = false;
      cancelled = true;
      window.clearTimeout(timer);
    };
  }, [paramOrderId, tokenParam, storageKey]);

  async function onPay() {
    const scopeKey = storageKey;
    await exclusive(async () => {
      if (authorizationLost) return;
      const c = loadCheckout(scopeKey, !paramOrderId);
      if (!c?.orderId) return;
      if (order && order.orderId !== c.orderId) {
        setError('Displayed order does not match persisted checkout state; refreshed.');
        await resolveCheckout(c, scopeKey);
        return;
      }
      const latest = await apiRequest<OrderView>(`/v1/orders/${c.orderId}`, {
        checkoutToken: c.checkoutToken,
      });
      if (!latest.paymentAllowed && !latest.retryAllowed) {
        setOrder(latest);
        return;
      }
      if (!c.attemptIdempotencyKey || (latest.retryAllowed && !c.submissionUncertain)) {
        c.attemptIdempotencyKey = crypto.randomUUID();
        c.attemptSimulateMode = simulateMode;
      }
      if (!c.attemptSimulateMode) {
        setError('Original submission payload is unavailable; cannot safely replay.');
        return;
      }
      const modeToSend: SimMode = c.attemptSimulateMode;
      c.submissionUncertain = true;
      saveCheckout(scopeKey, c);
      setError('');
      try {
        await apiRequest(`/v1/orders/${c.orderId}/attempts`, {
          method: 'POST',
          checkoutToken: c.checkoutToken,
          headers: { 'Idempotency-Key': c.attemptIdempotencyKey },
          body: JSON.stringify({ simulateMode: modeToSend }),
        });
        c.submissionUncertain = false;
        saveCheckout(scopeKey, c);
        await resolveCheckout(c, scopeKey);
      } catch (err) {
        if (err instanceof ApiError && (err.status === 401 || err.status === 403)) {
          setAuthorizationLost(true);
          setError('Checkout authorization expired or is invalid. Original order and attempt identity are preserved.');
        } else {
          setError(err instanceof ApiError ? err.message : 'Network error. Checking payment status.');
        }
      }
    });
  }

  async function onNewCheckout() {
    if (paramOrderId) return;
    const scopeKey = storageKey;
    const parsedPaise = parseCustomAmountPaise(customAmount);
    if (parsedPaise === null) {
      setAmountError('Enter a valid amount between ₹20.00 and ₹2,000.00 (max 2 decimals).');
      return;
    }
    setAmountError('');
    await exclusive(async () => {
      const existing = loadCheckout(scopeKey, true);
      if (existing?.submissionUncertain || authorizationLost) {
        return;
      }
      if (existing?.orderId) {
        const latest = await apiRequest<OrderView>(`/v1/orders/${existing.orderId}`, {
          checkoutToken: existing.checkoutToken,
        });
        if (PENDING_STATES.has(latest.status)) {
          setOrder(latest);
          return;
        }
      }
      const c: CheckoutState = {
        orderIdempotencyKey: crypto.randomUUID(),
        orderId: null,
        checkoutToken: null,
        attemptIdempotencyKey: null,
        attemptSimulateMode: null,
        amountPaise: parsedPaise,
      };
      saveCheckout(scopeKey, c);
      setOrder(null);
      await resolveCheckout(c, scopeKey);
    });
  }

  const persisted = loadCheckout(storageKey, !paramOrderId);
  const isUnresolved = Boolean(persisted?.submissionUncertain || (order && PENDING_STATES.has(order.status)));
  const canPay = Boolean(order && ready && !authorizationLost && (order.paymentAllowed || order.retryAllowed) && !busy);
  const canNewCheckout = Boolean(!paramOrderId && !busy && !isUnresolved && !authorizationLost);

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
          ) : authorizationLost ? (
            <p style={{ color: 'var(--text-secondary)' }}>
              Checkout authorization expired or is invalid. Original order and attempt identity are preserved.
            </p>
          ) : (
            <p style={{ color: 'var(--text-secondary)' }}>Loading checkout...</p>
          )}

          {!paramOrderId && (
            <div style={{ marginBottom: 16 }}>
              <div style={{ fontSize: '0.84rem', color: 'var(--text-secondary)', marginBottom: 6 }}>
                Demo Amount (₹20.00 – ₹2,000.00)
              </div>
              <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap', marginBottom: 8 }}>
                {PRESET_AMOUNTS_INR.map((amt) => (
                  <button
                    key={amt}
                    type="button"
                    className="btn btn-secondary"
                    disabled={isUnresolved || busy}
                    onClick={() => {
                      setCustomAmount(amt.toFixed(2));
                      setAmountError('');
                    }}
                    style={{ padding: '5px 10px', fontSize: '0.8rem' }}
                  >
                    ₹{amt.toFixed(2)}
                  </button>
                ))}
              </div>
              <input
                aria-label="Custom demo amount (INR)"
                value={customAmount}
                disabled={isUnresolved || busy}
                onChange={(e) => {
                  setCustomAmount(e.target.value);
                  setAmountError('');
                }}
                style={{ width: '100%', padding: 8, borderRadius: 6, border: '1px solid #CBD5E1' }}
              />
              {amountError && <div role="alert" style={{ color: 'var(--status-error)', fontSize: '0.82rem', marginTop: 4 }}>{amountError}</div>}
            </div>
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
            <select
              value={persisted?.attemptSimulateMode || simulateMode}
              disabled={isUnresolved || authorizationLost}
              onChange={(e) => setSimulateMode(e.target.value as SimMode)}
              style={{ width: '100%', padding: 8, marginTop: 4 }}
            >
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
            {!paramOrderId && (
              <button type="button" className="btn btn-secondary" disabled={!canNewCheckout} onClick={onNewCheckout}>
                New Checkout
              </button>
            )}
          </div>
        </div>
      </div>
    </PublicLayout>
  );
}
