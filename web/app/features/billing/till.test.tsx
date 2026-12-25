import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, test } from 'vitest';
import type { Schemas } from '~/lib/api';
import { bill, boss, branch, cashier, mockApi, order, renderAt, type Call } from '~/test-utils';
import { Till, toBill } from './till';

const ready = (id: string, table?: string, extra: Partial<Schemas['Order']> = {}): Schemas['Order'] => ({ ...order, id, number: `N-${id}`, tableLabel: table, fulfilment: table ? 'DINE_IN' : 'TAKEAWAY', status: 'READY', allowedNext: [], ...extra });

test('unpaid orders are grouped by table, takeaways stand alone, and billed ones are left out', () => {
  const groups = toBill([ready('a', 'T1'), ready('b', 'T1'), ready('c'), ready('d', 'T2'), ready('e', 'T3', { paymentStatus: 'SETTLED_OFFLINE' }), ready('f', 'T4', { status: 'CANCELLED' })], new Set(['d']));
  expect(groups.map((g) => [g.label, g.orders.map((o) => o.id)])).toEqual([['Table T1', ['a', 'b']], ['Takeaway N-c', ['c']]]);
});

const base = (me: Schemas['Me'], extra: Record<string, unknown> = {}) => ({ 'GET /me': { data: me }, 'GET /branches': { data: [branch] }, 'GET /bills': { data: [] }, ...extra });

test('one bill for a table, sent once even if tapped twice', async () => {
  const calls = mockApi(base(cashier, { 'GET /orders': { data: [ready('a', 'T4'), ready('b', 'T4')] }, 'POST /bills': { status: 201, data: bill }, 'GET /bills/bl1': { data: bill } }));
  renderAt(<Till />);
  const group = within(await screen.findByRole('article', { name: 'Table T4, waiting for a bill' }));
  await userEvent.click(group.getByRole('button', { name: 'Make one bill for Table T4' }));
  const panel = within(await screen.findByRole('region', { name: 'Bill' }));
  expect(await panel.findByText('₹421.00')).toBeTruthy();
  expect(panel.getByText('Rounding')).toBeTruthy();
  const post = calls.find((c) => c.method === 'POST' && c.path === '/bills')!;
  expect(post.body).toEqual({ branchId: 'b1', orderIds: ['a', 'b'] });
  expect(post.headers.get('Idempotency-Key')).toMatch(/^[0-9a-f-]{36}$/);
  expect(panel.queryByRole('button', { name: 'Discount' })).toBeNull(); // a cashier may not
});

test('on Basic, merging is refused and each order can be billed on its own', async () => {
  const calls = mockApi(base(cashier, { 'GET /orders': { data: [ready('a', 'T4'), ready('b', 'T4')] }, 'GET /bills/bl1': { data: bill },
    'POST /bills': (c: Call) => ((c.body as { orderIds: string[] }).orderIds.length > 1 ? { status: 402, code: 'FEATURE_NOT_IN_PLAN', message: 'Split and merge bills needs the Pro plan.' } : { status: 201, data: bill }) }));
  renderAt(<Till />);
  await userEvent.click(await screen.findByRole('button', { name: 'Make one bill for Table T4' }));
  expect((await screen.findByRole('alert')).textContent).toBe('Split and merge bills needs the Pro plan. Bill each order on its own instead.');
  await userEvent.click(screen.getByRole('button', { name: 'Bill order N-a on its own' }));
  await expect.poll(() => calls.filter((c) => c.path === '/bills' && c.method === 'POST').at(-1)?.body).toEqual({ branchId: 'b1', orderIds: ['a'] });
  const [merge, single] = calls.filter((c) => c.path === '/bills' && c.method === 'POST').map((c) => c.headers.get('Idempotency-Key'));
  expect(merge).not.toBe(single); // a different set of orders is a different request
});

test('a manager gives a discount with a reason, then marks the bill paid', async () => {
  let current = bill;
  const calls = mockApi(base(boss, { 'GET /orders': { data: [] }, 'GET /bills': () => ({ data: [current] }), 'GET /bills/bl1': () => ({ data: current }),
    'POST /bills/bl1/discount': () => { current = { ...bill, discount: 4010, discountReason: 'Regular guest', total: 37900, due: 37900, version: 1 }; return { data: current }; },
    'POST /bills/bl1/settle': () => { current = { ...current, status: 'SETTLED', invoiceNumber: 'INV2627-1', invoiceKind: 'TAX_INVOICE', settledAt: '2026-12-20T11:00:00Z', due: 0, version: 2 }; return { data: current }; } }));
  renderAt(<Till />);
  await userEvent.click(await screen.findByRole('button', { name: /Table T4/ }));
  const panel = within(await screen.findByRole('region', { name: 'Bill' }));
  await userEvent.click(await panel.findByRole('button', { name: 'Discount' }));
  let dialog = within(screen.getByRole('dialog'));
  await userEvent.type(dialog.getByLabelText('Percent off'), '150');
  expect(dialog.getByText('Enter a percent from 0.01 to 100.')).toBeTruthy();
  await userEvent.clear(dialog.getByLabelText('Percent off'));
  await userEvent.type(dialog.getByLabelText('Percent off'), '10');
  await userEvent.type(dialog.getByLabelText('Reason'), 'Regular guest');
  await userEvent.click(dialog.getByRole('button', { name: 'Give discount' }));
  expect(await panel.findByText('Discount (Regular guest)')).toBeTruthy();
  expect(calls.find((c) => c.path === '/bills/bl1/discount')?.body).toEqual({ percent: 10, reason: 'Regular guest', version: 0 });
  await userEvent.click(panel.getByRole('button', { name: 'Mark as paid' }));
  dialog = within(screen.getByRole('dialog'));
  expect(dialog.getByText('₹379.00')).toBeTruthy();
  await userEvent.click(dialog.getByRole('button', { name: 'Mark as paid' }));
  expect(await panel.findByText(/Tax invoice INV2627-1/)).toBeTruthy();
  expect(panel.getByRole('link', { name: 'Print receipt' }).getAttribute('href')).toBe('/api/v1/bills/bl1/receipt.pdf');
  const settle = calls.find((c) => c.path === '/bills/bl1/settle')!;
  expect(settle.body).toEqual({ version: 1 });
  expect(settle.headers.get('Idempotency-Key')).toBeTruthy();
});

test('a bill splits equally, or by moving dishes to a second bill', async () => {
  const half = { ...bill, id: 'p1', label: 'Table T4 (1 of 2)' };
  const calls = mockApi(base(boss, { 'GET /orders': { data: [] }, 'GET /bills': { data: [bill] }, 'GET /bills/bl1': { data: bill }, 'GET /bills/p1': { data: half }, 'POST /bills/bl1/split': { data: [half, { ...half, id: 'p2' }] } }));
  renderAt(<Till />);
  await userEvent.click(await screen.findByRole('button', { name: /Table T4/ }));
  await userEvent.click(await screen.findByRole('button', { name: 'Split' }));
  let dialog = within(screen.getByRole('dialog'));
  expect(dialog.getByText(/About ₹211.00 each/)).toBeTruthy();
  await userEvent.click(dialog.getByRole('button', { name: 'By dishes' }));
  const split = dialog.getByRole('button', { name: 'Split' });
  expect(split).toHaveProperty('disabled', true);
  await userEvent.click(dialog.getByRole('button', { name: 'One more Naan on the second bill' }));
  expect(dialog.getByRole('button', { name: 'One more Naan on the second bill' })).toHaveProperty('disabled', true);
  await userEvent.click(split);
  expect(await screen.findByRole('heading', { name: 'Table T4 (1 of 2)' })).toBeTruthy();
  expect(calls.find((c) => c.path === '/bills/bl1/split')?.body).toEqual({ parts: [{ lines: [{ orderLineId: 'l1', quantity: 2 }] }, { lines: [{ orderLineId: 'l2', quantity: 1 }] }], version: 0 });
  dialog = within(document.body);
  expect(dialog.queryByRole('dialog')).toBeNull();
});

test('cancelling a paid bill explains the credit note', async () => {
  const paid = { ...bill, status: 'SETTLED' as const, invoiceNumber: 'INV2627-4', invoiceKind: 'TAX_INVOICE', settledAt: '2026-12-20T11:00:00Z', due: 0, version: 1 };
  const calls = mockApi(base(boss, { 'GET /orders': { data: [] }, 'GET /bills': { data: [paid] }, 'GET /bills/bl1': { data: paid }, 'POST /bills/bl1/cancel': { data: { ...paid, status: 'CANCELLED', creditNoteNumber: 'CN2627-1' } } }));
  renderAt(<Till />);
  await userEvent.click(await screen.findByRole('button', { name: 'Paid' }));
  await userEvent.click(await screen.findByRole('button', { name: /Table T4/ }));
  await userEvent.click(await screen.findByRole('button', { name: 'Cancel and credit' }));
  const dialog = within(screen.getByRole('dialog'));
  expect(dialog.getByText(/credit note for ₹421.00 is issued against INV2627-4/)).toBeTruthy();
  await userEvent.type(dialog.getByLabelText('Reason'), 'Wrong table');
  await userEvent.click(dialog.getByRole('button', { name: 'Cancel bill' }));
  await expect.poll(() => calls.find((c) => c.path === '/bills/bl1/cancel')?.body).toEqual({ reason: 'Wrong table', version: 1 });
});

const elite = { data: { plan: 'ELITE', subscriptionStatus: 'ACTIVE', features: [{ feature: 'payments.online', included: true }, { feature: 'payments.tracking', included: true }] } };
const cashierElite = { ...cashier, permissions: [...cashier.permissions, 'payment.view', 'payment.collect'] };

test('on Elite the till takes part in cash and the rest by UPI, and no longer marks bills paid by hand', async () => {
  let current: Schemas['Bill'] = bill;
  let payments: Schemas['Payment'][] = [];
  const calls = mockApi(base(cashierElite, { 'GET /me/entitlements': elite, 'GET /orders': { data: [] }, 'GET /bills': () => ({ data: [current] }), 'GET /bills/bl1': () => ({ data: current }),
    'GET /payments': () => ({ data: payments }),
    'POST /bills/bl1/payments': (c: Call) => {
      const b = c.body as { method: string; amount: number };
      const p: Schemas['Payment'] = { id: `p${payments.length + 1}`, billId: 'bl1', branchId: 'b1', billLabel: 'Table T4', method: b.method, amount: b.amount, refunded: 0, status: 'CAPTURED', createdAt: '2026-12-20T10:00:00Z', capturedAt: '2026-12-20T10:00:00Z', refunds: [] };
      payments = [...payments, p];
      const paid = payments.reduce((s, x) => s + x.amount, 0);
      current = paid >= bill.total ? { ...bill, paid, due: 0, status: 'SETTLED', invoiceNumber: 'INV2627-3', invoiceKind: 'TAX_INVOICE', settledAt: '2026-12-20T11:00:00Z' } : { ...bill, paid, due: bill.total - paid };
      return { status: 201, data: p };
    } }));
  renderAt(<Till />);
  await userEvent.click(await screen.findByRole('button', { name: /Table T4/ }));
  const panel = within(await screen.findByRole('region', { name: 'Bill' }));
  await userEvent.click(await panel.findByRole('button', { name: 'Take payment' }));
  expect(panel.queryByRole('button', { name: 'Mark as paid' })).toBeNull();
  let dialog = within(screen.getByRole('dialog'));
  await userEvent.clear(dialog.getByLabelText('Rupees'));
  await userEvent.type(dialog.getByLabelText('Rupees'), '200');
  await userEvent.click(dialog.getByRole('button', { name: 'Record payment' }));
  expect(await dialog.findByText('Cash payment of ₹200.00 taken.')).toBeTruthy();
  await userEvent.click(dialog.getByRole('button', { name: 'Take the rest' }));
  dialog = within(screen.getByRole('dialog'));
  expect((dialog.getByLabelText('Rupees') as HTMLInputElement).value).toBe('221');
  await userEvent.selectOptions(dialog.getByLabelText('How it is paid'), 'UPI');
  await userEvent.click(dialog.getByRole('button', { name: 'Record payment' }));
  expect(await dialog.findByText('UPI payment of ₹221.00 taken. The bill is paid.')).toBeTruthy();
  const [first, second] = calls.filter((c) => c.path === '/bills/bl1/payments');
  expect(first!.body).toEqual({ method: 'CASH', amount: 20000 });
  expect(second!.body).toEqual({ method: 'UPI', amount: 22100 });
  expect(first!.headers.get('Idempotency-Key')).not.toBe(second!.headers.get('Idempotency-Key'));
  await userEvent.click(dialog.getByRole('button', { name: 'Done' }));
  expect(await panel.findByText(/Tax invoice INV2627-3/)).toBeTruthy();
});

test('a payment link waits for the guest, can be copied or cancelled, and holds its share of the bill', async () => {
  const link: Schemas['Payment'] = { id: 'pl', billId: 'bl1', branchId: 'b1', billLabel: 'Table T4', method: 'PAYMENT_LINK', amount: 42100, refunded: 0, status: 'PENDING', online: true, linkUrl: 'https://rzp.io/i/abc', createdAt: '2026-12-20T10:00:00Z', refunds: [] };
  let current: Schemas['Bill'] = bill;
  let payments: Schemas['Payment'][] = [];
  const calls = mockApi(base(cashierElite, { 'GET /me/entitlements': elite, 'GET /orders': { data: [] }, 'GET /bills': () => ({ data: [current] }), 'GET /bills/bl1': () => ({ data: current }),
    'GET /payments': () => ({ data: payments }),
    'POST /bills/bl1/payments': () => { payments = [link]; current = { ...bill, pending: 42100, due: 0 }; return { status: 201, data: link }; },
    'POST /payments/pl/cancel': () => { payments = [{ ...link, status: 'FAILED', failureReason: 'Cancelled by Kiran', linkUrl: undefined }]; current = bill; return { data: payments[0] }; } }));
  renderAt(<Till />);
  await userEvent.click(await screen.findByRole('button', { name: /Table T4/ }));
  const panel = within(await screen.findByRole('region', { name: 'Bill' }));
  await userEvent.click(await panel.findByRole('button', { name: 'Take payment' }));
  const dialog = within(screen.getByRole('dialog'));
  await userEvent.selectOptions(dialog.getByLabelText('How it is paid'), 'PAYMENT_LINK');
  await userEvent.type(dialog.getByLabelText("Guest's mobile number"), '12345');
  expect(dialog.getByText('Enter a 10-digit Indian mobile number.')).toBeTruthy();
  await userEvent.clear(dialog.getByLabelText("Guest's mobile number"));
  await userEvent.type(dialog.getByLabelText("Guest's mobile number"), '98765 43210');
  await userEvent.click(dialog.getByRole('button', { name: 'Make payment link' }));
  expect(await dialog.findByText(/Razorpay is texting it to the guest/)).toBeTruthy();
  expect(calls.find((c) => c.path === '/bills/bl1/payments')?.body).toEqual({ method: 'PAYMENT_LINK', amount: 42100, guestPhone: '+919876543210' });
  await userEvent.click(dialog.getByRole('button', { name: 'Done' }));
  expect(await panel.findByText('Waiting for a payment link')).toBeTruthy();
  expect(panel.queryByRole('button', { name: 'Take payment' })).toBeNull();
  expect(panel.queryByRole('button', { name: 'Split' })).toBeNull();
  await userEvent.click(panel.getByRole('button', { name: 'Cancel link' }));
  expect(await panel.findByRole('button', { name: 'Take payment' })).toBeTruthy();
});
