import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render } from '@testing-library/react';
import type { ReactNode } from 'react';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { vi } from 'vitest';
import type { Schemas } from './lib/api';

export type Call = { method: string; path: string; query: URLSearchParams; body: unknown; headers: Headers };
type Reply = { status?: number; data?: unknown; code?: string; message?: string; fields?: Schemas['FieldError'][]; nextCursor?: string };

/** Answers the real client with the API's envelope. An unexpected call fails the test. */
export function mockApi(routes: Record<string, Reply | ((c: Call) => Reply)>) {
  const calls: Call[] = [];
  vi.stubGlobal('fetch', async (input: RequestInfo | URL, init?: RequestInit) => {
    const request = new Request(input, init);
    const text = await request.text();
    const url = new URL(request.url);
    const call = { method: request.method, path: url.pathname.replace('/api/v1', ''), query: url.searchParams, body: parse(text), headers: request.headers };
    calls.push(call);
    const route = routes[`${call.method} ${call.path}`];
    if (!route) throw new Error(`Unexpected call: ${call.method} ${call.path}`);
    const { status = 200, message = 'OK', ...rest } = typeof route === 'function' ? route(call) : route;
    return Response.json({ success: status < 400, message, timestamp: '2026-12-20T10:00:00Z', correlationId: 'test', ...(status < 400 ? { data: null } : {}), ...rest }, { status });
  });
  return calls;
}

const parse = (text: string): unknown => { try { return text ? JSON.parse(text) : undefined; } catch { return text; } };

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

const everything = ['restaurant.manage', 'branch.manage', 'member.view', 'member.invite', 'role.manage', 'menu.view', 'menu.manage', 'table.view', 'table.manage', 'order.view', 'order.create', 'order.advance', 'order.cancel', 'kitchen.advance', 'audit.view'];
export const manager: Schemas['Me'] = { ...owner, permissions: everything };
export const waiter: Schemas['Me'] = { ...owner, fullName: 'Ravi', permissions: ['menu.view', 'table.view', 'order.view', 'order.create', 'order.advance', 'bill.request'], branchIds: ['b1'], experience: { ...owner.experience, role: 'Waiter', homeScreen: 'WAITER' } };
export const chef: Schemas['Me'] = { ...owner, fullName: 'Meena', permissions: ['menu.view', 'order.view', 'kitchen.view', 'kitchen.advance'], branchIds: ['b1'], experience: { ...owner.experience, role: 'Chef', homeScreen: 'KITCHEN' } };
export const cashier: Schemas['Me'] = { ...owner, fullName: 'Kiran', permissions: ['menu.view', 'table.view', 'order.view', 'order.create', 'order.advance', 'bill.view', 'bill.request', 'bill.create', 'bill.close'], branchIds: ['b1'], experience: { ...owner.experience, role: 'Cashier', homeScreen: 'TILL' } };
export const boss: Schemas['Me'] = { ...owner, permissions: [...everything, 'kitchen.view', 'bill.view', 'bill.request', 'bill.create', 'bill.close', 'bill.discount', 'bill.cancel', 'report.basic',
  'inventory.view', 'inventory.adjust', 'purchase.manage', 'delivery.manage', 'delivery.perform'] };
export const rider: Schemas['Me'] = { ...owner, fullName: 'Arjun', permissions: ['order.view', 'delivery.perform'], branchIds: ['b1'], experience: { ...owner.experience, role: 'Delivery staff', homeScreen: 'DELIVERY' } };
/** The plan's answer for the features named, all included unless listed in `locked`. */
export const plan = (included: string[], locked: string[] = []) => ({ data: { plan: 'PRO', subscriptionStatus: 'ACTIVE',
  features: [...included.map((feature) => ({ feature, included: true })), ...locked.map((feature) => ({ feature, included: false, lowestPlan: 'PRO' }))] } });
export const branch: Schemas['Branch'] = { id: 'b1', name: 'Indiranagar', status: 'OPEN', timezone: 'Asia/Kolkata', stockConsumeOn: 'COMPLETED', taxRegistrationId: 'tax1', address: { line1: '12 MG Road', city: 'Bengaluru', stateCode: '29', pinCode: '560001' }, hours: [] };
export const dal: Schemas['PublicItem'] = { id: 'dal', name: 'Dal', diet: 'VEG', allergens: [], price: 18000, available: true, variants: [], addonGroups: [] };
export const tikka: Schemas['PublicItem'] = { id: 'tikka', name: 'Paneer Tikka', diet: 'VEG', allergens: [], price: 14000, available: true, variants: [{ id: 'half', name: 'Half', price: 14000 }, { id: 'full', name: 'Full', price: 24000 }],
  addonGroups: [{ id: 'g1', name: 'Bread', minChoices: 1, maxChoices: 1, addons: [{ id: 'naan', name: 'Naan', price: 4000, available: true }, { id: 'roti', name: 'Roti', price: 0, available: false }] }] };
export const publicMenu: Schemas['PublicMenu'] = { branchId: 'b1', restaurant: { id: 't1', slug: 'spice', name: 'Spice House', cuisines: [], status: 'ACTIVE' }, categories: [{ name: 'Mains', items: [dal, tikka, { ...dal, id: 'fish', name: 'Fish', diet: 'NON_VEG', available: false }] }] };
export const order: Schemas['Order'] = { id: 'o1', number: '261220-7', branchId: 'b1', fulfilment: 'DINE_IN', source: 'QR', tableLabel: 'T4', status: 'CREATED', paymentStatus: 'UNPAID', subtotal: 18000, discount: 0, tax: 900, delivery: 0, total: 18900, version: 0, allowedNext: ['CONFIRMED', 'CANCELLED'], createdAt: '2026-12-20T10:00:00Z',
  lines: [{ id: 'l1', name: 'Dal', quantity: 1, unitPrice: 18000, lineTotal: 18000, choices: [], prep: 'WAITING', instructions: 'Less spicy' }] };
export const bill: Schemas['Bill'] = { id: 'bl1', branchId: 'b1', label: 'Table T4', orderIds: ['o1'], subtotal: 40100, discount: 0, cgst: 1003, sgst: 1003, igst: 0, charges: 0, roundOff: -6, total: 42100, due: 42100, status: 'OPEN', version: 0, createdAt: '2026-12-20T10:30:00Z',
  lines: [{ orderItemId: 'l1', name: 'Dal', quantity: 2, amount: 36100, taxRate: 500 }, { orderItemId: 'l2', name: 'Naan', quantity: 1, amount: 4000, taxRate: 500 }] };
