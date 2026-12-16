export function BrandLogo({ dark = false, compact = false }: { dark?: boolean; compact?: boolean }) {
  const textColor = dark ? '#FFFFFF' : '#10110D';
  return (
    <span style={{ display: 'inline-flex', alignItems: 'center', gap: 10 }}>
      <svg width="28" height="28" viewBox="0 0 28 28" fill="none" aria-hidden="true">
        <rect width="28" height="28" rx="7" fill="#F04405" />
        <path
          d="M8.5 19.5L19.5 8.5M19.5 8.5H11M19.5 8.5V17"
          stroke="#FFFFFF"
          strokeWidth="2.5"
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
