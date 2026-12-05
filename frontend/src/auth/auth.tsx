import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';
import { get, hasSession, onSessionEnd, request, setTokens } from '../api/client';
import type { Me } from '../api/types';

type Auth = {
  me: Me | null;
  ready: boolean;
  login: (email: string, password: string) => Promise<Me>;
  logout: () => void;
};

const Ctx = createContext<Auth | null>(null);

export function AuthProvider({ children }: { children: ReactNode }) {
  const [me, setMe] = useState<Me | null>(null);
  const [ready, setReady] = useState(!hasSession());

  const logout = useCallback(() => {
    setTokens(null);
    setMe(null);
  }, []);

  useEffect(() => {
    onSessionEnd(() => setMe(null));
    if (!hasSession()) return;
    get<Me>('/api/me').then(setMe).catch(() => setTokens(null)).finally(() => setReady(true));
  }, []);

  const login = useCallback(async (email: string, password: string) => {
    const r = await request<{ accessToken: string; refreshToken: string }>('/api/auth/login', { method: 'POST', body: { email, password } });
    setTokens(r.data);
    const m = await get<Me>('/api/me');
    setMe(m);
    return m;
  }, []);

  const value = useMemo(() => ({ me, ready, login, logout }), [me, ready, login, logout]);
  return <Ctx.Provider value={value}>{children}</Ctx.Provider>;
}

export function useAuth() {
  const a = useContext(Ctx);
  if (!a) throw new Error('useAuth outside AuthProvider');
  return a;
}

export const isStaff = (m: Me | null) => m?.role === 'ADMIN' || m?.role === 'AUDITOR';
