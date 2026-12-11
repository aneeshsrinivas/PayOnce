const CONSENT_KEY = 'payonce_privacy_consent';

export type ConsentPrefs = {
  necessary: true;
  analytics: boolean;
};

export function getConsent(): ConsentPrefs {
  try {
    const raw = localStorage.getItem(CONSENT_KEY);
    if (!raw) return { necessary: true, analytics: false };
    const parsed = JSON.parse(raw);
    return { necessary: true, analytics: Boolean(parsed.analytics) };
  } catch {
    return { necessary: true, analytics: false };
  }
}

export function setConsent(analytics: boolean) {
  localStorage.setItem(CONSENT_KEY, JSON.stringify({ necessary: true, analytics }));
}

export function trackEvent(eventName: string, meta?: Record<string, string | number>) {
  const consent = getConsent();
  if (!consent.analytics) return;
  if (import.meta.env.DEV) {
    console.debug('[PayOnce Analytics]', eventName, meta || {});
  }
}
