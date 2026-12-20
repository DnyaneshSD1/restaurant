import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render } from '@testing-library/react';
import type { ReactNode } from 'react';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { vi } from 'vitest';
import type { Schemas } from './lib/api';

export type Call = { method: string; path: string; body: unknown; headers: Headers };
type Reply = { status?: number; data?: unknown; code?: string; message?: string; fields?: Schemas['FieldError'][]; nextCursor?: string };

/** Answers the real client with the API's envelope. An unexpected call fails the test. */
export function mockApi(routes: Record<string, Reply | ((c: Call) => Reply)>) {
  const calls: Call[] = [];
  vi.stubGlobal('fetch', async (input: RequestInfo | URL, init?: RequestInit) => {
    const request = new Request(input, init);
    const text = await request.text();
    const call = { method: request.method, path: new URL(request.url).pathname.replace('/api/v1', ''), body: text ? JSON.parse(text) : undefined, headers: request.headers };
    calls.push(call);
    const route = routes[`${call.method} ${call.path}`];
    if (!route) throw new Error(`Unexpected call: ${call.method} ${call.path}`);
    const { status = 200, message = 'OK', ...rest } = typeof route === 'function' ? route(call) : route;
    return Response.json({ success: status < 400, message, timestamp: '2026-12-20T10:00:00Z', correlationId: 'test', ...(status < 400 ? { data: null } : {}), ...rest }, { status });
  });
  return calls;
}

/** Renders a screen at `/`. Any other address shows its own path, so tests can see where people went. */
export function renderAt(element: ReactNode, path = '/') {
  const router = createMemoryRouter([{ path: path.split('?')[0], element }, { path: '*', Component: Elsewhere }], { initialEntries: [path] });
  function Elsewhere() { return <p>Went to {router.state.location.pathname}{router.state.location.search}</p>; }
  render(<QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}><RouterProvider router={router} /></QueryClientProvider>);
  return router;
}

export const owner: Schemas['Me'] = { id: 'u1', fullName: 'Asha Rao', phone: '+919876543210', email: 'asha@example.com', theme: 'SYSTEM', permissions: ['subscription.manage'], branchIds: [], mfaEnabled: false,
  experience: { kind: 'STAFF', tenantId: 't1', restaurantName: 'Spice House', role: 'Owner', homeScreen: 'PORTAL' } };
export const admin: Schemas['Me'] = { ...owner, fullName: 'Platform Admin', mfaEnabled: true, experience: { kind: 'PLATFORM', homeScreen: 'PLATFORM' } };
