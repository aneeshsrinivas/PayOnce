import { useState } from 'react';
import { motion, useReducedMotion } from 'framer-motion';

const STATES = ['CREATED', 'INITIATED', 'SUBMITTING', 'PENDING', 'PAID'] as const;

export function TransactionLifecycleDiagram() {
  const reduced = useReducedMotion();
  const [uncertainPath, setUncertainPath] = useState(false);

  return (
    <div className="surface" style={{ padding: 24 }}>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 12, marginBottom: 20 }}>
        <div>
          <span className="badge badge-neutral">TRANSACTION LIFECYCLE</span>
          <h3 style={{ marginTop: 8, fontSize: '1.15rem' }}>
            {uncertainPath ? 'Uncertain-response recovery path' : 'Authoritative state progression'}
          </h3>
        </div>
        <button
          type="button"
          className="btn btn-secondary"
          onClick={() => setUncertainPath((v) => !v)}
        >
          {uncertainPath ? 'Show normal flow' : 'Simulate lost response'}
        </button>
      </div>

      <div style={{ display: 'flex', alignItems: 'center', gap: 10, flexWrap: 'wrap' }}>
        {STATES.map((st, idx) => (
          <div key={st} style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
            <motion.div
              initial={reduced ? false : { opacity: 0, y: 8 }}
              animate={{ opacity: 1, y: 0 }}
              transition={{ duration: 0.35, delay: reduced ? 0 : idx * 0.08 }}
              style={{
                padding: '8px 12px',
                borderRadius: 'var(--radius-sm)',
                border: '1px solid var(--border-strong)',
                background: st === 'PAID' ? 'var(--status-success-bg)' : 'var(--bg-canvas)',
                color: st === 'PAID' ? 'var(--status-success)' : 'var(--text-primary)',
                fontFamily: 'var(--font-mono)',
                fontSize: '0.8rem',
                fontWeight: 600,
              }}
            >
              {st}
            </motion.div>
            {idx < STATES.length - 1 && (
              <span aria-hidden="true" style={{ color: 'var(--text-muted)', fontFamily: 'var(--font-mono)' }}>→</span>
            )}
          </div>
        ))}
      </div>

      {uncertainPath && (
        <motion.div
          initial={reduced ? false : { opacity: 0 }}
          animate={{ opacity: 1 }}
          style={{
            marginTop: 18,
            padding: 14,
            borderRadius: 'var(--radius-sm)',
            background: 'var(--status-warning-bg)',
            border: '1px solid #F3D9A4',
            fontSize: '0.88rem',
          }}
        >
          <strong>Response lost after processor commit:</strong> PayOnce retains the original{' '}
          <span className="mono">external_operation_id</span>, holds the order in <span className="mono">PENDING</span>,
          and polls processor status with exponential backoff until <span className="mono">PAID</span> is confirmed—never
          authorizing a second charge.
        </motion.div>
      )}
    </div>
  );
}

export function DuplicateCorrectionVisual() {
  const reduced = useReducedMotion();
  const [step, setStep] = useState<'detected' | 'refunded'>('refunded');

  return (
    <div className="surface" style={{ padding: 24 }}>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 12, marginBottom: 16 }}>
        <div>
          <span className="badge badge-warning">ILLUSTRATIVE SANDBOX EXAMPLE</span>
          <h3 style={{ marginTop: 8, fontSize: '1.15rem' }}>Automatic corrective refund</h3>
        </div>
        <button
          type="button"
          className="btn btn-secondary"
          onClick={() => setStep((s) => (s === 'detected' ? 'refunded' : 'detected'))}
        >
          {step === 'detected' ? 'Apply corrective refund' : 'Replay duplicate detection'}
        </button>
      </div>

      <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(170px, 1fr))', gap: 12 }}>
        <div style={{ padding: 14, border: '1px solid var(--border-subtle)', borderRadius: 'var(--radius-sm)' }}>
          <div style={{ fontSize: '0.8rem', color: 'var(--text-muted)' }}>Original collection</div>
          <div className="tabular-nums" style={{ fontSize: '1.35rem', fontWeight: 700 }}>₹100.00</div>
        </div>
        <div style={{ padding: 14, border: '1px solid var(--border-subtle)', borderRadius: 'var(--radius-sm)' }}>
          <div style={{ fontSize: '0.8rem', color: 'var(--text-muted)' }}>Additional collection</div>
          <div className="tabular-nums" style={{ fontSize: '1.35rem', fontWeight: 700, color: 'var(--status-error)' }}>+₹100.00</div>
        </div>
        <motion.div
          animate={reduced ? undefined : { opacity: step === 'refunded' ? 1 : 0.45 }}
          style={{ padding: 14, border: '1px solid var(--border-subtle)', borderRadius: 'var(--radius-sm)' }}
        >
          <div style={{ fontSize: '0.8rem', color: 'var(--text-muted)' }}>Corrective refund</div>
          <div className="tabular-nums" style={{ fontSize: '1.35rem', fontWeight: 700, color: 'var(--brand-primary)' }}>
            {step === 'refunded' ? '-₹100.00' : 'PENDING'}
          </div>
        </motion.div>
        <div style={{ padding: 14, border: '1px solid var(--border-subtle)', borderRadius: 'var(--radius-sm)', background: 'var(--status-success-bg)' }}>
          <div style={{ fontSize: '0.8rem', color: 'var(--status-success)' }}>Final net collection</div>
          <div className="tabular-nums" style={{ fontSize: '1.35rem', fontWeight: 700, color: 'var(--status-success)' }}>
            {step === 'refunded' ? '₹100.00' : '₹200.00'}
          </div>
        </div>
      </div>
    </div>
  );
}
