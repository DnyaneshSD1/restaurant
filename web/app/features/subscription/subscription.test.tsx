import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { afterEach, expect, test, vi } from 'vitest';
import type { Schemas } from '~/lib/api';
import { SubscriptionBanner } from '~/components/subscription-banner';
import { mockApi, owner, renderAt, waiter, type Call } from '~/test-utils';
import { SubscriptionPage } from './subscription';

const feature = (code: string, included: boolean) => ({ feature: code, included });
const plans: Schemas['Plan'][] = [
  { code: 'BASIC', name: 'Basic', monthlyPerBranch: 19900, annualPerBranch: 219900, features: [feature('orders.core', true), feature('inventory.stock', false)] },
  { code: 'PRO', name: 'Pro', monthlyPerBranch: 39900, annualPerBranch: 459900, features: [feature('orders.core', true), feature('inventory.stock', true)] },
  { code: 'ELITE', name: 'Elite', monthlyPerBranch: 59900, annualPerBranch: 679900, features: [feature('orders.core', true), feature('inventory.stock', true), feature('payments.online', true)] },
  { code: 'ELITE_PLUS', name: 'Elite Plus', monthlyPerBranch: 79900, annualPerBranch: 909900, features: [feature('orders.core', true), feature('ai.assistant', true)] },
];
const sub: Schemas['Subscription'] = { id: 's1', plan: 'PRO', planName: 'Pro', cycle: 'MONTHLY', status: 'ACTIVE', branchCount: 2, renewalTotal: 94164, periodStart: '2026-12-01T00:00:00Z',
  periodEnd: '2027-01-01T00:00:00Z', autoRenew: false, canPayOnline: true, openInvoices: [] };
const renewal: Schemas['PlatformInvoice'] = { id: 'i1', number: 'PL2627-7', kind: 'RENEWAL', description: 'Pro, a month from 1 January 2027, 2 branches', branchCount: 2, subtotal: 79800, credit: 0, discount: 0,
  tax: 14364, total: 94164, status: 'OPEN', issuedAt: '2026-12-25T00:00:00Z', dueAt: '2027-01-01T00:00:00Z', pdfUrl: '/api/v1/subscription/invoices/i1/invoice.pdf' };
const quote: Schemas['SubscriptionQuote'] = { when: 'NOW', plan: 'ELITE', cycle: 'MONTHLY', subtotal: 39933, credit: 26600, discount: 0, tax: 2400, chargeNow: 15733, nextRenewal: 141364,
  effectiveAt: '2026-12-11T00:00:00Z', explanation: 'Elite starts when you pay. You pay the difference for the 20 days left in this term.' };

afterEach(() => { delete window.Razorpay; });

/** Razorpay's Checkout window, answering as if the person paid or closed it. */
function fakeCheckout(outcome: 'paid' | 'closed') {
  const opened: Record<string, unknown>[] = [];
  window.Razorpay = class {
    constructor(private o: Record<string, unknown>) { opened.push(o); }
    on() {}
    open() {
      if (outcome === 'paid') (this.o.handler as (r: object) => void)({ razorpay_payment_id: 'pay_1', razorpay_order_id: this.o.order_id, razorpay_signature: 'sig' });
      else (this.o.modal as { ondismiss: () => void }).ondismiss();
    }
  } as unknown as typeof window.Razorpay;
  return opened;
}

const routes = (current: () => Schemas['Subscription'], extra: Record<string, unknown> = {}) => ({
  'GET /me': { data: owner }, 'GET /subscription': () => ({ data: current() }), 'GET /plans': { data: plans }, 'GET /subscription/invoices': { data: [renewal] }, 'GET /me/entitlements': { data: { plan: 'PRO', subscriptionStatus: 'ACTIVE', features: [] } }, ...extra,
});

test('the owner pays an open renewal in Razorpay Checkout and it is confirmed at once', async () => {
  let current = { ...sub, openInvoices: [renewal] };
  const opened = fakeCheckout('paid');
  const calls = mockApi(routes(() => current, {
    'POST /subscription/checkout': { data: { providerOrderId: 'order_9', publicKey: 'rzp_live_platform', amount: 94164, invoiceId: 'i1', name: 'Spice House', description: 'Invoice PL2627-7' } },
    'POST /subscription/checkout/verify': () => { current = sub; return { data: sub }; },
  }));
  renderAt(<SubscriptionPage />);
  expect(await screen.findByText(/This term ends on 1 January 2027/)).toBeTruthy();
  expect(screen.getByText(/The next term costs ₹941.64 with GST/)).toBeTruthy();
  const invoice = within(screen.getByRole('article', { name: 'Invoice PL2627-7' }));
  await userEvent.click(invoice.getByRole('button', { name: 'Pay invoice PL2627-7' }));
  await expect.poll(() => calls.find((c) => c.path === '/subscription/checkout/verify')?.body).toEqual({ providerOrderId: 'order_9', providerPaymentId: 'pay_1', signature: 'sig' });
  expect(opened[0]).toMatchObject({ key: 'rzp_live_platform', order_id: 'order_9', amount: 94164, currency: 'INR' });
  expect(calls.find((c) => c.path === '/subscription/checkout')?.body).toEqual({ invoiceId: 'i1' });
  await expect.poll(() => screen.queryByRole('article', { name: 'Invoice PL2627-7' })).toBeNull();
});

test('closing Checkout charges nothing and says so', async () => {
  fakeCheckout('closed');
  const calls = mockApi(routes(() => ({ ...sub, openInvoices: [renewal] }), { 'POST /subscription/checkout': { data: { providerOrderId: 'order_9', publicKey: 'k', amount: 94164 } } }));
  renderAt(<SubscriptionPage />);
  await userEvent.click(await screen.findByRole('button', { name: 'Pay invoice PL2627-7' }));
  expect(await screen.findByText('The payment window was closed. Nothing was charged.')).toBeTruthy();
  expect(calls.some((c) => c.path === '/subscription/checkout/verify')).toBe(false);
});

test('without online payment the invoice waits for a bank transfer', async () => {
  mockApi(routes(() => ({ ...sub, canPayOnline: false, openInvoices: [renewal] })));
  renderAt(<SubscriptionPage />);
  expect(await screen.findByText(/Pay by bank transfer and send the reference to support/)).toBeTruthy();
  expect(screen.queryByRole('button', { name: 'Pay invoice PL2627-7' })).toBeNull();
});

test('an upgrade shows the credit and GST, takes an offer code, and goes to Checkout', async () => {
  let current = sub;
  fakeCheckout('paid');
  const upgrade = { ...renewal, id: 'u1', number: 'PL2627-8', kind: 'UPGRADE' as const, total: 15733 };
  const calls = mockApi(routes(() => current, {
    'POST /subscription/quote': (c: Call) => ({ data: (c.body as { promotionCode?: string }).promotionCode ? { ...quote, discount: 1333, tax: 2160, chargeNow: 14160 } : quote }),
    'POST /subscription/change': () => { current = { ...sub, openInvoices: [upgrade] }; return { data: current }; },
    'POST /subscription/checkout': { data: { providerOrderId: 'order_u', publicKey: 'k', amount: 15733 } },
    'POST /subscription/checkout/verify': () => { current = { ...sub, plan: 'ELITE', planName: 'Elite' }; return { data: current }; },
  }));
  renderAt(<SubscriptionPage />);
  await userEvent.click(await screen.findByRole('button', { name: 'Choose Elite monthly' }));
  const dialog = within(screen.getByRole('dialog'));
  expect(await dialog.findByText(quote.explanation)).toBeTruthy();
  expect(dialog.getByText('−₹266.00')).toBeTruthy();
  expect(dialog.getByText('₹157.33')).toBeTruthy();
  await userEvent.type(dialog.getByLabelText('Offer code'), 'diwali10');
  await userEvent.click(dialog.getByRole('button', { name: 'Apply' }));
  expect(await dialog.findByText('₹141.60')).toBeTruthy();
  await userEvent.click(dialog.getByRole('button', { name: 'Upgrade and pay ₹141.60' }));
  await expect.poll(() => calls.some((c) => c.path === '/subscription/checkout/verify')).toBe(true);
  expect(calls.find((c) => c.path === '/subscription/change')?.body).toEqual({ plan: 'ELITE', cycle: 'MONTHLY', promotionCode: 'DIWALI10' });
  expect(calls.find((c) => c.path === '/subscription/checkout')?.body).toEqual({ invoiceId: 'u1' });
  await expect.poll(() => screen.queryByRole('dialog')).toBeNull();
});

test('a downgrade waits for the renewal and the plan table compares features', async () => {
  const calls = mockApi(routes(() => sub, {
    'POST /subscription/quote': { data: { ...quote, when: 'AT_RENEWAL', plan: 'BASIC', subtotal: 0, credit: 0, tax: 0, chargeNow: 0, nextRenewal: 46964, explanation: 'Basic starts at the renewal on 1 January 2027. Nothing changes until then, and nothing is deleted.' } },
    'POST /subscription/change': { data: { ...sub, nextPlan: 'BASIC' } },
  }));
  renderAt(<SubscriptionPage />);
  await userEvent.click(await screen.findByRole('button', { name: 'Yearly' }));
  expect(screen.getByText('Saves ₹389.00 against paying monthly')).toBeTruthy(); // Elite: 599 × 12 − 6,799
  await userEvent.click(screen.getByRole('button', { name: 'Monthly' }));
  await userEvent.click(screen.getByRole('button', { name: 'Choose Basic monthly' }));
  const dialog = within(screen.getByRole('dialog'));
  await userEvent.click(await dialog.findByRole('button', { name: 'Change at the renewal' }));
  await expect.poll(() => calls.some((c) => c.path === '/subscription/change')).toBe(true);
  await userEvent.click(screen.getByText('Compare what each plan includes'));
  const table = within(screen.getByRole('table'));
  expect(table.getByRole('rowheader', { name: 'Ingredients, stock, recipes and adjustments' })).toBeTruthy();
});

function inPortal(element: React.ReactNode) {
  const router = createMemoryRouter([{ path: '/', element }, { path: '*', element: <p>Elsewhere</p> }]);
  render(<QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}><RouterProvider router={router} /></QueryClientProvider>);
}

test('everyone sees when the subscription has ended; the owner gets the way to pay', async () => {
  mockApi({ 'GET /me': { data: owner }, 'GET /me/entitlements': { data: { plan: 'PRO', subscriptionStatus: 'EXPIRED', features: [] } } });
  inPortal(<SubscriptionBanner />);
  expect(await screen.findByText(/The subscription has ended/)).toBeTruthy();
  expect(await screen.findByRole('link', { name: 'Pay the open invoice' })).toBeTruthy();
  vi.unstubAllGlobals();
});

test('staff are told who can renew, and nothing shows while all is well', async () => {
  mockApi({ 'GET /me': { data: waiter }, 'GET /me/entitlements': { data: { plan: 'PRO', subscriptionStatus: 'GRACE', features: [] } } });
  inPortal(<SubscriptionBanner />);
  expect(await screen.findByText('The owner can renew it under Subscription.')).toBeTruthy();
  expect(screen.queryByRole('link', { name: 'Pay the open invoice' })).toBeNull();
});
