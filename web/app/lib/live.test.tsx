import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, render, screen } from '@testing-library/react';
import { afterEach, expect, test, vi } from 'vitest';
import { mockApi } from '~/test-utils';
import { backoff, LiveProvider, useLiveConnected, useLiveMessages } from './live';

class FakeSocket {
  static all: FakeSocket[] = [];
  onopen?: () => void; onmessage?: (e: { data: string }) => void; onclose?: (e: { code: number }) => void;
  closed = false;
  constructor(readonly url: string) { FakeSocket.all.push(this); }
  close() { this.closed = true; }
}
afterEach(() => { FakeSocket.all = []; vi.useRealTimers(); });

function Probe({ seen }: { seen: string[] }) {
  useLiveMessages((m) => seen.push(`${m.type}:${m.event ?? ''}`));
  return <p>{useLiveConnected() ? 'connected' : 'offline'}</p>;
}
const setUp = (stableSocket = true) => {
  let tickets = 0;
  mockApi({ 'POST /live/tickets': () => ({ data: { ticket: `t${++tickets}`, expiresIn: 30, url: '/api/v1/live' } }) });
  const queries = new QueryClient();
  const stale = vi.spyOn(queries, 'invalidateQueries');
  const seen: string[] = [];
  const socket = (url: string) => new FakeSocket(url) as unknown as WebSocket;
  render(<QueryClientProvider client={queries}>{stableSocket ? <LiveProvider socket={socket}><Probe seen={seen} /></LiveProvider> : <LiveProvider><Probe seen={seen} /></LiveProvider>}</QueryClientProvider>);
  return { stale, seen };
};

test('waits longer after each failure, but never more than half a minute', () => {
  expect([1, 2, 3, 6, 20].map(backoff)).toEqual([1000, 2000, 4000, 30000, 30000]);
});

test('connects with a one-time ticket and marks the right lists stale for each message', async () => {
  const { stale, seen } = setUp();
  await vi.waitFor(() => expect(FakeSocket.all).toHaveLength(1));
  expect(FakeSocket.all[0]!.url).toBe('ws://localhost:3000/api/v1/live?ticket=t1');
  act(() => FakeSocket.all[0]!.onopen!());
  expect(screen.getByText('connected')).toBeTruthy();
  stale.mockClear();
  act(() => FakeSocket.all[0]!.onmessage!({ data: JSON.stringify({ type: 'bill', event: 'BillSettled', billId: 'b' }) }));
  expect(stale.mock.calls.map(([f]) => f?.queryKey)).toEqual([['bills'], ['orders'], ['tables'], ['dashboard'], ['payments'], ['shifts']]);
  act(() => FakeSocket.all[0]!.onmessage!({ data: 'not json' }));
  expect(seen).toEqual(['bill:BillSettled']);
});

test('reconnects at once when the server asks it to renew, and stops when signed out', async () => {
  const { stale } = setUp();
  await vi.waitFor(() => expect(FakeSocket.all).toHaveLength(1));
  act(() => { FakeSocket.all[0]!.onopen!(); FakeSocket.all[0]!.onclose!({ code: 4000 }); });
  expect(screen.getByText('offline')).toBeTruthy();
  await vi.waitFor(() => expect(FakeSocket.all).toHaveLength(2));
  expect(FakeSocket.all[1]!.url).toContain('ticket=t2');
  stale.mockClear();
  act(() => FakeSocket.all[1]!.onclose!({ code: 4401 }));
  expect(stale).toHaveBeenCalledWith({ queryKey: ['me'] });
  await new Promise((r) => setTimeout(r, 1200));
  expect(FakeSocket.all).toHaveLength(2);
});

test('opening the connection does not start another one', async () => {
  const opened: string[] = [];
  vi.stubGlobal('WebSocket', class extends FakeSocket { constructor(url: string) { super(url); opened.push(url); } });
  setUp(false);
  await vi.waitFor(() => expect(opened).toHaveLength(1));
  act(() => FakeSocket.all[0]!.onopen!());
  expect(screen.getByText('connected')).toBeTruthy();
  await new Promise((r) => setTimeout(r, 300));
  expect(opened).toHaveLength(1);
  expect(FakeSocket.all[0]!.closed).toBe(false);
});
