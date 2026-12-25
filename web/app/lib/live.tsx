import { useQueryClient } from '@tanstack/react-query';
import { createContext, useContext, useEffect, useRef, useState, type ReactNode } from 'react';
import { api, unwrap } from './api';

/** What the server says changed. It never carries the order itself: screens ask the API again, with the usual checks. */
export type LiveMessage = { type: 'order' | 'bill' | 'notice'; event?: string; orderId?: string; billId?: string; branchId?: string; status?: string; title?: string; body?: string };
type Listener = (m: LiveMessage) => void;
type Live = { connected: boolean; listen: (l: Listener) => () => void };

const LiveContext = createContext<Live>({ connected: false, listen: () => () => {} });

/** Which cached lists each kind of message makes stale. */
const stale: Record<LiveMessage['type'], string[][]> = {
  order: [['orders'], ['kitchen'], ['tables'], ['bills'], ['dashboard']],
  bill: [['bills'], ['orders'], ['tables'], ['dashboard'], ['payments'], ['shifts']],
  notice: [['notifications']],
};

/** Waits longer after each failure, up to half a minute, so a server restart is not flooded. */
export const backoff = (failures: number) => Math.min(30_000, 1_000 * 2 ** Math.max(0, failures - 1));

/**
 * One connection for the whole screen. It asks for a one-time ticket, so the session cookie never goes into a URL.
 * The server closes it every ten minutes (4000) to check the session again; 4401 means signed out.
 * While it is down, screens fall back to asking every few seconds.
 */
const browserSocket = (url: string) => new WebSocket(url);

export function LiveProvider({ children, socket = browserSocket }: { children: ReactNode; socket?: (url: string) => WebSocket }) {
  const queries = useQueryClient();
  const [connected, setConnected] = useState(false);
  const listeners = useRef(new Set<Listener>());

  useEffect(() => {
    let stopped = false;
    let failures = 0;
    let current: WebSocket | null = null;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const again = (wait: number) => { if (!stopped) timer = setTimeout(() => void open(), wait); };

    async function open() {
      let url: string;
      try {
        const t = await unwrap(api.POST('/live/tickets'));
        url = `${window.location.protocol === 'https:' ? 'wss' : 'ws'}://${window.location.host}${t.url}?ticket=${encodeURIComponent(t.ticket)}`;
      } catch {
        failures += 1;
        again(backoff(failures));
        return;
      }
      if (stopped) return;
      const ws = socket(url);
      current = ws;
      ws.onopen = () => {
        failures = 0;
        setConnected(true);
        // Anything that happened while disconnected is fetched now.
        for (const key of [...stale.order, ...stale.notice]) void queries.invalidateQueries({ queryKey: key });
      };
      ws.onmessage = (e) => {
        let m: LiveMessage;
        try { m = JSON.parse(String(e.data)) as LiveMessage; } catch { return; }
        for (const key of stale[m.type] ?? []) void queries.invalidateQueries({ queryKey: key });
        for (const l of listeners.current) l(m);
      };
      ws.onclose = (e) => {
        setConnected(false);
        if (current !== ws || stopped) return;
        if (e.code === 4401) { void queries.invalidateQueries({ queryKey: ['me'] }); return; }
        if (e.code === 4000) { again(0); return; }
        failures += 1;
        again(backoff(failures));
      };
    }
    void open();
    return () => { stopped = true; clearTimeout(timer); current?.close(1000); current = null; };
  }, [queries, socket]);

  const listen = (l: Listener) => { listeners.current.add(l); return () => { listeners.current.delete(l); }; };
  return <LiveContext.Provider value={{ connected, listen }}>{children}</LiveContext.Provider>;
}

/** How often to ask the API: every few seconds while live updates are down, and once a minute as a safety net while they arrive. */
export function usePollWhenOffline(every = 10_000): number {
  return useContext(LiveContext).connected ? Math.max(every, 60_000) : every;
}

export function useLiveConnected() {
  return useContext(LiveContext).connected;
}

export function useLiveMessages(onMessage: Listener) {
  const { listen } = useContext(LiveContext);
  const latest = useRef(onMessage);
  latest.current = onMessage;
  useEffect(() => listen((m) => latest.current(m)), [listen]);
}
