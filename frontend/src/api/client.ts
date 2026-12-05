/** Fetch wrapper: bearer auth, one silent refresh on 401, RFC 9457 problems surfaced as ApiError. */

export class ApiError extends Error {
  status: number;
  code: string;
  body: Record<string, unknown>;
  constructor(status: number, code: string, detail: string, body: Record<string, unknown>) {
    super(detail);
    this.status = status;
    this.code = code;
    this.body = body;
  }
}

type Tokens = { accessToken: string; refreshToken: string };
const KEY = 'fincore.session';
let tokens: Tokens | null = readStored();
let onLogout: (() => void) | null = null;

function readStored(): Tokens | null {
  try {
    const s = sessionStorage.getItem(KEY);
    return s ? (JSON.parse(s) as Tokens) : null;
  } catch {
    return null;
  }
}

export function setTokens(t: Tokens | null) {
  tokens = t;
  try {
    if (t) sessionStorage.setItem(KEY, JSON.stringify(t));
    else sessionStorage.removeItem(KEY);
  } catch {
    /* storage unavailable: session lives in memory only */
  }
}

export const hasSession = () => tokens !== null;
export const onSessionEnd = (fn: () => void) => { onLogout = fn; };

/** Claims from the access token (display only; the server re-checks everything). */
export function claims(): { sub: string; roles: string[] } | null {
  if (!tokens) return null;
  try {
    const p = JSON.parse(atob(tokens.accessToken.split('.')[1].replace(/-/g, '+').replace(/_/g, '/')));
    return { sub: p.sub, roles: p.roles ?? [] };
  } catch {
    return null;
  }
}

let refreshing: Promise<boolean> | null = null;
async function refresh(): Promise<boolean> {
  if (!tokens) return false;
  refreshing ??= (async () => {
    const r = await fetch('/api/auth/refresh', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ refreshToken: tokens!.refreshToken }),
    });
    if (!r.ok) return false;
    setTokens(await r.json());
    return true;
  })().finally(() => { refreshing = null; });
  return refreshing;
}

export type Options = { method?: string; body?: unknown; idempotencyKey?: string; form?: FormData; signal?: AbortSignal };
export type Result<T> = { data: T; replayed: boolean };

export async function request<T>(path: string, opts: Options = {}, retried = false): Promise<Result<T>> {
  const headers: Record<string, string> = {};
  if (tokens) headers.Authorization = `Bearer ${tokens.accessToken}`;
  if (opts.idempotencyKey) headers['Idempotency-Key'] = opts.idempotencyKey;
  if (opts.body !== undefined) headers['Content-Type'] = 'application/json';
  const res = await fetch(path, {
    method: opts.method ?? (opts.body !== undefined || opts.form ? 'POST' : 'GET'),
    headers,
    body: opts.form ?? (opts.body !== undefined ? JSON.stringify(opts.body) : undefined),
    signal: opts.signal,
  });
  if (res.status === 401 && tokens && !retried && !path.startsWith('/api/auth/')) {
    if (await refresh()) return request<T>(path, opts, true);
    setTokens(null);
    onLogout?.();
  }
  const text = await res.text();
  const body = text ? safeJson(text) : null;
  if (!res.ok) {
    const b = (body ?? {}) as Record<string, unknown>;
    const type = typeof b.type === 'string' ? b.type : '';
    const detail = typeof b.detail === 'string' ? b.detail : `Request failed (${res.status})`;
    throw new ApiError(res.status, type.split('/').pop() || 'error', detail, b);
  }
  return { data: body as T, replayed: res.headers.get('Idempotent-Replayed') === 'true' };
}

function safeJson(t: string): unknown {
  try {
    return JSON.parse(t);
  } catch {
    return t;
  }
}

export const get = <T,>(path: string, signal?: AbortSignal) => request<T>(path, { signal }).then((r) => r.data);
export const post = <T,>(path: string, body?: unknown, idempotencyKey?: string) => request<T>(path, { method: 'POST', body: body ?? {}, idempotencyKey });
export const put = <T,>(path: string, body: unknown) => request<T>(path, { method: 'PUT', body }).then((r) => r.data);
export const del = (path: string) => request<unknown>(path, { method: 'DELETE' });

export const newKey = () => crypto.randomUUID();

/** Authenticated file download (CSV reports). */
export async function download(path: string, filename: string) {
  const res = await fetch(path, { headers: tokens ? { Authorization: `Bearer ${tokens.accessToken}` } : {} });
  if (!res.ok) {
    const b = safeJson(await res.text()) as Record<string, unknown>;
    throw new ApiError(res.status, 'download', typeof b?.detail === 'string' ? b.detail : 'Download failed', b ?? {});
  }
  const url = URL.createObjectURL(await res.blob());
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  a.click();
  URL.revokeObjectURL(url);
}
