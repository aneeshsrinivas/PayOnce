import React, { useEffect, useRef, useState } from 'react';
import { Link, Navigate, useLocation, useNavigate } from 'react-router-dom';
import { Menu, LogOut, Copy, ChevronDown } from 'lucide-react';
import { BrandLogo } from '../components/brand/BrandLogo';
import { PageMeta } from '../components/seo/PageMeta';
import { useAuth } from '../features/auth/AuthContext';
import { apiRequest, ApiError, formatPaise } from '../lib/api/client';
import { useToast } from '../components/feedback/ToastProvider';

function DashboardShell({ title, children }: { title: string; children: React.ReactNode }) {
  const { user, logout } = useAuth();
  const loc = useLocation();
  const nav = useNavigate();
  const [drawerOpen, setDrawerOpen] = useState(false);
  const [menuOpen, setMenuOpen] = useState(false);
  const menuRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') setMenuOpen(false);
    };
    const onClick = (e: MouseEvent) => {
      if (menuRef.current && !menuRef.current.contains(e.target as Node)) {
        setMenuOpen(false);
      }
    };
    document.addEventListener('keydown', onKey);
    document.addEventListener('mousedown', onClick);
    return () => {
      document.removeEventListener('keydown', onKey);
      document.removeEventListener('mousedown', onClick);
    };
  }, []);

  if (!user) return <Navigate to="/login" state={{ from: loc.pathname }} replace />;

  const initials = user.email.slice(0, 2).toUpperCase();

  const links = [
    ['/dashboard', 'Overview'],
    ['/dashboard/orders', 'Orders'],
    ['/dashboard/transactions', 'Transactions'],
    ['/dashboard/refunds', 'Refunds'],
    ['/dashboard/reconciliation', 'Reconciliation'],
    ['/dashboard/developers', 'Developers'],
    ['/dashboard/settings', 'Settings'],
  ];
  if (user.role === 'ADMIN') links.push(['/admin', 'Admin']);

  async function handleLogout() {
    await logout();
    nav('/login');
  }

  return (
    <div style={{ minHeight: '100vh', display: 'flex', background: 'var(--bg-canvas)' }}>
      <aside className="dash-sidebar" style={{ width: 230, background: 'var(--bg-ink)', color: '#CBD5E1', padding: 20, display: 'flex', flexDirection: 'column', gap: 20 }}>
        <Link to="/dashboard"><BrandLogo dark /></Link>
        <nav aria-label="Dashboard" style={{ display: 'flex', flexDirection: 'column', gap: 6, flex: 1 }}>
          {links.map(([to, label]) => (
            <Link
              key={to}
              to={to}
              style={{
                padding: '8px 12px',
                borderRadius: 'var(--radius-sm)',
                background: loc.pathname === to ? 'rgba(240, 68, 5, 0.25)' : 'transparent',
                color: loc.pathname === to ? '#FFFFFF' : '#CBD5E1',
                fontSize: '0.9rem',
                fontWeight: 500,
              }}
            >
              {label}
            </Link>
          ))}
        </nav>
        <button type="button" onClick={handleLogout} className="btn btn-secondary" style={{ background: 'transparent', color: '#CBD5E1', borderColor: '#334155', justifyContent: 'flex-start' }}>
          <LogOut size={16} /> Logout
        </button>
      </aside>

      <div style={{ flex: 1, display: 'flex', flexDirection: 'column', minWidth: 0 }}>
        <header style={{ background: 'var(--bg-surface)', borderBottom: '1px solid var(--border-subtle)', padding: '12px 24px', display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 12 }}>
          <div style={{ display: 'flex', alignItems: 'center', gap: 12 }}>
            <button type="button" className="btn btn-secondary dash-mobile-btn" onClick={() => setDrawerOpen((v) => !v)} style={{ display: 'none', padding: 8 }} aria-label="Toggle dashboard menu">
              <Menu size={18} />
            </button>
            <h1 style={{ fontSize: '1.25rem' }}>{title}</h1>
          </div>
          <div style={{ display: 'flex', alignItems: 'center', gap: 10, position: 'relative' }} ref={menuRef}>
            <span className="badge badge-neutral">SANDBOX</span>
            <button
              type="button"
              aria-haspopup="menu"
              aria-expanded={menuOpen}
              onClick={() => setMenuOpen((v) => !v)}
              className="btn btn-secondary"
              style={{ padding: '6px 10px', gap: 8, borderRadius: 999 }}
            >
              <span style={{ width: 24, height: 24, borderRadius: '50%', background: '#191923', color: '#fff', fontSize: '0.72rem', fontWeight: 700, display: 'inline-flex', alignItems: 'center', justifyContent: 'center' }}>
                {initials}
              </span>
              <span style={{ fontSize: '0.84rem', maxWidth: 160, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>{user.email}</span>
              <ChevronDown size={14} />
            </button>
            {menuOpen && (
              <div
                role="menu"
                className="surface"
                style={{ position: 'absolute', right: 0, top: '110%', minWidth: 210, padding: 8, zIndex: 100, display: 'flex', flexDirection: 'column', gap: 4 }}
              >
                <div style={{ padding: '6px 10px', fontSize: '0.78rem', color: 'var(--text-muted)', borderBottom: '1px solid var(--border-subtle)' }}>
                  {user.email}
                </div>
                <Link role="menuitem" to="/dashboard/settings" onClick={() => setMenuOpen(false)} style={{ padding: '8px 10px', borderRadius: 6, fontSize: '0.88rem' }}>
                  Account settings
                </Link>
                <button role="menuitem" type="button" onClick={handleLogout} style={{ textAlign: 'left', background: 'none', border: 'none', padding: '8px 10px', borderRadius: 6, fontSize: '0.88rem', color: 'var(--status-error)', cursor: 'pointer', fontWeight: 600 }}>
                  Logout
                </button>
              </div>
            )}
          </div>
        </header>

        {drawerOpen && (
          <nav className="dash-mobile-nav" style={{ background: 'var(--bg-ink)', color: '#fff', padding: 16, display: 'flex', flexDirection: 'column', gap: 8 }}>
            {links.map(([to, label]) => (
              <Link key={to} to={to} onClick={() => setDrawerOpen(false)} style={{ padding: '6px 8px' }}>{label}</Link>
            ))}
          </nav>
        )}

        <main style={{ padding: 24, flex: 1 }}>{children}</main>
      </div>

      <style>{`
        @media (max-width: 860px) {
          .dash-sidebar { display: none !important; }
          .dash-mobile-btn { display: inline-flex !important; }
        }
      `}</style>
    </div>
  );
}

export function DashboardOverviewPage() {
  const [data, setData] = useState<any>(null);
  const [err, setErr] = useState('');

  useEffect(() => {
    apiRequest('/v1/merchant/overview', { auth: true })
      .then(setData)
      .catch((e) => setErr(e instanceof ApiError ? e.message : 'Failed to load overview'));
  }, []);

  return (
    <DashboardShell title="Merchant Overview">
      <PageMeta title="Overview — PayOnce" description="Merchant sandbox overview." noindex />
      {err && <div role="alert" style={{ color: 'var(--status-error)' }}>{err}</div>}
      {!data && !err && <div className="surface" style={{ padding: 24 }}>Loading overview...</div>}
      {data && (
        <>
          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(190px, 1fr))', gap: 16, marginBottom: 20 }}>
            {[
              ['Total Orders', data.totalOrders],
              ['Paid Orders', data.paidOrders],
              ['Pending Orders', data.pendingOrders],
              ['Recorded Gross', formatPaise(data.recordedGrossPaise)],
              ['Recorded Refunds', formatPaise(data.recordedRefundedPaise)],
              ['Recorded Net', formatPaise(data.recordedNetPaise)],
              ['Open Findings', data.openFindingsCount],
            ].map(([label, val]) => (
              <div key={String(label)} className="surface" style={{ padding: 18 }}>
                <div style={{ fontSize: '0.82rem', color: 'var(--text-muted)' }}>{label}</div>
                <div className="tabular-nums" style={{ fontSize: '1.4rem', fontWeight: 700, marginTop: 4 }}>{val}</div>
              </div>
            ))}
          </div>
          <p style={{ fontSize: '0.84rem', color: 'var(--text-muted)' }}>{data.evidenceNote}</p>
          {data.totalOrders === 0 && (
            <div className="surface" style={{ padding: 28, marginTop: 16, textAlign: 'center' }}>
              <p style={{ color: 'var(--text-secondary)', marginBottom: 14 }}>No sandbox orders yet.</p>
              <Link to="/dashboard/orders" className="btn btn-primary">Create first order</Link>
            </div>
          )}
        </>
      )}
    </DashboardShell>
  );
}

export function OrdersPage() {
  const { notify } = useToast();
  const [orders, setOrders] = useState<any[]>([]);
  const [amountRupees, setAmountRupees] = useState('749.50');
  const [stallId, setStallId] = useState('stall-1');
  const [lastCheckoutUrl, setLastCheckoutUrl] = useState('');

  async function load() {
    const rows = await apiRequest<any[]>('/v1/merchant/orders', { auth: true });
    setOrders(rows);
  }

  useEffect(() => { load().catch(() => {}); }, []);

  async function createOrder(e: React.FormEvent) {
    e.preventDefault();
    const amountPaise = Math.round(Number(amountRupees) * 100);
    const created = await apiRequest<any>('/v1/orders', {
      method: 'POST',
      auth: true,
      headers: { 'Idempotency-Key': crypto.randomUUID() },
      body: JSON.stringify({ stallId, amountPaise }),
    });
    const url = `${window.location.origin}/checkout/${created.orderId}?token=${encodeURIComponent(created.checkoutToken)}`;
    setLastCheckoutUrl(url);
    notify('Order created', 'success');
    await load();
  }

  return (
    <DashboardShell title="Orders">
      <PageMeta title="Orders — PayOnce" description="Manage sandbox orders." noindex />
      <form onSubmit={createOrder} className="surface" style={{ padding: 18, marginBottom: 20, display: 'flex', gap: 12, flexWrap: 'wrap', alignItems: 'flex-end' }}>
        <label>Stall ID <input value={stallId} onChange={(e) => setStallId(e.target.value)} style={{ display: 'block', padding: 8, marginTop: 4 }} /></label>
        <label>Amount (INR) <input type="number" min="20" max="2000" step="0.01" value={amountRupees} onChange={(e) => setAmountRupees(e.target.value)} style={{ display: 'block', padding: 8, marginTop: 4 }} /></label>
        <button type="submit" className="btn btn-primary">Create order</button>
      </form>
      {lastCheckoutUrl && (
        <div className="surface" style={{ padding: 14, marginBottom: 18, display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 12, flexWrap: 'wrap' }}>
          <span className="mono" style={{ fontSize: '0.8rem', overflowWrap: 'anywhere' }}>{lastCheckoutUrl}</span>
          <button type="button" className="btn btn-secondary" onClick={() => { navigator.clipboard.writeText(lastCheckoutUrl); notify('Checkout link copied', 'success'); }}>
            <Copy size={14} /> Copy link
          </button>
        </div>
      )}
      <div className="surface" style={{ overflowX: 'auto' }}>
        <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: '0.88rem' }}>
          <thead>
            <tr style={{ borderBottom: '1px solid var(--border-subtle)', textAlign: 'left' }}>
              <th style={{ padding: 12 }}>Order ID</th>
              <th style={{ padding: 12 }}>Stall</th>
              <th style={{ padding: 12 }}>Amount</th>
              <th style={{ padding: 12 }}>Status</th>
            </tr>
          </thead>
          <tbody>
            {orders.map((o) => (
              <tr key={o.id} style={{ borderBottom: '1px solid var(--border-subtle)' }}>
                <td className="mono" style={{ padding: 12 }}>{o.id}</td>
                <td style={{ padding: 12 }}>{o.stall_id}</td>
                <td className="tabular-nums" style={{ padding: 12 }}>{formatPaise(o.amount_paise)}</td>
                <td style={{ padding: 12 }}><span className="badge badge-neutral">{o.status}</span></td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </DashboardShell>
  );
}

export function TransactionsPage() {
  const [rows, setRows] = useState<any[]>([]);
  useEffect(() => { apiRequest<any[]>('/v1/merchant/transactions', { auth: true }).then(setRows).catch(() => {}); }, []);
  return (
    <DashboardShell title="Transactions">
      <PageMeta title="Transactions — PayOnce" description="Payment attempts." noindex />
      <div className="surface" style={{ overflowX: 'auto' }}>
        <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: '0.88rem' }}>
          <thead><tr style={{ borderBottom: '1px solid var(--border-subtle)', textAlign: 'left' }}><th style={{ padding: 12 }}>Attempt ID</th><th style={{ padding: 12 }}>Order ID</th><th style={{ padding: 12 }}>Amount</th><th style={{ padding: 12 }}>Status</th></tr></thead>
          <tbody>{rows.map((r) => (<tr key={r.id} style={{ borderBottom: '1px solid var(--border-subtle)' }}><td className="mono" style={{ padding: 12 }}>{r.id}</td><td className="mono" style={{ padding: 12 }}>{r.order_id}</td><td className="tabular-nums" style={{ padding: 12 }}>{formatPaise(r.amount_paise)}</td><td style={{ padding: 12 }}><span className="badge badge-neutral">{r.status}</span></td></tr>))}</tbody>
        </table>
      </div>
    </DashboardShell>
  );
}

export function RefundsPage() {
  const [rows, setRows] = useState<any[]>([]);
  useEffect(() => { apiRequest<any[]>('/v1/merchant/refunds', { auth: true }).then(setRows).catch(() => {}); }, []);
  return (
    <DashboardShell title="Corrective Refunds">
      <PageMeta title="Refunds — PayOnce" description="Corrective refunds." noindex />
      <div className="surface" style={{ overflowX: 'auto' }}>
        <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: '0.88rem' }}>
          <thead><tr style={{ borderBottom: '1px solid var(--border-subtle)', textAlign: 'left' }}><th style={{ padding: 12 }}>Refund ID</th><th style={{ padding: 12 }}>Order ID</th><th style={{ padding: 12 }}>Amount</th><th style={{ padding: 12 }}>Status</th></tr></thead>
          <tbody>{rows.map((r) => (<tr key={r.id} style={{ borderBottom: '1px solid var(--border-subtle)' }}><td className="mono" style={{ padding: 12 }}>{r.id}</td><td className="mono" style={{ padding: 12 }}>{r.order_id}</td><td className="tabular-nums" style={{ padding: 12 }}>{formatPaise(r.amount_paise)}</td><td style={{ padding: 12 }}><span className="badge badge-neutral">{r.status}</span></td></tr>))}</tbody>
        </table>
      </div>
    </DashboardShell>
  );
}

export function ReconciliationPage() {
  const [rows, setRows] = useState<any[]>([]);
  useEffect(() => { apiRequest<any[]>('/v1/merchant/reconciliation/findings', { auth: true }).then(setRows).catch(() => {}); }, []);
  return (
    <DashboardShell title="Financial Reconciliation">
      <PageMeta title="Reconciliation — PayOnce" description="Reconciliation findings." noindex />
      <div className="surface" style={{ overflowX: 'auto' }}>
        <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: '0.88rem' }}>
          <thead><tr style={{ borderBottom: '1px solid var(--border-subtle)', textAlign: 'left' }}><th style={{ padding: 12 }}>Finding</th><th style={{ padding: 12 }}>Classification</th><th style={{ padding: 12 }}>Severity</th><th style={{ padding: 12 }}>Status</th></tr></thead>
          <tbody>{rows.map((r) => (<tr key={r.id} style={{ borderBottom: '1px solid var(--border-subtle)' }}><td className="mono" style={{ padding: 12 }}>{r.id}</td><td style={{ padding: 12 }}>{r.classification}</td><td style={{ padding: 12 }}>{r.severity}</td><td style={{ padding: 12 }}><span className="badge badge-neutral">{r.status}</span></td></tr>))}</tbody>
        </table>
      </div>
    </DashboardShell>
  );
}

export function DeveloperSettingsPage() {
  const { notify } = useToast();
  const [keys, setKeys] = useState<any[]>([]);
  const [newSecret, setNewSecret] = useState('');

  async function load() {
    const rows = await apiRequest<any[]>('/v1/merchant/api-keys', { auth: true });
    setKeys(rows);
  }
  useEffect(() => { load().catch(() => {}); }, []);

  async function createKey() {
    const created = await apiRequest<any>('/v1/merchant/api-keys', {
      method: 'POST',
      auth: true,
      body: JSON.stringify({ scopes: 'orders:read,orders:write' }),
    });
    setNewSecret(created.fullKey);
    notify('API key created', 'success');
    await load();
  }

  async function revoke(id: string) {
    await apiRequest(`/v1/merchant/api-keys/${id}`, { method: 'DELETE', auth: true });
    notify('API key revoked', 'info');
    await load();
  }

  return (
    <DashboardShell title="Developer Settings">
      <PageMeta title="Developers — PayOnce" description="Manage merchant API keys." noindex />
      <div style={{ marginBottom: 16 }}>
        <button type="button" className="btn btn-primary" onClick={createKey}>Create API key</button>
      </div>
      {newSecret && (
        <div className="surface" style={{ padding: 16, marginBottom: 16, borderLeft: '4px solid var(--brand-primary)' }}>
          <strong>One-time API key secret (copy now):</strong>
          <div className="mono" style={{ marginTop: 6, fontSize: '0.85rem' }}>{newSecret}</div>
        </div>
      )}
      <div className="surface" style={{ overflowX: 'auto' }}>
        <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: '0.88rem' }}>
          <thead><tr style={{ borderBottom: '1px solid var(--border-subtle)', textAlign: 'left' }}><th style={{ padding: 12 }}>Prefix</th><th style={{ padding: 12 }}>Scopes</th><th style={{ padding: 12 }}>Status</th><th style={{ padding: 12 }}>Action</th></tr></thead>
          <tbody>{keys.map((k) => (<tr key={k.id} style={{ borderBottom: '1px solid var(--border-subtle)' }}><td className="mono" style={{ padding: 12 }}>{k.keyPrefix}</td><td className="mono" style={{ padding: 12 }}>{k.scopes}</td><td style={{ padding: 12 }}>{k.status}</td><td style={{ padding: 12 }}>{k.status === 'ACTIVE' && <button type="button" className="btn btn-secondary" onClick={() => revoke(k.id)} style={{ padding: '4px 10px' }}>Revoke</button>}</td></tr>))}</tbody>
        </table>
      </div>
    </DashboardShell>
  );
}

export function SettingsPage() {
  const { user, logout } = useAuth();
  const { notify } = useToast();
  const nav = useNavigate();

  async function handleLogout() {
    await logout();
    nav('/login');
  }

  return (
    <DashboardShell title="Account Settings">
      <PageMeta title="Settings — PayOnce" description="Account settings." noindex />
      <div style={{ maxWidth: 680, display: 'flex', flexDirection: 'column', gap: 20 }}>
        <div>
          <h2 style={{ fontSize: '1.25rem', marginBottom: 6 }}>Account identity &amp; sandbox session</h2>
          <p style={{ color: 'var(--text-secondary)', fontSize: '0.92rem' }}>
            Read-only merchant identity details derived from your authenticated PayOnce session.
          </p>
        </div>

        <div className="surface" style={{ padding: 24, display: 'flex', flexDirection: 'column', gap: 16 }}>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 8, paddingBottom: 12, borderBottom: '1px solid var(--border-subtle)' }}>
            <span style={{ color: 'var(--text-muted)', fontSize: '0.88rem' }}>Email address</span>
            <strong>{user?.email}</strong>
          </div>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 8, paddingBottom: 12, borderBottom: '1px solid var(--border-subtle)' }}>
            <span style={{ color: 'var(--text-muted)', fontSize: '0.88rem' }}>Merchant role</span>
            <span className="badge badge-neutral">{user?.role}</span>
          </div>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 8, paddingBottom: 12, borderBottom: '1px solid var(--border-subtle)' }}>
            <span style={{ color: 'var(--text-muted)', fontSize: '0.88rem' }}>Merchant identifier</span>
            <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
              <span className="mono" style={{ fontSize: '0.84rem' }}>{user?.merchantId}</span>
              <button
                type="button"
                className="btn btn-secondary"
                style={{ padding: '4px 10px', fontSize: '0.8rem' }}
                onClick={() => {
                  if (user?.merchantId) {
                    navigator.clipboard.writeText(user.merchantId);
                    notify('Merchant ID copied', 'success');
                  }
                }}
              >
                <Copy size={13} /> Copy
              </button>
            </div>
          </div>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 8 }}>
            <span style={{ color: 'var(--text-muted)', fontSize: '0.88rem' }}>Environment</span>
            <span style={{ fontSize: '0.88rem', color: 'var(--text-secondary)' }}>Local Sandbox Simulation (No real money)</span>
          </div>
        </div>

        <div>
          <button type="button" className="btn btn-secondary" onClick={handleLogout}>
            <LogOut size={16} /> Sign out of this session
          </button>
        </div>
      </div>
    </DashboardShell>
  );
}

export function AdminPage() {
  const { user } = useAuth();
  const [data, setData] = useState<any>(null);
  const [err, setErr] = useState('');

  useEffect(() => {
    apiRequest('/v1/admin/overview', { auth: true })
      .then(setData)
      .catch((e) => setErr(e instanceof ApiError ? e.message : 'Forbidden'));
  }, []);

  if (!user) return <Navigate to="/login" replace />;
  return (
    <DashboardShell title="Administrator Overview">
      <PageMeta title="Admin — PayOnce" description="Administrator overview." noindex />
      {err && <div role="alert" style={{ color: 'var(--status-error)' }}>{err}</div>}
      {data && (
        <div style={{ display: 'flex', gap: 16, flexWrap: 'wrap' }}>
          <div className="surface" style={{ padding: 18 }}>Merchants: <strong>{data.merchantsCount}</strong></div>
          <div className="surface" style={{ padding: 18 }}>Orders: <strong>{data.ordersCount}</strong></div>
          <div className="surface" style={{ padding: 18 }}>Open Findings: <strong>{data.openFindingsCount}</strong></div>
        </div>
      )}
    </DashboardShell>
  );
}
