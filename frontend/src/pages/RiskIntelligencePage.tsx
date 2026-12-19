import React, { useEffect, useState } from 'react';
import { apiRequest, ApiError } from '../lib/api/client';
import { DashboardShell } from './DashboardPages';

const formatPaise = (paise: number) => `₹${(paise / 100).toFixed(2)}`;

interface RiskSummary {
  days: number;
  totalAssessments: number;
  completedAssessments: number;
  unavailableAssessments: number;
  highRiskAssessments: number;
  mediumRiskAssessments: number;
  lowRiskAssessments: number;
  availabilityRatePct: number;
  highRiskRatePct: number;
  advisoryNotice: string;
}

interface RiskAssessmentItem {
  id: string;
  order_id: string;
  payment_attempt_id: string;
  amount_paise: number;
  assessment_status: string;
  assessment_mode: string;
  risk_score: number | null;
  risk_band: string | null;
  rule_score: number | null;
  model_version: string | null;
  feature_schema_version: string;
  reasonCodes: string[];
  error_category: string | null;
  assessed_at: string;
}

export function RiskIntelligencePage() {
  const [days, setDays] = useState(7);
  const [bandFilter, setBandFilter] = useState('');
  const [statusFilter, setStatusFilter] = useState('');
  const [page, setPage] = useState(0);
  const [summary, setSummary] = useState<RiskSummary | null>(null);
  const [items, setItems] = useState<RiskAssessmentItem[]>([]);
  const [total, setTotal] = useState(0);
  const [selected, setSelected] = useState<RiskAssessmentItem | null>(null);
  const [detailLoading, setDetailLoading] = useState(false);
  const [detailErr, setDetailErr] = useState('');
  const [loading, setLoading] = useState(true);
  const [err, setErr] = useState('');

  const openDetail = (item: RiskAssessmentItem) => {
    setSelected(item);
    setDetailErr('');
    setDetailLoading(true);
    apiRequest<RiskAssessmentItem>(`/v1/merchant/risk/assessments/${item.id}`, { auth: true })
      .then((fresh) => setSelected(fresh))
      .catch((e) => setDetailErr(e instanceof ApiError ? e.message : 'Failed to load assessment details'))
      .finally(() => setDetailLoading(false));
  };

  useEffect(() => {
    if (!selected) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') setSelected(null);
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [selected]);

  useEffect(() => {
    let active = true;
    setLoading(true);
    setErr('');
    const params = new URLSearchParams({ page: String(page), size: '10' });
    if (bandFilter) params.set('band', bandFilter);
    if (statusFilter) params.set('status', statusFilter);

    Promise.all([
      apiRequest<RiskSummary>(`/v1/merchant/risk/summary?days=${days}`, { auth: true }),
      apiRequest<{ items: RiskAssessmentItem[]; total: number }>(`/v1/merchant/risk/assessments?${params.toString()}`, { auth: true }),
    ])
      .then(([sumRes, listRes]) => {
        if (!active) return;
        setSummary(sumRes);
        setItems(listRes.items);
        setTotal(listRes.total);
      })
      .catch((e) => {
        if (!active) return;
        setErr(e instanceof ApiError ? e.message : 'Failed to load risk intelligence');
      })
      .finally(() => {
        if (active) setLoading(false);
      });
    return () => { active = false; };
  }, [days, bandFilter, statusFilter, page]);

  return (
    <DashboardShell title="Risk Intelligence">

      <div className="surface" style={{ padding: 16, marginBottom: 18, display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 12 }}>
        <div>
          <div style={{ fontWeight: 600 }}>Advisory Risk Scoring (Synthetic-Data Model)</div>
          <div style={{ fontSize: '0.85rem', color: 'var(--text-secondary)' }}>
            {summary?.advisoryNotice || 'Suspicious pattern indicators are advisory only; authoritative payment settlement remains independent.'}
          </div>
        </div>
        <select
          aria-label="Time range"
          value={days}
          onChange={(e) => { setDays(Number(e.target.value)); setPage(0); }}
          style={{ padding: '6px 10px', borderRadius: 6 }}
        >
          <option value={1}>Last 24 hours</option>
          <option value={7}>Last 7 days</option>
          <option value={30}>Last 30 days</option>
        </select>
      </div>

      {err && <div role="alert" className="surface" style={{ padding: 16, color: '#dc2626', marginBottom: 16 }}>{err}</div>}
      {loading && !summary && <div className="surface" style={{ padding: 24 }}>Loading risk intelligence...</div>}

      {summary && (
        <>
          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(180px, 1fr))', gap: 14, marginBottom: 20 }}>
            <div className="surface" style={{ padding: 16 }}>
              <div style={{ fontSize: '0.8rem', color: 'var(--text-secondary)' }}>Total Assessments</div>
              <div className="tabular-nums" style={{ fontSize: '1.6rem', fontWeight: 700 }}>{summary.totalAssessments}</div>
            </div>
            <div className="surface" style={{ padding: 16 }}>
              <div style={{ fontSize: '0.8rem', color: 'var(--text-secondary)' }}>Completed</div>
              <div className="tabular-nums" style={{ fontSize: '1.6rem', fontWeight: 700 }}>{summary.completedAssessments}</div>
            </div>
            <div className="surface" style={{ padding: 16 }}>
              <div style={{ fontSize: '0.8rem', color: 'var(--text-secondary)' }}>High-Risk Flagged</div>
              <div className="tabular-nums" style={{ fontSize: '1.6rem', fontWeight: 700 }}>{summary.highRiskAssessments}</div>
            </div>
            <div className="surface" style={{ padding: 16 }}>
              <div style={{ fontSize: '0.8rem', color: 'var(--text-secondary)' }}>Medium-Risk</div>
              <div className="tabular-nums" style={{ fontSize: '1.6rem', fontWeight: 700 }}>{summary.mediumRiskAssessments}</div>
            </div>
            <div className="surface" style={{ padding: 16 }}>
              <div style={{ fontSize: '0.8rem', color: 'var(--text-secondary)' }}>Unavailable</div>
              <div className="tabular-nums" style={{ fontSize: '1.6rem', fontWeight: 700 }}>{summary.unavailableAssessments}</div>
            </div>
            <div className="surface" style={{ padding: 16 }}>
              <div style={{ fontSize: '0.8rem', color: 'var(--text-secondary)' }}>Availability</div>
              <div className="tabular-nums" style={{ fontSize: '1.6rem', fontWeight: 700 }}>
                {summary.totalAssessments > 0 ? `${summary.availabilityRatePct}%` : 'N/A'}
              </div>
            </div>
          </div>

          <div className="surface" style={{ padding: 16, marginBottom: 20 }}>
            <div style={{ fontWeight: 600, marginBottom: 10 }}>Risk Distribution</div>
            <div style={{ display: 'grid', gap: 8, fontSize: '0.88rem' }}>
              {[
                { label: 'LOW', count: summary.lowRiskAssessments, color: '#16a34a' },
                { label: 'MEDIUM', count: summary.mediumRiskAssessments, color: '#d97706' },
                { label: 'HIGH', count: summary.highRiskAssessments, color: '#dc2626' },
                { label: 'UNAVAILABLE', count: summary.unavailableAssessments, color: '#64748b' },
              ].map((b) => {
                const pct = summary.totalAssessments > 0 ? Math.round((b.count / summary.totalAssessments) * 100) : 0;
                return (
                  <div key={b.label} style={{ display: 'grid', gridTemplateColumns: '100px 1fr 70px', alignItems: 'center', gap: 10 }}>
                    <span>{b.label}</span>
                    <div style={{ background: 'var(--border)', height: 10, borderRadius: 999, overflow: 'hidden' }}>
                      <div style={{ width: `${pct}%`, background: b.color, height: '100%' }} />
                    </div>
                    <span className="tabular-nums" style={{ textAlign: 'right' }}>{b.count} ({pct}%)</span>
                  </div>
                );
              })}
            </div>
          </div>
        </>
      )}

      <div className="surface" style={{ padding: 16 }}>
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 10, marginBottom: 14 }}>
          <div style={{ fontWeight: 600 }}>Recent Risk Assessments ({total})</div>
          <div style={{ display: 'flex', gap: 8 }}>
            <select aria-label="Filter by band" value={bandFilter} onChange={(e) => { setBandFilter(e.target.value); setPage(0); }}>
              <option value="">All bands</option>
              <option value="LOW">LOW</option>
              <option value="MEDIUM">MEDIUM</option>
              <option value="HIGH">HIGH</option>
            </select>
            <select aria-label="Filter by status" value={statusFilter} onChange={(e) => { setStatusFilter(e.target.value); setPage(0); }}>
              <option value="">All statuses</option>
              <option value="COMPLETED">COMPLETED</option>
              <option value="UNAVAILABLE">UNAVAILABLE</option>
            </select>
          </div>
        </div>

        {items.length === 0 ? (
          <p style={{ color: 'var(--text-secondary)' }}>No risk assessments recorded for the selected filters.</p>
        ) : (
          <div style={{ overflowX: 'auto' }}>
            <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: '0.88rem' }}>
              <thead>
                <tr style={{ textAlign: 'left', borderBottom: '1px solid var(--border)' }}>
                  <th style={{ padding: 8 }}>Order ID</th>
                  <th style={{ padding: 8 }}>Amount</th>
                  <th style={{ padding: 8 }}>Score</th>
                  <th style={{ padding: 8 }}>Band</th>
                  <th style={{ padding: 8 }}>Status</th>
                  <th style={{ padding: 8 }}>Model</th>
                  <th style={{ padding: 8 }}>Details</th>
                </tr>
              </thead>
              <tbody>
                {items.map((it) => (
                  <tr key={it.id} style={{ borderBottom: '1px solid var(--border)' }}>
                    <td className="mono" style={{ padding: 8 }}>{it.order_id.slice(0, 8)}...</td>
                    <td className="tabular-nums" style={{ padding: 8 }}>{formatPaise(it.amount_paise)}</td>
                    <td className="tabular-nums" style={{ padding: 8 }}>{it.risk_score !== null ? it.risk_score.toFixed(1) : '—'}</td>
                    <td style={{ padding: 8 }}>{it.risk_band || 'UNAVAILABLE'}</td>
                    <td style={{ padding: 8 }}>{it.assessment_status}</td>
                    <td className="mono" style={{ padding: 8 }}>{it.model_version || '—'}</td>
                    <td style={{ padding: 8 }}>
                      <button type="button" className="btn btn-secondary" onClick={() => openDetail(it)}>
                        Inspect
                      </button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}

        <div style={{ display: 'flex', justifyContent: 'space-between', marginTop: 12 }}>
          <button type="button" className="btn btn-secondary" disabled={page === 0} onClick={() => setPage((p) => Math.max(0, p - 1))}>Previous</button>
          <button type="button" className="btn btn-secondary" disabled={(page + 1) * 10 >= total} onClick={() => setPage((p) => p + 1)}>Next</button>
        </div>
      </div>

      {selected && (
        <div
          role="dialog"
          aria-modal="true"
          aria-label="Assessment Details"
          onClick={() => setSelected(null)}
          style={{
            position: 'fixed',
            inset: 0,
            background: 'rgba(15, 23, 42, 0.55)',
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'center',
            padding: 16,
            zIndex: 1000,
          }}
        >
          <div
            className="surface"
            onClick={(e) => e.stopPropagation()}
            style={{ width: '100%', maxWidth: 560, maxHeight: '90vh', overflowY: 'auto', padding: 20, border: '1px solid var(--border)' }}
          >
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 12 }}>
              <strong style={{ fontSize: '1.05rem' }}>Assessment Details</strong>
              <button type="button" className="btn btn-secondary" onClick={() => setSelected(null)}>Close</button>
            </div>
            {detailLoading && <div style={{ fontSize: '0.85rem', color: 'var(--text-secondary)', marginBottom: 8 }}>Loading latest assessment details...</div>}
            {detailErr && <div role="alert" style={{ fontSize: '0.85rem', color: '#dc2626', marginBottom: 8 }}>{detailErr}</div>}
            <div style={{ fontSize: '0.88rem', display: 'grid', gap: 8 }}>
              <div>Order ID: <span className="mono">{selected.order_id}</span></div>
              <div>Attempt ID: <span className="mono">{selected.payment_attempt_id}</span></div>
              <div>Amount: <strong className="tabular-nums">{formatPaise(selected.amount_paise)}</strong></div>
              <div>Assessment Status: <strong>{selected.assessment_status}</strong> ({selected.assessment_mode})</div>
              <div>Model Score: <strong>{selected.risk_score !== null ? selected.risk_score : 'Unavailable'}</strong> | Risk Band: <strong>{selected.risk_band || 'UNAVAILABLE'}</strong></div>
              <div>Rule Baseline Score: <strong>{selected.rule_score !== null ? selected.rule_score : '—'}</strong></div>
              <div>Model Version: <span className="mono">{selected.model_version || 'N/A'}</span> | Schema: <span className="mono">{selected.feature_schema_version}</span></div>
              <div>Assessed At: <span className="mono">{new Date(selected.assessed_at).toISOString()}</span></div>
              <div>Triggered Rule Indicators: {selected.reasonCodes.length > 0 ? selected.reasonCodes.join(', ') : 'None'}</div>
              <div>Model Contributions: <span style={{ color: 'var(--text-secondary)' }}>Not persisted for historical assessments</span></div>
              <div style={{ fontSize: '0.8rem', color: 'var(--text-secondary)', marginTop: 4, borderTop: '1px solid var(--border)', paddingTop: 8 }}>
                Advisory synthetic-model assessment only; authoritative financial settlement remains independent.
              </div>
            </div>
          </div>
        </div>
      )}
    </DashboardShell>
  );
}
