import { Link } from 'react-router-dom';
import { motion, useReducedMotion } from 'framer-motion';
import { ArrowRight, ShieldCheck, RefreshCw, Lock } from 'lucide-react';
import { PublicLayout } from '../components/layout/PublicLayout';
import { PageMeta } from '../components/seo/PageMeta';
import { DuplicateCorrectionVisual, TransactionLifecycleDiagram } from '../components/motion/SignatureMotion';
import { trackEvent } from '../lib/security/analytics';

export function LandingPage() {
  const reduced = useReducedMotion();

  return (
    <PublicLayout>
      <PageMeta
        title="PayOnce — One payment. One outcome."
        description="PayOnce is a sandbox payment reliability platform demonstrating idempotent checkout, durable outbox recovery, corrective refunds, and independent reconciliation."
        canonicalPath="/"
      />

      <section style={{ background: 'var(--bg-ink)', color: '#fff', padding: '72px 0 80px' }}>
        <div className="container">
          <motion.div
            initial={reduced ? false : { opacity: 0, y: 12 }}
            animate={{ opacity: 1, y: 0 }}
            transition={{ duration: 0.45 }}
            style={{ maxWidth: 760 }}
          >
            <span className="badge" style={{ background: 'rgba(36, 91, 255, 0.2)', color: '#93C5FD', marginBottom: 18 }}>
              SANDBOX PAYMENT RELIABILITY INFRASTRUCTURE
            </span>
            <h1 style={{ fontSize: 'clamp(2.4rem, 5vw, 3.75rem)', lineHeight: 1.08, marginBottom: 20 }}>
              One payment. One outcome.
            </h1>
            <p style={{ fontSize: '1.15rem', color: '#CBD5E1', maxWidth: 640, marginBottom: 32 }}>
              Built for unreliable networks. PayOnce combines idempotent order &amp; attempt keys, a PostgreSQL transactional outbox with fencing, and independent reconciliation so uncertain responses never cause duplicate charges.
            </p>
            <div style={{ display: 'flex', gap: 14, flexWrap: 'wrap' }}>
              <Link
                to="/demo"
                className="btn btn-primary"
                onClick={() => trackEvent('hero_cta_clicked', { target: 'demo' })}
              >
                Try sandbox checkout <ArrowRight size={16} />
              </Link>
              <Link to="/register" className="btn btn-secondary" style={{ background: 'transparent', color: '#fff', borderColor: '#334155' }}>
                Create merchant account
              </Link>
            </div>
          </motion.div>
        </div>
      </section>

      <section className="container" style={{ padding: '56px 20px' }}>
        <div style={{ marginBottom: 28 }}>
          <h2 style={{ fontSize: '1.85rem', marginBottom: 8 }}>Deterministic recovery under network uncertainty</h2>
          <p style={{ color: 'var(--text-secondary)', maxWidth: 680 }}>
            When a payment response is lost, PayOnce preserves the original operation identity and resolves the authoritative processor outcome before any retry is permitted.
          </p>
        </div>
        <TransactionLifecycleDiagram />
      </section>

      <section className="container" style={{ padding: '24px 20px 56px' }}>
        <DuplicateCorrectionVisual />
      </section>

      <section style={{ background: 'var(--bg-surface)', borderTop: '1px solid var(--border-subtle)', borderBottom: '1px solid var(--border-subtle)', padding: '56px 0' }}>
        <div className="container" style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(260px, 1fr))', gap: 24 }}>
          <div>
            <ShieldCheck size={24} color="#245BFF" />
            <h3 style={{ marginTop: 12, marginBottom: 8 }}>Atomic State Transitions</h3>
            <p style={{ color: 'var(--text-secondary)', fontSize: '0.94rem' }}>
              Every payment observation—submission, polling, webhook, or reconciliation—passes through a single PostgreSQL-locked transition engine.
            </p>
          </div>
          <div>
            <RefreshCw size={24} color="#245BFF" />
            <h3 style={{ marginTop: 12, marginBottom: 8 }}>Fenced Outbox &amp; Refunds</h3>
            <p style={{ color: 'var(--text-secondary)', fontSize: '0.94rem' }}>
              Workers claim tasks with <span className="mono">FOR UPDATE SKIP LOCKED</span>, 30-second leases, and monotonic fencing tokens.
            </p>
          </div>
          <div>
            <Lock size={24} color="#245BFF" />
            <h3 style={{ marginTop: 12, marginBottom: 8 }}>Multi-Tenant Isolation</h3>
            <p style={{ color: 'var(--text-secondary)', fontSize: '0.94rem' }}>
              Stateless JWTs, scoped API keys, <span className="mono">X-Checkout-Token</span> customer isolation, and Redis Lua token-bucket rate limiting.
            </p>
          </div>
        </div>
      </section>
    </PublicLayout>
  );
}
