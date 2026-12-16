import React, { useState } from 'react';
import { Link } from 'react-router-dom';
import { PublicLayout } from '../components/layout/PublicLayout';
import { PageMeta } from '../components/seo/PageMeta';
import { apiRequest, ApiError } from '../lib/api/client';
import { useToast } from '../components/feedback/ToastProvider';

function Breadcrumb({ current }: { current: string }) {
  return (
    <nav aria-label="Breadcrumb" style={{ fontSize: '0.85rem', color: 'var(--text-muted)', marginBottom: 16 }}>
      <Link to="/">Home</Link> / <span aria-current="page" style={{ color: 'var(--text-primary)' }}>{current}</span>
    </nav>
  );
}

export function FeaturesPage() {
  return (
    <PublicLayout>
      <PageMeta title="Features — PayOnce" description="Idempotent checkout, transactional outbox, corrective refunds, and independent reconciliation." canonicalPath="/features" />
      <div className="container" style={{ padding: '48px 20px' }}>
        <Breadcrumb current="Features" />
        <h1 style={{ fontSize: '2.2rem', marginBottom: 14 }}>Payment Reliability Capabilities</h1>
        <p style={{ color: 'var(--text-secondary)', maxWidth: 680, marginBottom: 32 }}>
          Every layer of PayOnce is engineered to prevent duplicate collections and recover deterministically from network faults in a sandbox environment.
        </p>
        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(280px, 1fr))', gap: 20 }}>
          {[
            ['Idempotent Checkout', 'Stable order and attempt idempotency keys with payload-hash conflict detection.', '/how-it-works#idempotency'],
            ['Response-Loss Recovery', 'When a processor response is lost, PayOnce retains the operation ID and polls with backoff.', '/how-it-works#recovery'],
            ['Corrective Refunds', 'Duplicate successful collections trigger durable, fenced corrective refunds.', '/how-it-works#refunds'],
            ['Independent Reconciliation', 'Periodic ledger discovery and per-entity freshness checks detect discrepancies.', '/how-it-works#reconciliation'],
          ].map(([title, desc, link]) => (
            <div key={title} className="surface" style={{ padding: 22 }}>
              <h2 style={{ fontSize: '1.15rem', marginBottom: 8 }}>{title}</h2>
              <p style={{ color: 'var(--text-secondary)', fontSize: '0.92rem', marginBottom: 12 }}>{desc}</p>
              <Link to={link} style={{ color: 'var(--brand-primary)', fontWeight: 600, fontSize: '0.9rem' }}>Learn more →</Link>
            </div>
          ))}
        </div>
      </div>
    </PublicLayout>
  );
}

export function HowItWorksPage() {
  return (
    <PublicLayout>
      <PageMeta title="How PayOnce Works" description="Step-by-step architecture of PayOnce idempotency, outbox fencing, and reconciliation." canonicalPath="/how-it-works" />
      <div className="container" style={{ padding: '48px 20px', maxWidth: 820 }}>
        <Breadcrumb current="How It Works" />
        <h1 style={{ fontSize: '2.2rem', marginBottom: 16 }}>How PayOnce Works</h1>
        <ol style={{ display: 'flex', flexDirection: 'column', gap: 16, paddingLeft: 20, color: 'var(--text-secondary)', marginBottom: 32 }}>
          <li id="idempotency"><strong>Idempotent Checkout:</strong> Creating an order persists an idempotent order record with payload-hash conflict detection (<span className="mono">OrderService</span>, <span className="mono">PaymentAttemptService</span>) and issues a scoped <span className="mono">X-Checkout-Token</span>.</li>
          <li id="recovery"><strong>Response-Loss Recovery:</strong> When a processor response is lost, PayOnce retains the original <span className="mono">external_operation_id</span>, holds the order in <span className="mono">PENDING</span>, and polls authoritative status via <span className="mono">StatusPollingWorker</span> and <span className="mono">OutboxWorker</span>.</li>
          <li id="refunds"><strong>Corrective Refunds:</strong> Additional successful collections trigger a durable <span className="mono">RefundService</span> obligation executed by <span className="mono">RefundWorker</span> with <span className="mono">FOR UPDATE SKIP LOCKED</span> and monotonic fencing tokens, while protecting the accepted original payment.</li>
          <li id="reconciliation"><strong>Independent Reconciliation:</strong> <span className="mono">FinancialReconciliationWorker</span> and <span className="mono">OrderFinancialAccountingService</span> verify per-entity processor evidence freshness against the independent SQLite ledger.</li>
        </ol>
      </div>
    </PublicLayout>
  );
}

export function DevelopersPage() {
  return (
    <PublicLayout>
      <PageMeta title="PayOnce Developer Documentation" description="REST API reference for orders, scoped checkout, idempotency, and webhooks." canonicalPath="/developers" />
      <div className="container" style={{ padding: '48px 20px', maxWidth: 860 }}>
        <Breadcrumb current="Developers" />
        <h1 style={{ fontSize: '2.2rem', marginBottom: 14 }}>Developer Integration</h1>
        <p style={{ color: 'var(--text-secondary)', marginBottom: 24 }}>
          Authenticate merchant requests with <span className="mono">Authorization: Bearer &lt;jwt&gt;</span> or <span className="mono">X-API-Key</span>. Customer checkout uses <span className="mono">X-Checkout-Token</span>.
        </p>
        <pre className="surface mono" style={{ padding: 20, overflowX: 'auto', fontSize: '0.84rem', background: 'var(--bg-ink)', color: '#E2E8F0' }}>
{`POST /v1/orders
Idempotency-Key: <uuid>
Authorization: Bearer <merchant_jwt>

{
  "stallId": "stall-demo",
  "amountPaise": 10000
}`}
        </pre>
        <div style={{ marginTop: 20 }}>
          <Link to="/demo" className="btn btn-primary">Try Sandbox Checkout</Link>
        </div>
      </div>
    </PublicLayout>
  );
}

export function DocsPage() {
  return <DevelopersPage />;
}

export function SecurityPage() {
  return (
    <PublicLayout>
      <PageMeta title="PayOnce Security" description="JWT authentication, refresh-token rotation, merchant isolation, and Redis rate limiting." canonicalPath="/security" />
      <div className="container" style={{ padding: '48px 20px', maxWidth: 820 }}>
        <Breadcrumb current="Security" />
        <h1 style={{ fontSize: '2.2rem', marginBottom: 16 }}>Security &amp; Multi-Tenant Isolation</h1>
        <p style={{ color: 'var(--text-secondary)', marginBottom: 16 }}>
          PayOnce enforces deny-by-default Spring Security, HS256 JWTs, atomic refresh-token rotation with replay family revocation, SHA-256 hashed API keys, HMAC-SHA256 webhooks, and Redis Lua token-bucket rate limiting.
        </p>
        <p style={{ color: 'var(--text-muted)', fontSize: '0.9rem' }}>
          Sandbox disclosure: PayOnce is a sandbox simulation platform and does not process real money or real customer payment credentials.
        </p>
      </div>
    </PublicLayout>
  );
}

export function ContactPage() {
  const { notify } = useToast();
  const [name, setName] = useState('');
  const [email, setEmail] = useState('');
  const [subject, setSubject] = useState('');
  const [message, setMessage] = useState('');
  const [statusMsg, setStatusMsg] = useState('');
  const [busy, setBusy] = useState(false);

  async function onSubmit(e: React.FormEvent) {
    e.preventDefault();
    setBusy(true);
    setStatusMsg('');
    try {
      const res = await apiRequest<{ status: string; message: string }>('/v1/contact', {
        method: 'POST',
        body: JSON.stringify({ name, email, subject, message }),
      });
      setStatusMsg(res.message);
      notify('Contact request validated locally', 'info');
    } catch (err) {
      setStatusMsg(err instanceof ApiError ? err.message : 'Submission failed');
    } finally {
      setBusy(false);
    }
  }

  return (
    <PublicLayout>
      <PageMeta title="Contact PayOnce" description="Contact the PayOnce sandbox engineering project." canonicalPath="/contact" />
      <div className="container" style={{ padding: '48px 20px', maxWidth: 600 }}>
        <Breadcrumb current="Contact" />
        <h1 style={{ fontSize: '2rem', marginBottom: 12 }}>Contact</h1>
        <form onSubmit={onSubmit} className="surface" style={{ padding: 24, display: 'flex', flexDirection: 'column', gap: 14 }}>
          <label>Name <input required value={name} onChange={(e) => setName(e.target.value)} style={{ width: '100%', padding: 9, marginTop: 4 }} /></label>
          <label>Email <input required type="email" value={email} onChange={(e) => setEmail(e.target.value)} style={{ width: '100%', padding: 9, marginTop: 4 }} /></label>
          <label>Subject <input required value={subject} onChange={(e) => setSubject(e.target.value)} style={{ width: '100%', padding: 9, marginTop: 4 }} /></label>
          <label>Message <textarea required rows={4} value={message} onChange={(e) => setMessage(e.target.value)} style={{ width: '100%', padding: 9, marginTop: 4 }} /></label>
          <button type="submit" className="btn btn-primary" disabled={busy}>{busy ? 'Sending...' : 'Send message'}</button>
          {statusMsg && <div role="status" style={{ fontSize: '0.9rem', color: 'var(--text-secondary)' }}>{statusMsg}</div>}
        </form>
      </div>
    </PublicLayout>
  );
}

export function PrivacyPage() {
  return (
    <PublicLayout>
      <PageMeta title="Privacy — PayOnce" description="PayOnce sandbox privacy and browser storage policy." canonicalPath="/privacy" />
      <div className="container" style={{ padding: '48px 20px', maxWidth: 760 }}>
        <Breadcrumb current="Privacy" />
        <h1 style={{ fontSize: '2rem', marginBottom: 14 }}>Privacy &amp; Storage</h1>
        <p style={{ color: 'var(--text-secondary)' }}>
          PayOnce stores scoped checkout recovery state in <span className="mono">localStorage</span> under{' '}
          <span className="mono">payonce_demo_checkout</span> and <span className="mono">payonce_checkout_&lt;orderId&gt;</span>{' '}
          (migrating any legacy <span className="mono">payonce_active_checkout</span> entry). Merchant access and refresh tokens are kept in memory only; refreshing the browser clears the merchant session and requires re-authentication. Optional analytics is disabled by default.
        </p>
      </div>
    </PublicLayout>
  );
}

export function TermsPage() {
  return (
    <PublicLayout>
      <PageMeta title="Terms — PayOnce" description="PayOnce sandbox terms of use." canonicalPath="/terms" />
      <div className="container" style={{ padding: '48px 20px', maxWidth: 760 }}>
        <Breadcrumb current="Terms" />
        <h1 style={{ fontSize: '2rem', marginBottom: 14 }}>Sandbox Terms</h1>
        <p style={{ color: 'var(--text-secondary)' }}>
          PayOnce is an educational and portfolio sandbox simulation. No real monetary transactions, real UPI transfers, or real banking services are provided.
        </p>
      </div>
    </PublicLayout>
  );
}

export function NotFoundPage() {
  return (
    <PublicLayout>
      <PageMeta title="Page Not Found — PayOnce" description="The requested page could not be found." noindex />
      <div className="container" style={{ padding: '80px 20px', textAlign: 'center', maxWidth: 560 }}>
        <span className="badge badge-neutral">404</span>
        <h1 style={{ fontSize: '2.2rem', marginTop: 14, marginBottom: 10 }}>Page not found</h1>
        <p style={{ color: 'var(--text-secondary)', marginBottom: 24 }}>
          The route you requested does not exist or has been moved.
        </p>
        <div style={{ display: 'flex', gap: 12, justifyContent: 'center' }}>
          <Link to="/" className="btn btn-primary">Back to Home</Link>
          <Link to="/demo" className="btn btn-secondary">Open Sandbox Demo</Link>
        </div>
      </div>
    </PublicLayout>
  );
}
