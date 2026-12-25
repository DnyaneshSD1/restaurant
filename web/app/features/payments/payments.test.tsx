import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, test } from 'vitest';
import type { Schemas } from '~/lib/api';
import { boss, branch, cashier, mockApi, plan, renderAt, type Call } from '~/test-utils';
import { ConnectReturn, Payments } from './payments';

const owner = { ...boss, permissions: [...boss.permissions, 'payment.view', 'payment.collect', 'payment.refund', 'register.manage', 'gateway.manage'] };
const till = { ...cashier, permissions: [...cashier.permissions, 'payment.view', 'payment.collect', 'register.manage'] };
const elite = plan(['payments.online', 'payments.tracking', 'register.shifts']);
const cash: Schemas['Payment'] = { id: 'p1', billId: 'bl1', branchId: 'b1', billLabel: 'Table T4', method: 'CASH', amount: 42100, refunded: 0, status: 'CAPTURED', createdAt: '2026-12-20T10:00:00Z',
  capturedAt: '2026-12-20T10:00:00Z', takenBy: 'Kiran', online: false, refunds: [] };
const linked: Schemas['Payment'] = { ...cash, id: 'p2', method: 'PAYMENT_LINK', online: true, refunded: 2000, refunds: [{ id: 'r1', paymentId: 'p2', amount: 2000, status: 'SETTLED', reason: 'Cold', createdAt: '2026-12-20T11:00:00Z', creditNoteNumber: 'CN2627-1' }] };
const shift: Schemas['Shift'] = { id: 's1', branchId: 'b1', branchName: 'Indiranagar', openingCash: 50000, cashTaken: 42100, cashRefunded: 0, expectedCash: 92100, openedBy: 'Kiran', openedAt: '2026-12-20T09:00:00Z' };
const base = (me: Schemas['Me'], extra: Record<string, unknown> = {}) => ({ 'GET /me': { data: me }, 'GET /me/entitlements': elite, 'GET /branches': { data: [branch] }, ...extra });

test('payments list with their refunds, and a refund keyed once with a reason', async () => {
  const calls = mockApi(base(owner, { 'GET /payments': { data: [cash, linked] },
    'POST /payments/p1/refunds': { status: 201, data: { id: 'r2', paymentId: 'p1', amount: 10000, status: 'SETTLED', reason: 'Overcharged', createdAt: '2026-12-20T12:00:00Z', creditNoteNumber: 'CN2627-2' } } }));
  renderAt(<Payments />);
  expect(await screen.findByText('₹20.00 refunded, credit note CN2627-1')).toBeTruthy();
  await userEvent.click(screen.getByRole('button', { name: 'Refund the Cash payment of ₹421.00' }));
  const dialog = within(screen.getByRole('dialog'));
  expect(dialog.getByText(/Give the cash back from the open register/)).toBeTruthy();
  await userEvent.clear(dialog.getByLabelText('Rupees to refund'));
  await userEvent.type(dialog.getByLabelText('Rupees to refund'), '500');
  expect(dialog.getByText('Enter up to ₹421.00.')).toBeTruthy();
  await userEvent.clear(dialog.getByLabelText('Rupees to refund'));
  await userEvent.type(dialog.getByLabelText('Rupees to refund'), '100');
  await userEvent.type(dialog.getByLabelText('Reason'), 'Overcharged');
  await userEvent.click(dialog.getByRole('button', { name: 'Refund' }));
  expect(await dialog.findByText('Refunded ₹100.00. Credit note CN2627-2.')).toBeTruthy();
  const post = calls.find((c) => c.path === '/payments/p1/refunds')!;
  expect(post.body).toEqual({ amount: 10000, reason: 'Overcharged' });
  expect(post.headers.get('Idempotency-Key')).toMatch(/^[0-9a-f-]{36}$/);
  expect(screen.getByRole('tab', { name: 'Razorpay' })).toBeTruthy();
});

test('the register opens with a float and closes only with a reason when the count differs', async () => {
  let shifts: Schemas['Shift'][] = [];
  const calls = mockApi(base(till, {
    'GET /shifts': () => ({ data: shifts }),
    'POST /shifts': (c: Call) => { shifts = [{ ...shift, openingCash: (c.body as { openingCash: number }).openingCash, cashTaken: 0, expectedCash: 50000 }]; return { status: 201, data: shifts[0] }; },
    'POST /shifts/s1/close': (c: Call) => { shifts = [{ ...shifts[0]!, countedCash: 49900, difference: -100, note: (c.body as { note: string }).note, closedAt: '2026-12-20T22:00:00Z', closedBy: 'Kiran' }]; return { data: shifts[0] }; },
  }));
  renderAt(<Payments />);
  await userEvent.click(await screen.findByRole('tab', { name: 'Register' }));
  expect(screen.queryByRole('tab', { name: 'Razorpay' })).toBeNull();
  expect(screen.queryByRole('tab', { name: 'Settlements' })).toBeNull(); // one branch only
  await userEvent.type(await screen.findByLabelText('Cash in the drawer, ₹'), '500');
  await userEvent.click(screen.getByRole('button', { name: 'Open the register' }));
  expect(await screen.findByRole('region', { name: 'Open register' })).toBeTruthy();
  expect(calls.find((c) => c.path === '/shifts' && c.method === 'POST')?.body).toEqual({ branchId: 'b1', openingCash: 50000 });
  await userEvent.click(screen.getByRole('button', { name: 'Count and close' }));
  const dialog = within(screen.getByRole('dialog'));
  await userEvent.type(dialog.getByLabelText('Cash counted, ₹'), '499');
  expect(dialog.getByText('Short by ₹1.00. Say why below.')).toBeTruthy();
  const close = dialog.getByRole('button', { name: 'Close the register' }) as HTMLButtonElement;
  expect(close.disabled).toBe(true);
  await userEvent.type(dialog.getByLabelText('Note'), 'A coin rolled away');
  await userEvent.click(close);
  expect(await screen.findByText('Short by ₹1.00')).toBeTruthy();
});

test('settlements show what needs a look, line by line', async () => {
  const s: Schemas['Settlement'] = { id: 'st1', reference: 'setl_1', utr: 'UTR123', settledOn: '2026-12-22', gross: 15400, fee: 366, net: 15034, match: 'MISMATCH', items: 3, problems: 1 };
  mockApi(base(owner, { 'GET /payments': { data: [] }, 'GET /settlements': { data: [s] }, 'POST /settlements/refresh': { message: '1 lines need a look', data: { settlements: 1, problems: 1 } },
    'GET /settlements/st1': { data: { ...s, lines: [{ entityId: 'pay_x', kind: 'payment', amount: 5000, fee: 118, tax: 18, problem: 'Razorpay settled a payment that is not recorded here' }] } } }));
  renderAt(<Payments />);
  await userEvent.click(await screen.findByRole('tab', { name: 'Settlements' }));
  expect(await screen.findByText('1 of 3 lines need a look')).toBeTruthy();
  await userEvent.click(screen.getByRole('button', { name: 'Check the last seven days now' }));
  expect(await screen.findByText('1 lines need a look', { selector: '[role=status]' })).toBeTruthy();
  await userEvent.click(screen.getByText('1 of 3 lines need a look'));
  expect(await screen.findByText('Razorpay settled a payment that is not recorded here')).toBeTruthy();
});

test('connecting Razorpay goes to Razorpay, and coming back finishes it', async () => {
  mockApi(base(owner, { 'GET /payments': { data: [] }, 'GET /gateway-account': { data: { provider: 'RAZORPAY', status: 'NOT_CONNECTED', available: true, connectUrl: 'https://auth.razorpay.com/authorize?state=abc' } } }));
  renderAt(<Payments />);
  await userEvent.click(await screen.findByRole('tab', { name: 'Razorpay' }));
  expect((await screen.findByRole('link', { name: 'Connect your Razorpay account' })).getAttribute('href')).toBe('https://auth.razorpay.com/authorize?state=abc');
});

test('when connecting is not offered yet, the screen says so and offers no button', async () => {
  mockApi(base(owner, { 'GET /payments': { data: [] }, 'GET /gateway-account': { data: { provider: 'RAZORPAY', status: 'NOT_CONNECTED', available: false, problem: 'Connecting a Razorpay account is not available on this platform yet.' } } }));
  renderAt(<Payments />, '/?tab=Razorpay');
  expect(await screen.findByText('Connecting a Razorpay account is not available on this platform yet.')).toBeTruthy();
  expect(screen.queryByRole('link', { name: /Connect/ })).toBeNull();
});

test('a connected account can be disconnected after a warning', async () => {
  let g: Schemas['GatewayAccount'] = { provider: 'RAZORPAY', status: 'ACTIVE', available: true, accountRef: 'acc_1', mode: 'live', webhookUrl: 'https://x/api/v1/webhooks/razorpay/abc', connectedAt: '2026-12-20T10:00:00Z' };
  mockApi(base(owner, { 'GET /payments': { data: [] }, 'GET /gateway-account': () => ({ data: g }), 'DELETE /gateway-account': () => { g = { provider: 'RAZORPAY', status: 'NOT_CONNECTED', available: true, connectUrl: 'https://auth' }; return { data: g }; } }));
  renderAt(<Payments />, '/?tab=Razorpay');
  expect(await screen.findByText('Connected to Razorpay')).toBeTruthy();
  await userEvent.click(screen.getByRole('button', { name: 'Disconnect' }));
  await userEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Disconnect' }));
  expect(await screen.findByText('Not connected')).toBeTruthy();
});

test('Razorpay sends the owner back with a code, which is sent once', async () => {
  const calls = mockApi({ 'PUT /gateway-account': { data: { provider: 'RAZORPAY', status: 'ACTIVE', available: true } } });
  const router = renderAt(<ConnectReturn />, '/?code=c1&state=s1');
  await expect.poll(() => router.state.location.search).toBe('?tab=Razorpay');
  expect(calls.filter((c) => c.method === 'PUT')).toHaveLength(1);
  expect(calls[0]!.body).toEqual({ authorizationCode: 'c1', state: 's1' });
});

test('a refusal at Razorpay is explained', async () => {
  mockApi({});
  renderAt(<ConnectReturn />, '/?error=access_denied&error_description=The+user+denied+access');
  expect(await screen.findByText('Razorpay did not give access: The user denied access. Start again from Payments.')).toBeTruthy();
});

test('on a lower plan, payment tracking says which plan opens it', async () => {
  mockApi({ 'GET /me': { data: { ...owner, permissions: [...owner.permissions, 'subscription.manage'] } }, 'GET /me/entitlements': plan([], ['payments.tracking']), 'GET /branches': { data: [branch] } });
  renderAt(<Payments />);
  expect(await screen.findByText(/Payment tracking needs the Pro plan or higher/)).toBeTruthy();
  expect(await screen.findByRole('link', { name: 'See plans' })).toBeTruthy();
});
