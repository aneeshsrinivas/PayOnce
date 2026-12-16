import React, { createContext, useContext, useState } from 'react';
import { apiRequest, getRefreshToken, setAuthTokens } from '../../lib/api/client';

export type AuthUser = {
  userId: string;
  email: string;
  role: 'MERCHANT' | 'ADMIN';
  merchantId: string;
  merchantName?: string;
};

type AuthState = {
  user: AuthUser | null;
  login: (email: string, password: string) => Promise<void>;
  register: (email: string, password: string, merchantName: string) => Promise<void>;
  logout: () => Promise<void>;
};

const AuthCtx = createContext<AuthState | null>(null);

export function AuthProvider({ children }: { children: React.ReactNode }) {
  const [user, setUser] = useState<AuthUser | null>(null);
  const [refreshToken, setRefreshToken] = useState<string | null>(null);

  async function login(email: string, password: string) {
    const res = await apiRequest<any>('/v1/auth/login', {
      method: 'POST',
      body: JSON.stringify({ email, password }),
    });
    setAuthTokens(res.accessToken, res.refreshToken);
    setRefreshToken(res.refreshToken);
    setUser({
      userId: res.userId,
      email: res.email,
      role: res.role,
      merchantId: res.merchantId,
    });
  }

  async function register(email: string, password: string, merchantName: string) {
    const res = await apiRequest<any>('/v1/auth/register', {
      method: 'POST',
      body: JSON.stringify({ email, password, merchantName }),
    });
    setAuthTokens(res.accessToken, res.refreshToken);
    setRefreshToken(res.refreshToken);
    setUser({
      userId: res.userId,
      email: res.email,
      role: res.role,
      merchantId: res.merchantId,
      merchantName,
    });
  }

  async function logout() {
    try {
      await apiRequest('/v1/auth/logout', {
        method: 'POST',
        body: JSON.stringify({ refreshToken: getRefreshToken() }),
      });
    } finally {
      setAuthTokens(null, null);
      setRefreshToken(null);
      setUser(null);
    }
  }

  return (
    <AuthCtx.Provider value={{ user, login, register, logout }}>
      {children}
    </AuthCtx.Provider>
  );
}

export function useAuth() {
  const ctx = useContext(AuthCtx);
  if (!ctx) throw new Error('useAuth must be used inside AuthProvider');
  return ctx;
}
