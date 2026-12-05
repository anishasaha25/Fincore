import { useCallback, useEffect, useRef, useState } from 'react';
import { get } from '../api/client';

/** Loads a GET endpoint; `reload()` refetches. `path = null` skips. Optional polling interval. */
export function useApi<T>(path: string | null, pollMs?: number) {
  const [data, setData] = useState<T | null>(null);
  const [error, setError] = useState<Error | null>(null);
  const [loading, setLoading] = useState(path !== null);
  const [tick, setTick] = useState(0);
  const first = useRef(true);

  useEffect(() => {
    if (path === null) return;
    const ctl = new AbortController();
    if (first.current) setLoading(true);
    get<T>(path, ctl.signal)
      .then((d) => { setData(d); setError(null); })
      .catch((e: Error) => { if (e.name !== 'AbortError') setError(e); })
      .finally(() => { if (!ctl.signal.aborted) { setLoading(false); first.current = false; } });
    return () => ctl.abort();
  }, [path, tick]);

  useEffect(() => {
    if (!pollMs || path === null) return;
    const id = window.setInterval(() => setTick((t) => t + 1), pollMs);
    return () => window.clearInterval(id);
  }, [pollMs, path]);

  useEffect(() => { first.current = true; }, [path]);

  const reload = useCallback(() => setTick((t) => t + 1), []);
  return { data, error, loading, reload, setData };
}
