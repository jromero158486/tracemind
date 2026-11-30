import { useCallback, useEffect, useRef, useState } from 'react';

export interface Polled<T> {
  data: T | undefined;
  error: Error | undefined;
  loading: boolean;
  lastSuccessAt: number | undefined;
  refresh: () => void;
}

/**
 * Fetches when `key` changes and every `intervalMs` (null = no polling). Data is cleared when the key changes,
 * so a panel never shows results for a different selection; on a failed refresh the previous data is kept and
 * `error` is set, which the panels report as stale.
 */
export function usePolled<T>(
  key: string,
  fetcher: (signal: AbortSignal) => Promise<T>,
  intervalMs: number | null,
  enabled = true,
): Polled<T> {
  const [state, setState] = useState<{ key: string; data?: T; error?: Error; loading: boolean; at?: number }>({
    key,
    loading: enabled,
  });
  const fetcherRef = useRef(fetcher);
  const controllerRef = useRef<AbortController | null>(null);

  useEffect(() => {
    fetcherRef.current = fetcher;
  }, [fetcher]);

  // Starts a request without touching state synchronously; the loading flag for a new key is derived below.
  const start = useCallback(() => {
    controllerRef.current?.abort();
    const controller = new AbortController();
    controllerRef.current = controller;
    fetcherRef
      .current(controller.signal)
      .then((data) => {
        if (!controller.signal.aborted) setState({ key, data, loading: false, at: Date.now() });
      })
      .catch((error: unknown) => {
        if (controller.signal.aborted) return;
        const err = error instanceof Error ? error : new Error(String(error));
        setState((s) => (s.key === key ? { ...s, error: err, loading: false } : { key, error: err, loading: false }));
      });
  }, [key]);

  const refresh = useCallback(() => {
    setState((s) => (s.key === key ? { ...s, loading: true } : { key, loading: true }));
    start();
  }, [key, start]);

  useEffect(() => {
    if (!enabled) return undefined;
    start();
    if (intervalMs === null) return () => controllerRef.current?.abort();
    const timer = window.setInterval(refresh, intervalMs);
    return () => {
      window.clearInterval(timer);
      controllerRef.current?.abort();
    };
  }, [start, refresh, intervalMs, enabled]);

  const current = state.key === key;
  return {
    data: current ? state.data : undefined,
    error: current ? state.error : undefined,
    loading: current ? state.loading : enabled,
    lastSuccessAt: current ? state.at : undefined,
    refresh,
  };
}
