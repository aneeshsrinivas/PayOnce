import React, { useState } from 'react';
import { Link } from 'react-router-dom';
import { Menu, X } from 'lucide-react';
import '../../pages/editorial.css';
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
    <div className="editorial ed-public">
      <a href="#main-content" className="skip-link">Skip to content</a>

      <header className="ed-nav"><Link className="ed-brand" to="/"><i/>PayOnce</Link><nav aria-label="Primary"><Link to="/how-it-works">How it works</Link><Link to="/demo">Live sandbox</Link><Link to="/features">Architecture</Link></nav><Link className="ed-light-button" to="/dashboard">Merchant portal ↗</Link><button className="ed-menu" type="button" aria-expanded={mobileOpen} aria-label="Toggle navigation" onClick={()=>setMobileOpen(v=>!v)}>{mobileOpen?<X size={20}/>:<Menu size={20}/>}</button>{mobileOpen&&<nav className="ed-mobile-links" aria-label="Mobile"><Link to="/how-it-works" onClick={()=>setMobileOpen(false)}>How it works</Link><Link to="/demo" onClick={()=>setMobileOpen(false)}>Live sandbox</Link><Link to="/features" onClick={()=>setMobileOpen(false)}>Architecture</Link></nav>}</header>

      <main id="main-content" style={{ flex: 1 }}>
        {children}
      </main>

      <footer className="ed-footer"><div><Link className="ed-brand" to="/"><i/>PayOnce</Link><p>Engineering portfolio project. No real money.</p></div><div><b>Project</b><Link to="/security">Security</Link><a href="https://github.com/aneeshsrinivas/PayOnce">Source code ↗</a></div><div><b>Information</b><Link to="/privacy">Privacy</Link><Link to="/terms">Sandbox terms</Link><button type="button" className="ed-privacy" onClick={()=>setPrivacyOpen(true)}>Privacy preferences</button></div></footer>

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
