import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, expect, test, vi } from 'vitest';
import type { Schemas } from '~/lib/api';
import { mockApi, renderAt } from '~/test-utils';
import { Tracking } from './tracking';

const t: Schemas['Tracking'] = { id: 'o1', number: '261225-4', status: 'CONFIRMED', fulfilment: 'TAKEAWAY', restaurantName: 'Spice House', slug: 'spice', branchName: 'Indiranagar',
  createdAt: '2026-12-25T06:00:00Z', steps: [{ status: 'CREATED', at: '2026-12-25T06:00:00Z' }, { status: 'CONFIRMED', at: '2026-12-25T06:02:00Z' }],
  lines: [{ name: 'Thali', quantity: 1, total: 10500 }], total: 10500, paid: 0, due: 10500, canPayOnline: true, canCancel: false, canReview: false, version: 1 };
afterEach(() => vi.unstubAllGlobals());

test('the customer sees where the order is and pays online on Razorpay’s page', async () => {
  const assign = vi.fn();
  vi.stubGlobal('location', { ...window.location, assign });
  const calls = mockApi({ 'GET /orders/o1/tracking': { data: t }, 'POST /orders/o1/checkout': { data: { paymentId: 'p1', url: 'https://rzp.io/i/abc', amount: 10500, expiresAt: '2026-12-25T06:30:00Z' } } });
  renderAt(<Tracking id="o1" />);
  expect(await screen.findByRole('heading', { name: 'Order 261225-4' })).toBeTruthy();
  expect(screen.getByRole('status').textContent).toContain('The restaurant has your order');
  expect(screen.getByRole('link', { name: 'Spice House' }).getAttribute('href')).toBe('/restaurant/spice');
  await userEvent.click(screen.getByRole('button', { name: 'Pay ₹105.00 online' }));
  await expect.poll(() => assign.mock.calls[0]?.[0]).toBe('https://rzp.io/i/abc');
  const key = calls.find((c) => c.path === '/orders/o1/checkout')?.headers.get('Idempotency-Key');
  expect(key?.length).toBeGreaterThanOrEqual(16);
});

test('coming back from Razorpay waits for Razorpay’s own confirmation', async () => {
  let paid = false;
  mockApi({ 'GET /orders/o1/tracking': () => ({ data: paid ? { ...t, paid: 10500, due: 0, canPayOnline: false, receiptUrl: '/api/v1/bills/b1/receipt.pdf' } : { ...t, due: 0, canPayOnline: false } }) });
  renderAt(<Tracking id="o1" />, '/?paid=1');
  expect(await screen.findByText(/Checking your payment with Razorpay/)).toBeTruthy();
  expect(screen.queryByRole('button', { name: /online/ })).toBeNull();
  paid = true;
  expect(await screen.findByText('Download the receipt (PDF)', {}, { timeout: 6_000 })).toBeTruthy();
});

test('a finished order can be reviewed once; a new one can be cancelled', async () => {
  let reviewed = false;
  const calls = mockApi({
    'GET /orders/o1/tracking': () => ({ data: reviewed ? { ...t, status: 'COMPLETED', paid: 10500, due: 0, canPayOnline: false, review: { id: 'r1', rating: 4, body: 'Good thali', createdAt: '2026-12-25T07:00:00Z' } }
      : { ...t, status: 'COMPLETED', paid: 10500, due: 0, canPayOnline: false, canReview: true } }),
    'POST /orders/o1/review': () => { reviewed = true; return { status: 201, data: { id: 'r1', rating: 4, createdAt: '2026-12-25T07:00:00Z' } }; },
  });
  renderAt(<Tracking id="o1" />);
  const post = await screen.findByRole('button', { name: 'Post review' });
  expect((post as HTMLButtonElement).disabled).toBe(true);
  await userEvent.click(screen.getByRole('radio', { name: '4 stars' }));
  await userEvent.type(screen.getByLabelText(/Tell others/), 'Good thali');
  await userEvent.click(post);
  expect(await screen.findByRole('region', { name: 'Your review' })).toBeTruthy();
  expect(calls.find((c) => c.path === '/orders/o1/review')?.body).toEqual({ rating: 4, body: 'Good thali' });

  let cancelled = false;
  const more = mockApi({ 'GET /orders/o2/tracking': () => ({ data: { ...t, id: 'o2', status: cancelled ? 'CANCELLED' : 'CREATED', canCancel: !cancelled, canPayOnline: false, statusReason: cancelled ? 'Cancelled by the customer' : undefined } }),
    'POST /orders/o2/transitions': () => { cancelled = true; return { data: {} }; } });
  renderAt(<Tracking id="o2" />);
  await userEvent.click(await screen.findByRole('button', { name: 'Cancel this order' }));
  expect(await screen.findByText('Cancelled by the customer')).toBeTruthy();
  expect(more.find((c) => c.path === '/orders/o2/transitions')?.body).toEqual({ to: 'CANCELLED', version: 1 });
});

test('a refusal to pay online is shown', async () => {
  mockApi({ 'GET /orders/o1/tracking': { data: t }, 'POST /orders/o1/checkout': { status: 409, code: 'CONFLICT', message: 'This restaurant does not take online payment yet. Pay when you collect.' } });
  renderAt(<Tracking id="o1" />);
  await userEvent.click(await screen.findByRole('button', { name: 'Pay ₹105.00 online' }));
  expect((await screen.findByRole('alert')).textContent).toContain('does not take online payment yet');
});
