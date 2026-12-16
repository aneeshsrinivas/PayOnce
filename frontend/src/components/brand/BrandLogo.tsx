export function BrandLogo({ dark = false, compact = false }: { dark?: boolean; compact?: boolean }) {
  const textColor = dark ? '#FFFFFF' : '#10110D';
  return (
    <span style={{ display: 'inline-flex', alignItems: 'center', gap: 10 }}>
      <svg width="28" height="28" viewBox="0 0 64 64" fill="none" aria-hidden="true">
        <rect width="64" height="64" rx="14" fill="#191923" />
        <circle cx="32" cy="32" r="14" stroke="#F04405" strokeWidth="5" />
        <path
          d="M25.5 32.5L30 37L40 27"
          stroke="#FFFFFF"
          strokeWidth="4.5"
          strokeLinecap="round"
          strokeLinejoin="round"
        />
      </svg>
      {!compact && (
        <span style={{ fontFamily: 'var(--font-display)', fontWeight: 700, fontSize: '1.15rem', color: textColor }}>
          PayOnce
        </span>
      )}
    </span>
  );
}
