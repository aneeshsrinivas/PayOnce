import React, { useState } from 'react';
import { Link, Navigate, useLocation, useNavigate } from 'react-router-dom';
import { ArrowLeft, Eye, EyeOff } from 'lucide-react';
import { BrandLogo } from '../components/brand/BrandLogo';
import { PageMeta } from '../components/seo/PageMeta';
import { useAuth } from '../features/auth/AuthContext';
import { ApiError } from '../lib/api/client';
import { trackEvent } from '../lib/security/analytics';

function AuthLayout({ children }: { children: React.ReactNode }) {
  return (
    <div style={{ minHeight: '100vh', display: 'flex', flexDirection: 'column', background: '#F5F7F0', color: '#10110D' }}>
      <header style={{ padding: '18px 24px', display: 'flex', alignItems: 'center', justifyContent: 'space-between', maxWidth: 1180, width: '100%', margin: '0 auto' }}>
        <Link to="/" aria-label="PayOnce Home">
          <BrandLogo />
        </Link>
        <Link to="/" style={{ display: 'inline-flex', alignItems: 'center', gap: 6, fontSize: '0.9rem', fontWeight: 500, color: '#475569' }}>
          <ArrowLeft size={15} /> Back to home
        </Link>
      </header>

      <main style={{ flex: 1, display: 'flex', alignItems: 'center', justifyContent: 'center', padding: '24px 20px' }}>
        <div style={{ width: '100%', maxWidth: 440 }}>
          {children}
        </div>
      </main>

      <footer style={{ padding: '20px 24px', textAlign: 'center', fontSize: '0.82rem', color: '#64748B' }}>
        <span>Sandbox simulation only — no real money is processed. </span>
        <Link to="/privacy" style={{ textDecoration: 'underline', marginLeft: 8 }}>Privacy</Link>
        <Link to="/terms" style={{ textDecoration: 'underline', marginLeft: 12 }}>Terms</Link>
      </footer>
    </div>
  );
}

function PasswordInput({
  value,
  onChange,
  minLength,
}: {
  value: string;
  onChange: (v: string) => void;
  minLength?: number;
}) {
  const [show, setShow] = useState(false);
  return (
    <div style={{ position: 'relative', marginTop: 6 }}>
      <input
        type={show ? 'text' : 'password'}
        required
        minLength={minLength}
        value={value}
        onChange={(e) => onChange(e.target.value)}
        style={{ width: '100%', padding: '10px 42px 10px 12px', borderRadius: 8, border: '1px solid #CBD5E1', background: '#fff' }}
      />
      <button
        type="button"
        aria-label={show ? 'Hide password' : 'Show password'}
        onClick={() => setShow((v) => !v)}
        style={{
          position: 'absolute',
          right: 8,
          top: '50%',
          transform: 'translateY(-50%)',
          background: 'transparent',
          border: 'none',
          cursor: 'pointer',
          padding: 4,
          color: '#475569',
          display: 'inline-flex',
          alignItems: 'center',
        }}
      >
        {show ? <EyeOff size={16} /> : <Eye size={16} />}
      </button>
    </div>
  );
}

export function LoginPage() {
  const { user, login } = useAuth();
  const nav = useNavigate();
  const loc = useLocation();
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);

  const rawFrom = (loc.state as { from?: string } | null)?.from;
  const safeDest = rawFrom && rawFrom.startsWith('/') && !rawFrom.startsWith('//') ? rawFrom : '/dashboard';
  if (user) return <Navigate to={safeDest} replace />;

  async function onSubmit(e: React.FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError('');
    try {
      await login(email, password);
      trackEvent('login_completed');
      nav(safeDest, { replace: true });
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
    <AuthLayout>
      <PageMeta title="Sign in — PayOnce" description="Sign in to your PayOnce sandbox merchant account." noindex />
      <h1 style={{ fontSize: '1.85rem', marginBottom: 6 }}>Sign in</h1>
      <p style={{ color: '#475569', fontSize: '0.94rem', marginBottom: 20 }}>
        Access your sandbox merchant dashboard.
      </p>
      <form onSubmit={onSubmit} className="surface" style={{ padding: 26, display: 'flex', flexDirection: 'column', gap: 16 }}>
        <label style={{ fontSize: '0.9rem', fontWeight: 500 }}>
          Email
          <input
            type="email"
            required
            value={email}
            onChange={(e) => setEmail(e.target.value)}
            style={{ width: '100%', padding: '10px 12px', marginTop: 6, borderRadius: 8, border: '1px solid #CBD5E1', background: '#fff' }}
          />
        </label>
        <label style={{ fontSize: '0.9rem', fontWeight: 500 }}>
          Password
          <PasswordInput value={password} onChange={setPassword} />
        </label>
        {error && <div role="alert" style={{ color: 'var(--status-error)', fontSize: '0.88rem' }}>{error}</div>}
        <button type="submit" className="btn btn-primary" disabled={busy} style={{ borderRadius: 999, background: '#F04405', padding: '11px 18px' }}>
          {busy ? 'Signing in...' : 'Sign in'}
        </button>
        <div style={{ fontSize: '0.88rem', color: '#475569', textAlign: 'center' }}>
          Need a sandbox account? <Link to="/register" style={{ color: '#F04405', fontWeight: 600 }}>Register</Link>
        </div>
      </form>
    </AuthLayout>
  );
}

export function RegisterPage() {
  const { user, register } = useAuth();
  const nav = useNavigate();
  const [merchantName, setMerchantName] = useState('');
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [confirm, setConfirm] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);

  if (user) return <Navigate to="/dashboard" replace />;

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
      nav('/dashboard', { replace: true });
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
    <AuthLayout>
      <PageMeta title="Create Sandbox Account — PayOnce" description="Create a PayOnce sandbox merchant account." noindex />
      <h1 style={{ fontSize: '1.85rem', marginBottom: 6 }}>Create sandbox account</h1>
      <p style={{ color: '#475569', fontSize: '0.94rem', marginBottom: 20 }}>
        Sandbox only — no real money is processed.
      </p>
      <form onSubmit={onSubmit} className="surface" style={{ padding: 26, display: 'flex', flexDirection: 'column', gap: 15 }}>
        <label style={{ fontSize: '0.9rem', fontWeight: 500 }}>
          Merchant / Stall Name
          <input
            required
            minLength={2}
            value={merchantName}
            onChange={(e) => setMerchantName(e.target.value)}
            style={{ width: '100%', padding: '10px 12px', marginTop: 6, borderRadius: 8, border: '1px solid #CBD5E1', background: '#fff' }}
          />
        </label>
        <label style={{ fontSize: '0.9rem', fontWeight: 500 }}>
          Email
          <input
            type="email"
            required
            value={email}
            onChange={(e) => setEmail(e.target.value)}
            style={{ width: '100%', padding: '10px 12px', marginTop: 6, borderRadius: 8, border: '1px solid #CBD5E1', background: '#fff' }}
          />
        </label>
        <label style={{ fontSize: '0.9rem', fontWeight: 500 }}>
          Password (min 8 chars)
          <PasswordInput value={password} onChange={setPassword} minLength={8} />
        </label>
        <label style={{ fontSize: '0.9rem', fontWeight: 500 }}>
          Confirm Password
          <PasswordInput value={confirm} onChange={setConfirm} minLength={8} />
        </label>
        {error && <div role="alert" style={{ color: 'var(--status-error)', fontSize: '0.88rem' }}>{error}</div>}
        <button type="submit" className="btn btn-primary" disabled={busy} style={{ borderRadius: 999, background: '#F04405', padding: '11px 18px' }}>
          {busy ? 'Creating...' : 'Create account'}
        </button>
        <div style={{ fontSize: '0.88rem', color: '#475569', textAlign: 'center' }}>
          Already registered? <Link to="/login" style={{ color: '#F04405', fontWeight: 600 }}>Sign in</Link>
        </div>
      </form>
    </AuthLayout>
  );
}
