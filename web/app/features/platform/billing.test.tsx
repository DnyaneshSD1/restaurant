import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, test } from 'vitest';
import type { Schemas } from '~/lib/api';
import { admin, mockApi, renderAt, type Call } from '~/test-utils';
import { PlatformBilling, RestaurantSubscription } from './billing';

const invoice: Schemas['PlatformInvoice'] = { id: 'i1', number: 'PL2627-7', kind: 'RENEWAL', description: 'Pro, a month from 1 January 2027, 1 branch', branchCount: 1, subtotal: 39900, credit: 0, discount: 0,
  tax: 7182, total: 47082, status: 'OPEN', issuedAt: '2026-12-25T00:00:00Z', dueAt: '2027-01-01T00:00:00Z', pdfUrl: '/api/v1/admin/invoices/i1/invoice.pdf', restaurantName: 'Spice House', restaurantId: 't1' };
const pro: Schemas['Plan'] = { code: 'PRO', name: 'Pro', monthlyPerBranch: 39900, annualPerBranch: 459900, features: [{ feature: 'orders.core', included: true }, { feature: 'inventory.stock', included: true }, { feature: 'payments.online', included: false }] };

test('Super Admin records a bank transfer against an invoice, with its reference', async () => {
  let list = [invoice];
  const calls = mockApi({ 'GET /me': { data: admin }, 'GET /admin/invoices': () => ({ data: list }),
    'POST /admin/invoices/i1/payments': (c: Call) => { list = []; return { data: { ...invoice, status: 'PAID', paidNote: (c.body as { note: string }).note } }; } });
  renderAt(<PlatformBilling />);
  expect(await screen.findByText('Spice House')).toBeTruthy();
  await userEvent.click(screen.getByRole('button', { name: 'Record payment of PL2627-7' }));
  const dialog = within(screen.getByRole('dialog'));
  await userEvent.type(dialog.getByRole('textbox'), 'NEFT UTR 99887766');
  await userEvent.click(dialog.getByRole('button', { name: 'Record payment' }));
  await expect.poll(() => calls.find((c) => c.path === '/admin/invoices/i1/payments')?.body).toEqual({ note: 'NEFT UTR 99887766' });
  expect(await screen.findByText('No invoices here.')).toBeTruthy();
});

test('a plan gets a feature and a price that starts later, with a reason', async () => {
  const calls = mockApi({ 'GET /me': { data: admin }, 'GET /admin/invoices': { data: [] }, 'GET /plans': { data: [pro] }, 'PUT /admin/plans/PRO': { data: pro } });
  renderAt(<PlatformBilling />);
  await userEvent.click(await screen.findByRole('tab', { name: 'Plans' }));
  await userEvent.click(await screen.findByRole('button', { name: 'Change Pro' }));
  const dialog = within(screen.getByRole('dialog'));
  await userEvent.click(dialog.getByLabelText('Online payments and refunds'));
  await userEvent.type(dialog.getByLabelText('New monthly price, ₹'), '449');
  const save = dialog.getByRole('button', { name: 'Save' }) as HTMLButtonElement;
  await userEvent.type(dialog.getByLabelText('Reason'), 'New prices for 2027');
  expect(save.disabled).toBe(true); // a new price needs a start date
  await userEvent.type(dialog.getByLabelText('Prices start on'), '2027-04-01');
  await userEvent.click(save);
  await expect.poll(() => calls.find((c) => c.path === '/admin/plans/PRO')?.body).toEqual({
    features: ['orders.core', 'inventory.stock', 'payments.online'], reason: 'New prices for 2027', monthlyPerBranch: 44900, validFrom: '2027-04-01' });
});

test('an offer is created with a code and dates', async () => {
  let offers: Schemas['Promotion'][] = [];
  const calls = mockApi({ 'GET /me': { data: admin }, 'GET /admin/invoices': { data: [] }, 'GET /admin/promotions': () => ({ data: offers }),
    'POST /admin/promotions': (c: Call) => { offers = [{ ...(c.body as Schemas['Promotion']), id: 'o1', redeemed: 0 }]; return { status: 201, data: offers[0] }; } });
  renderAt(<PlatformBilling />);
  await userEvent.click(await screen.findByRole('tab', { name: 'Offers' }));
  await userEvent.type(await screen.findByLabelText('Code'), 'newyear');
  await userEvent.clear(screen.getByLabelText('Percent off'));
  await userEvent.type(screen.getByLabelText('Percent off'), '20');
  await userEvent.type(screen.getByLabelText('Starts'), '2027-01-01T00:00');
  await userEvent.type(screen.getByLabelText('Ends'), '2027-01-31T23:59');
  await userEvent.click(screen.getByRole('button', { name: 'Create offer' }));
  expect(await screen.findByText('NEWYEAR')).toBeTruthy();
  expect((calls.find((c) => c.path === '/admin/promotions' && c.method === 'POST')?.body as { code: string; percentOff: number })).toMatchObject({ code: 'NEWYEAR', percentOff: 20 });
});

test("a restaurant's subscription is extended by hand, with a reason", async () => {
  const sub: Schemas['Subscription'] = { id: 's1', plan: 'PRO', planName: 'Pro', cycle: 'MONTHLY', status: 'GRACE', branchCount: 1, renewalTotal: 47082, periodStart: '2026-11-01T00:00:00Z', periodEnd: '2026-12-01T00:00:00Z',
    graceUntil: '2026-12-08T00:00:00Z', autoRenew: false, canPayOnline: true, openInvoices: [invoice] };
  const calls = mockApi({ 'GET /me': { data: admin }, 'GET /admin/restaurants/t1/subscription': { data: sub }, 'PUT /admin/restaurants/t1/subscription': { data: { ...sub, status: 'ACTIVE' } } });
  renderAt(<RestaurantSubscription id="t1" />);
  expect(await screen.findByText(/1 unpaid invoice, ₹470.82/)).toBeTruthy();
  await userEvent.click(screen.getByRole('button', { name: 'Change by hand' }));
  const dialog = within(screen.getByRole('dialog'));
  await userEvent.type(dialog.getByLabelText('Extend the term or trial to'), '2027-01-15T12:00');
  await userEvent.selectOptions(dialog.getByLabelText('Status'), 'ACTIVE');
  await userEvent.type(dialog.getByLabelText('Reason'), 'Paid by cheque');
  await userEvent.click(dialog.getByRole('button', { name: 'Save' }));
  await expect.poll(() => (calls.find((c) => c.method === 'PUT')?.body as Record<string, unknown> | undefined)?.status).toBe('ACTIVE');
  expect(calls.find((c) => c.method === 'PUT')?.body).toMatchObject({ reason: 'Paid by cheque' });
});
