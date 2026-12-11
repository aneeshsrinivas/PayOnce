import React, { useState } from 'react';
import { Link } from 'react-router-dom';
import { Menu, X } from 'lucide-react';
import { BrandLogo } from '../brand/BrandLogo';
import { getConsent, setConsent } from '../../lib/security/analytics';

export function PublicLayout({ children }: { children: React.ReactNode }) {
  const [mobileOpen, setMobileOpen] = useState(false);
  const [privacyOpen, setPrivacyOpen] = useState(false);
  const [analyticsEnabled, setAnalyticsEnabled] = useState(() => getConsent().analytics);

  function savePrivacy(allow: boolean) {
    setConsent(allow);
    setAnalyticsEnabled(allow);
    setPrivacyOpen(false);
  }

  return (
    <div style={{ minHeight: '100vh', display: 'flex', flexDirection: 'column' }}>
      <a href="#main-content" className="skip-link">Skip to content</a>

      <header style={{ background: 'var(--bg-surface)', borderBottom: '1px solid var(--border-subtle)', position: 'sticky', top: 0, zIndex: 50 }}>
        <div className="container" style={{ height: 64, display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 16 }}>
          <Link to="/" aria-label="PayOnce Home">
            <BrandLogo />
          </Link>

          <nav aria-label="Primary" style={{ display: 'flex', alignItems: 'center', gap: 20 }} className="desktop-nav">
            <Link to="/features">Features</Link>
            <Link to="/how-it-works">How It Works</Link>
            <Link to="/developers">Developers</Link>
            <Link to="/security">Security</Link>
            <Link to="/demo">Demo</Link>
            <Link to="/login" className="btn btn-secondary" style={{ padding: '7px 14px' }}>Sign in</Link>
            <Link to="/register" className="btn btn-primary" style={{ padding: '7px 14px' }}>Create sandbox account</Link>
          </nav>

          <button
            type="button"
            className="btn btn-secondary mobile-menu-btn"
            aria-label={mobileOpen ? 'Close navigation menu' : 'Open navigation menu'}
            aria-expanded={mobileOpen}
            onClick={() => setMobileOpen((v) => !v)}
            style={{ display: 'none', padding: 8 }}
          >
            {mobileOpen ? <X size={20} /> : <Menu size={20} />}
          </button>
        </div>

        {mobileOpen && (
          <nav aria-label="Mobile" style={{ padding: '12px 20px 20px', borderTop: '1px solid var(--border-subtle)', display: 'flex', flexDirection: 'column', gap: 12 }}>
            <Link to="/features" onClick={() => setMobileOpen(false)}>Features</Link>
            <Link to="/how-it-works" onClick={() => setMobileOpen(false)}>How It Works</Link>
            <Link to="/developers" onClick={() => setMobileOpen(false)}>Developers</Link>
            <Link to="/security" onClick={() => setMobileOpen(false)}>Security</Link>
            <Link to="/demo" onClick={() => setMobileOpen(false)}>Demo</Link>
            <Link to="/login" onClick={() => setMobileOpen(false)}>Sign in</Link>
            <Link to="/register" className="btn btn-primary" onClick={() => setMobileOpen(false)}>Create sandbox account</Link>
          </nav>
        )}
      </header>

      <main id="main-content" style={{ flex: 1 }}>
        {children}
      </main>

      <footer style={{ background: 'var(--bg-ink)', color: '#CBD5E1', padding: '40px 0', marginTop: 64 }}>
        <div className="container" style={{ display: 'flex', justifyContent: 'space-between', flexWrap: 'wrap', gap: 24 }}>
          <div style={{ maxWidth: 380 }}>
            <BrandLogo dark />
            <p style={{ fontSize: '0.88rem', color: '#94A3B8', marginTop: 12 }}>
              PayOnce is a sandbox payment reliability platform. No real money, real UPI credentials, or real banking integrations are processed.
            </p>
          </div>
          <div style={{ display: 'flex', gap: 32, flexWrap: 'wrap', fontSize: '0.9rem' }}>
            <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
              <strong style={{ color: '#fff' }}>Product</strong>
              <Link to="/features">Features</Link>
              <Link to="/how-it-works">How It Works</Link>
              <Link to="/demo">Sandbox Demo</Link>
            </div>
            <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
              <strong style={{ color: '#fff' }}>Developers</strong>
              <Link to="/developers">API Reference</Link>
              <Link to="/docs">Documentation</Link>
              <Link to="/security">Security</Link>
            </div>
            <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
              <strong style={{ color: '#fff' }}>Legal & Privacy</strong>
              <Link to="/contact">Contact</Link>
              <Link to="/privacy">Privacy</Link>
              <Link to="/terms">Terms</Link>
              <button
                type="button"
                onClick={() => setPrivacyOpen(true)}
                style={{ background: 'none', border: 'none', color: '#93C5FD', padding: 0, textAlign: 'left', cursor: 'pointer', fontSize: '0.9rem' }}
              >
                Privacy preferences
              </button>
            </div>
          </div>
        </div>
      </footer>

      {privacyOpen && (
        <div role="dialog" aria-modal="true" aria-labelledby="privacy-dialog-title" style={{ position: 'fixed', inset: 0, background: 'rgba(11,18,32,0.55)', display: 'flex', alignItems: 'center', justifyContent: 'center', zIndex: 200, padding: 16 }}>
          <div className="surface" style={{ maxWidth: 460, width: '100%', padding: 24 }}>
            <h2 id="privacy-dialog-title" style={{ fontSize: '1.2rem' }}>Privacy Preferences</h2>
            <p style={{ fontSize: '0.9rem', color: 'var(--text-secondary)', marginTop: 8 }}>
              Strictly necessary browser storage is used for scoped checkout recovery. Optional analytics is disabled by default.
            </p>
            <p style={{ fontSize: '0.85rem', color: 'var(--text-muted)' }}>
              Current optional analytics status: <strong>{analyticsEnabled ? 'Enabled' : 'Disabled'}</strong>
            </p>
            <div style={{ display: 'flex', gap: 10, justifyContent: 'flex-end', marginTop: 18 }}>
              <button type="button" className="btn btn-secondary" onClick={() => savePrivacy(false)}>Reject optional</button>
              <button type="button" className="btn btn-primary" onClick={() => savePrivacy(true)}>Accept optional</button>
            </div>
          </div>
        </div>
      )}

      <style>{`
        @media (max-width: 860px) {
          .desktop-nav { display: none !important; }
          .mobile-menu-btn { display: inline-flex !important; }
        }
      `}</style>
    </div>
  );
}
