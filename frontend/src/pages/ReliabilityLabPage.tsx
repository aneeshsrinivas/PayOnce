import React, { useEffect, useState } from 'react';
import { apiRequest, ApiError } from '../lib/api/client';
import { DashboardShell } from './DashboardPages';

interface ScenarioDef {
  type: string;
  title: string;
  expectedStatus: string;
  description: string;
}

interface LabRunDetail {
  runId: string;
  scenarioType: string;
  verdict: string;
  orderId: string;
  paymentAttemptId: string;
  provider: string;
  financialStatus: string;
  financialSummary: {
    intendedPaise: number;
    grossPaise: number;
    refundedPaise: number;
    netPaise: number;
    expectedNetPaise?: number;
    persistedAttemptCount?: number;
    successfulAttemptCount?: number;
    refundId?: string | null;
    refundStatus?: string | null;
  };
  invariants?: Array<{ name: string; passed: boolean; detail: string }>;
  riskAssessment: {
    assessment_status: string;
    risk_band: string | null;
    risk_score: number | null;
    model_version: string | null;
  } | null;
  timeline: Array<{ event: string; timestamp: string; status: string }>;
}

const formatPaise = (p: number) => `₹${(p / 100).toFixed(2)}`;

export function ReliabilityLabPage() {
  const [scenarios, setScenarios] = useState<ScenarioDef[]>([]);
  const [hyperswitchConfigured, setHyperswitchConfigured] = useState(false);
  const [sandboxNotice, setSandboxNotice] = useState('SANDBOX SIMULATION — NO REAL MONEY');
  const [activeRun, setActiveRun] = useState<LabRunDetail | null>(null);
  const [running, setRunning] = useState(false);
  const [err, setErr] = useState('');

  useEffect(() => {
    apiRequest<{ sandboxNotice: string; hyperswitchConfigured: boolean; scenarios: ScenarioDef[] }>(
      '/v1/merchant/lab/scenarios',
      { auth: true },
    )
      .then((res) => {
        setScenarios(res.scenarios);
        setHyperswitchConfigured(res.hyperswitchConfigured);
        setSandboxNotice(res.sandboxNotice);
      })
      .catch((e) => setErr(e instanceof ApiError ? e.message : 'Failed to load Reliability Lab'));
  }, []);

  useEffect(() => {
    if (!activeRun || activeRun.verdict !== 'RUNNING') return;
    const timer = window.setInterval(() => {
      apiRequest<LabRunDetail>(`/v1/merchant/lab/runs/${activeRun.runId}`, { auth: true })
        .then((res) => setActiveRun(res))
        .catch(() => {});
    }, 1500);
    return () => window.clearInterval(timer);
  }, [activeRun]);

  const startScenario = async (scenarioType: string) => {
    setErr('');
    setRunning(true);
    try {
      const started = await apiRequest<{ runId: string }>('/v1/merchant/lab/runs', {
        method: 'POST',
        auth: true,
        body: JSON.stringify({ scenarioType, amountPaise: 25000 }),
      });
      const detail = await apiRequest<LabRunDetail>(`/v1/merchant/lab/runs/${started.runId}`, { auth: true });
      setActiveRun(detail);
    } catch (e) {
      setErr(e instanceof ApiError ? e.message : 'Failed to start scenario');
    } finally {
      setRunning(false);
    }
  };

  return (
    <DashboardShell title="Payment Reliability Lab">
      <div className="surface" style={{ padding: 16, marginBottom: 18, display: 'flex', justifyContent: 'space-between', flexWrap: 'wrap', gap: 12 }}>
        <div>
          <div style={{ fontWeight: 700 }}>{sandboxNotice}</div>
          <div style={{ fontSize: '0.85rem', color: 'var(--text-secondary)' }}>
            Execute real PayOnce sandbox scenarios and inspect persisted lifecycle events, financial totals, and advisory risk assessments.
          </div>
        </div>
        <div style={{ fontSize: '0.85rem' }}>
          Hyperswitch Sandbox: <strong>{hyperswitchConfigured ? 'Configured' : 'Not configured (MOCK active)'}</strong>
        </div>
      </div>

      {err && <div role="alert" className="surface" style={{ padding: 14, color: '#dc2626', marginBottom: 16 }}>{err}</div>}

      <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(220px, 1fr))', gap: 14, marginBottom: 20 }}>
        {scenarios.map((s) => (
          <div key={s.type} className="surface" style={{ padding: 16, display: 'flex', flexDirection: 'column', justifyContent: 'space-between', gap: 10 }}>
            <div>
              <div style={{ fontWeight: 600, marginBottom: 4 }}>{s.title}</div>
              <div style={{ fontSize: '0.82rem', color: 'var(--text-secondary)', marginBottom: 6 }}>{s.description}</div>
              <div style={{ fontSize: '0.78rem' }}>Expected: <strong>{s.expectedStatus}</strong></div>
            </div>
            <button type="button" className="btn btn-primary" disabled={running} onClick={() => startScenario(s.type)}>
              Run Scenario
            </button>
          </div>
        ))}
      </div>

      {activeRun && (
        <div className="surface" style={{ padding: 18 }}>
          <div style={{ display: 'flex', justifyContent: 'space-between', flexWrap: 'wrap', gap: 10, marginBottom: 14 }}>
            <div>
              <strong>Run: <span className="mono">{activeRun.runId.slice(0, 8)}...</span></strong> ({activeRun.scenarioType})
            </div>
            <div>
              Verdict: <strong>{activeRun.verdict}</strong> | Financial Status: <strong>{activeRun.financialStatus}</strong>
            </div>
          </div>

          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(150px, 1fr))', gap: 10, marginBottom: 16 }}>
            <div className="surface" style={{ padding: 10 }}>Intended: <strong>{formatPaise(activeRun.financialSummary.intendedPaise)}</strong></div>
            <div className="surface" style={{ padding: 10 }}>Gross: <strong>{formatPaise(activeRun.financialSummary.grossPaise)}</strong></div>
            <div className="surface" style={{ padding: 10 }}>Refunded: <strong>{formatPaise(activeRun.financialSummary.refundedPaise)}</strong></div>
            <div className="surface" style={{ padding: 10 }}>Net: <strong>{formatPaise(activeRun.financialSummary.netPaise)}</strong></div>
          </div>

          <div style={{ fontSize: '0.82rem', marginBottom: 12, display: 'grid', gap: 4 }}>
            <div>Order ID: <span className="mono">{activeRun.orderId}</span></div>
            <div>Attempt ID: <span className="mono">{activeRun.paymentAttemptId}</span> | Provider: <strong>{activeRun.provider}</strong></div>
            <div>Persisted Attempts: <strong>{activeRun.financialSummary.persistedAttemptCount ?? 1}</strong> | Successful Attempts: <strong>{activeRun.financialSummary.successfulAttemptCount ?? 0}</strong></div>
            {activeRun.financialSummary.refundId && (
              <div>Corrective Refund: <span className="mono">{activeRun.financialSummary.refundId}</span> ({activeRun.financialSummary.refundStatus})</div>
            )}
          </div>

          {activeRun.invariants && activeRun.invariants.length > 0 && (
            <div style={{ marginBottom: 14 }}>
              <div style={{ fontWeight: 600, marginBottom: 6 }}>Scenario Invariants</div>
              {activeRun.invariants.map((inv, i) => (
                <div key={i} style={{ fontSize: '0.84rem' }}>
                  <strong>{inv.passed ? 'PASS' : 'FAIL'}</strong> — {inv.name} ({inv.detail})
                </div>
              ))}
            </div>
          )}

          {activeRun.riskAssessment && (
            <div style={{ fontSize: '0.86rem', marginBottom: 14 }}>
              Advisory Risk: <strong>{activeRun.riskAssessment.risk_band || activeRun.riskAssessment.assessment_status}</strong>
              {activeRun.riskAssessment.risk_score !== null ? ` (Score: ${activeRun.riskAssessment.risk_score})` : ''}
              {activeRun.riskAssessment.model_version ? ` — ${activeRun.riskAssessment.model_version}` : ''}
            </div>
          )}

          <div style={{ fontWeight: 600, marginBottom: 8 }}>Lifecycle Timeline</div>
          <div style={{ display: 'grid', gap: 6, fontSize: '0.85rem' }}>
            {activeRun.timeline.map((ev, idx) => (
              <div key={idx} style={{ display: 'flex', justifyContent: 'space-between', borderBottom: '1px solid var(--border)', paddingBottom: 4 }}>
                <span>{ev.event}</span>
                <span className="mono" style={{ color: 'var(--text-secondary)' }}>{new Date(ev.timestamp).toISOString()}</span>
              </div>
            ))}
          </div>
        </div>
      )}

      <div className="surface" style={{ padding: 18, marginTop: 20 }}>
        <div style={{ fontWeight: 600, marginBottom: 8 }}>Advanced Engineering Experiments (Owner-Operated CLI / Integration)</div>
        <div style={{ fontSize: '0.84rem', color: 'var(--text-secondary)', display: 'grid', gap: 6 }}>
          <div><strong>Duplicate Collection &amp; Corrective Refund:</strong> Executed via <span className="mono">simulation/experiments/e6_phase4_benchmark.py</span> (verified 10/10 corrective refunds) to preserve <span className="mono">PaymentAttemptService</span> active-attempt safeguards.</div>
          <div><strong>Signed Duplicate Webhook Replay:</strong> Verified via <span className="mono">Phase5And6SecurityAndRateLimitIntegrationTest</span> and <span className="mono">/v1/webhooks/processor</span> HMAC-SHA256 deduplication.</div>
        </div>
      </div>
    </DashboardShell>
  );
}
