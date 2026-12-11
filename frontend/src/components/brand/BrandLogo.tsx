export function BrandLogo({ dark = false, compact = false }: { dark?: boolean; compact?: boolean }) {
  const textColor = dark ? '#FFFFFF' : '#0B1220';
  return (
    <span style={{ display: 'inline-flex', alignItems: 'center', gap: 10 }}>
      <svg width="28" height="28" viewBox="0 0 64 64" fill="none" aria-hidden="true">
        <rect width="64" height="64" rx="14" fill="#0B1220" />
        <path
          d="M18 32C18 24.268 24.268 18 32 18C39.732 18 46 24.268 46 32C46 39.732 39.732 46 32 46"
          stroke="#245BFF"
          strokeWidth="4.5"
          strokeLinecap="round"
        />
        <path
          d="M25 32.5L30 37.5L40 26.5"
          stroke="#FFFFFF"
          strokeWidth="4"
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
