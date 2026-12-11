import React, { useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { Eye, EyeOff } from 'lucide-react';
import { PublicLayout } from '../components/layout/PublicLayout';
import { PageMeta } from '../components/seo/PageMeta';
import { useAuth } from '../features/auth/AuthContext';
import { ApiError } from '../lib/api/client';
import { trackEvent } from '../lib/security/analytics';

export function LoginPage() {
  const { login } = useAuth();
  const nav = useNavigate();
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [showPw, setShowPw] = useState(false);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);

  async function onSubmit(e: React.FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError('');
    try {
      await login(email, password);
      trackEvent('login_completed');
      nav('/dashboard');
    } catch (err) {
      if (err instanceof ApiError && err.status === 429) {
        setError(`Too many login attempts. Retry after ${err.retryAfterSeconds || 60} seconds.`);
      } else {
        setError(err instanceof ApiError ? err.message : 'Login failed');
      }
    } finally {
      setBusy(false);
    }
  }

  return (
    <PublicLayout>
      <PageMeta title="Sign in — PayOnce" description="Sign in to your PayOnce sandbox merchant account." noindex />
      <div className="container" style={{ padding: '56px 20px', maxWidth: 440 }}>
        <h1 style={{ fontSize: '1.85rem', marginBottom: 8 }}>Sign in</h1>
        <p style={{ color: 'var(--text-secondary)', fontSize: '0.92rem', marginBottom: 20 }}>
          Access your sandbox merchant dashboard.
        </p>
        <form onSubmit={onSubmit} className="surface" style={{ padding: 24, display: 'flex', flexDirection: 'column', gap: 14 }}>
          <label>
            Email
            <input type="email" required value={email} onChange={(e) => setEmail(e.target.value)} style={{ width: '100%', padding: 9, marginTop: 4 }} />
          </label>
          <label>
            Password
            <div style={{ display: 'flex', gap: 6, marginTop: 4 }}>
              <input type={showPw ? 'text' : 'password'} required value={password} onChange={(e) => setPassword(e.target.value)} style={{ flex: 1, padding: 9 }} />
              <button type="button" className="btn btn-secondary" aria-label={showPw ? 'Hide password' : 'Show password'} onClick={() => setShowPw((v) => !v)} style={{ padding: '0 10px' }}>
                {showPw ? <EyeOff size={16} /> : <Eye size={16} />}
              </button>
            </div>
          </label>
          {error && <div role="alert" style={{ color: 'var(--status-error)', fontSize: '0.88rem' }}>{error}</div>}
          <button type="submit" className="btn btn-primary" disabled={busy}>{busy ? 'Signing in...' : 'Sign in'}</button>
          <div style={{ fontSize: '0.86rem', color: 'var(--text-secondary)' }}>
            Need a sandbox account? <Link to="/register" style={{ color: 'var(--brand-primary)', fontWeight: 600 }}>Register</Link>
          </div>
        </form>
      </div>
    </PublicLayout>
  );
}

export function RegisterPage() {
  const { register } = useAuth();
  const nav = useNavigate();
  const [merchantName, setMerchantName] = useState('');
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [confirm, setConfirm] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);

  async function onSubmit(e: React.FormEvent) {
    e.preventDefault();
    if (password !== confirm) {
      setError('Passwords do not match');
      return;
    }
    setBusy(true);
    setError('');
    try {
      await register(email, password, merchantName);
      trackEvent('registration_completed');
      nav('/dashboard');
    } catch (err) {
      if (err instanceof ApiError && err.status === 429) {
        setError(`Too many registration attempts. Retry after ${err.retryAfterSeconds || 60} seconds.`);
      } else {
        setError(err instanceof ApiError ? err.message : 'Registration failed');
      }
    } finally {
      setBusy(false);
    }
  }

  return (
    <PublicLayout>
      <PageMeta title="Create Sandbox Account — PayOnce" description="Create a PayOnce sandbox merchant account." noindex />
      <div className="container" style={{ padding: '56px 20px', maxWidth: 440 }}>
        <h1 style={{ fontSize: '1.85rem', marginBottom: 8 }}>Create sandbox account</h1>
        <p style={{ color: 'var(--text-secondary)', fontSize: '0.92rem', marginBottom: 20 }}>
          Sandbox only — no real money is processed.
        </p>
        <form onSubmit={onSubmit} className="surface" style={{ padding: 24, display: 'flex', flexDirection: 'column', gap: 14 }}>
          <label>
            Merchant / Stall Name
            <input required minLength={2} value={merchantName} onChange={(e) => setMerchantName(e.target.value)} style={{ width: '100%', padding: 9, marginTop: 4 }} />
          </label>
          <label>
            Email
            <input type="email" required value={email} onChange={(e) => setEmail(e.target.value)} style={{ width: '100%', padding: 9, marginTop: 4 }} />
          </label>
          <label>
            Password (min 8 chars)
            <input type="password" required minLength={8} value={password} onChange={(e) => setPassword(e.target.value)} style={{ width: '100%', padding: 9, marginTop: 4 }} />
          </label>
          <label>
            Confirm Password
            <input type="password" required minLength={8} value={confirm} onChange={(e) => setConfirm(e.target.value)} style={{ width: '100%', padding: 9, marginTop: 4 }} />
          </label>
          {error && <div role="alert" style={{ color: 'var(--status-error)', fontSize: '0.88rem' }}>{error}</div>}
          <button type="submit" className="btn btn-primary" disabled={busy}>{busy ? 'Creating...' : 'Create account'}</button>
          <div style={{ fontSize: '0.86rem', color: 'var(--text-secondary)' }}>
            Already registered? <Link to="/login" style={{ color: 'var(--brand-primary)', fontWeight: 600 }}>Sign in</Link>
          </div>
        </form>
      </div>
    </PublicLayout>
  );
}
