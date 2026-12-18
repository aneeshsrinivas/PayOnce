// Host Vite development defaults to the local Spring Boot port. Containerized production
// builds use an empty base so the browser talks to Nginx on the same origin.
const configuredApiBase = import.meta.env.VITE_API_BASE_URL;
const API_BASE =
  configuredApiBase !== undefined && configuredApiBase !== ''
    ? configuredApiBase
    : import.meta.env.DEV
      ? 'http://localhost:8080'
      : '';

export class ApiError extends Error {
  constructor(
    public readonly status: number,
    message: string,
    public readonly retryAfterSeconds?: number,
    public readonly code?: string
  ) {
    super(message);
  }
}

let inMemoryAccessToken: string | null = null;
let inMemoryRefreshToken: string | null = null;
let refreshPromise: Promise<string | null> | null = null;

export function setAuthTokens(accessToken: string | null, refreshToken: string | null) {
  inMemoryAccessToken = accessToken;
  inMemoryRefreshToken = refreshToken;
}

export function getAccessToken() {
  return inMemoryAccessToken;
}

export function getRefreshToken() {
  return inMemoryRefreshToken;
}

async function singleFlightRefresh(): Promise<string | null> {
  if (!inMemoryRefreshToken) return null;
  if (!refreshPromise) {
    refreshPromise = (async () => {
      try {
        const res = await fetch(`${API_BASE}/v1/auth/refresh`, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ refreshToken: inMemoryRefreshToken }),
        });
        if (!res.ok) {
          setAuthTokens(null, null);
          return null;
        }
        const data = await res.json();
        setAuthTokens(data.accessToken, data.refreshToken);
        return data.accessToken as string;
      } catch {
        setAuthTokens(null, null);
        return null;
      } finally {
        refreshPromise = null;
      }
    })();
  }
  return refreshPromise;
}

export async function apiRequest<T>(
  path: string,
  options: RequestInit & { auth?: boolean; checkoutToken?: string | null; timeoutMs?: number } = {}
): Promise<T> {
  const { auth = false, checkoutToken, timeoutMs = 10000, ...init } = options;
  const controller = new AbortController();
  const timer = window.setTimeout(() => controller.abort(), timeoutMs);

  const buildHeaders = (token: string | null) => {
    const h = new Headers(init.headers || {});
    if (!h.has('Content-Type') && init.body) {
      h.set('Content-Type', 'application/json');
    }
    if (auth && token) {
      h.set('Authorization', `Bearer ${token}`);
    }
    if (checkoutToken) {
      h.set('X-Checkout-Token', checkoutToken);
    }
    return h;
  };

  try {
    let res = await fetch(`${API_BASE}${path}`, {
      ...init,
      headers: buildHeaders(inMemoryAccessToken),
      signal: controller.signal,
    });

    if (auth && res.status === 401 && inMemoryRefreshToken) {
      const newToken = await singleFlightRefresh();
      if (newToken) {
        res = await fetch(`${API_BASE}${path}`, {
          ...init,
          headers: buildHeaders(newToken),
          signal: controller.signal,
        });
      }
    }

    const text = await res.text();
    let data: any = {};
    try {
      data = text ? JSON.parse(text) : {};
    } catch {
      data = { message: text };
    }

    if (!res.ok) {
      const retryHeader = res.headers.get('Retry-After');
      const retrySec = retryHeader ? Number(retryHeader) : data.retryAfterSeconds;
      throw new ApiError(
        res.status,
        data.message || data.error || `Request failed (${res.status})`,
        Number.isFinite(retrySec) ? retrySec : undefined,
        data.error
      );
    }

    return data as T;
  } finally {
    window.clearTimeout(timer);
  }
}

export function formatPaise(paise: number): string {
  return new Intl.NumberFormat('en-IN', {
    style: 'currency',
    currency: 'INR',
    minimumFractionDigits: 2,
  }).format(paise / 100);
}
