import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, test } from 'vitest';
import type { Schemas } from '~/lib/api';
import { boss, branch, mockApi, plan, renderAt, type Call } from '~/test-utils';
import { Purchasing } from './purchasing';

const sent: Schemas['PurchaseOrder'] = { id: 'po1', branchId: 'b1', branchName: 'Indiranagar', supplierId: 's1', supplierName: 'Fresh Dairy', status: 'SENT', total: 244000, version: 1, createdAt: '2026-12-21T09:00:00Z',
  lines: [{ id: 'l1', ingredientId: 'p', name: 'Paneer', quantity: 5, unit: 'kg', unitCost: 32000, received: 3 }, { id: 'l2', ingredientId: 'e', name: 'Eggs', quantity: 10, unit: 'dozen', unitCost: 8400, received: 0 }] };
const base = { 'GET /me': { data: boss }, 'GET /branches': { data: [branch] }, 'GET /me/entitlements': plan(['inventory.purchasing']),
  'GET /suppliers': { data: [{ id: 's1', name: 'Fresh Dairy' }] }, 'GET /ingredients': { data: [{ id: 'p', name: 'Paneer', baseUnit: 'g' }, { id: 'e', name: 'Eggs', baseUnit: 'pc' }] } };

test('a draft is written in the supplier’s units with a running total', async () => {
  const calls = mockApi({ ...base, 'GET /purchase-orders': { data: [] }, 'POST /purchase-orders': (c: Call) => ({ status: 201, data: { ...sent, ...(c.body as object), id: 'po2', status: 'DRAFT', version: 0 } }),
    'GET /purchase-orders/po2': { data: { ...sent, id: 'po2', status: 'DRAFT', version: 0 } } });
  renderAt(<Purchasing />);
  await userEvent.click(await screen.findByRole('button', { name: 'New purchase order' }));
  const dialog = within(screen.getByRole('dialog'));
  await userEvent.selectOptions(dialog.getByLabelText('Supplier'), 's1');
  await userEvent.selectOptions(dialog.getByLabelText('Ingredient'), 'p');
  expect((dialog.getByLabelText('Unit') as HTMLSelectElement).value).toBe('kg');
  await userEvent.type(dialog.getByLabelText('Amount'), '5');
  await userEvent.type(dialog.getByLabelText('₹ per kg'), '320');
  expect(dialog.getByText('About ₹1,600.00')).toBeTruthy();
  await userEvent.click(dialog.getByRole('button', { name: 'Save draft' }));
  await expect.poll(() => calls.find((c) => c.method === 'POST')?.body).toEqual({ branchId: 'b1', supplierId: 's1', lines: [{ ingredientId: 'p', quantity: 5, unit: 'kg', unitCost: 32000 }] });
});

test('receiving shows what is still expected and extra needs approval', async () => {
  const calls = mockApi({ ...base, 'GET /purchase-orders': { data: [sent] }, 'GET /purchase-orders/po1': { data: sent }, 'POST /purchase-orders/po1/receipts': { status: 201, data: { id: 'r1', lines: [] } } });
  renderAt(<Purchasing />);
  await userEvent.click(await screen.findByRole('button', { name: /Fresh Dairy/ }));
  await userEvent.click(await screen.findByRole('button', { name: 'Receive goods' }));
  const dialog = within(screen.getByRole('dialog'));
  expect(dialog.getByText('2 kg still expected')).toBeTruthy();
  const [paneer, eggs] = dialog.getAllByLabelText(/^Arrived/);
  await userEvent.clear(paneer!);
  await userEvent.type(paneer!, '2.5');
  await userEvent.clear(eggs!);
  await userEvent.type(eggs!, '0');
  expect(dialog.getByRole('button', { name: 'Receive into stock' })).toHaveProperty('disabled', true);
  await userEvent.click(dialog.getByLabelText(/Accept more than ordered/));
  await userEvent.type(dialog.getByLabelText("Supplier's invoice number"), 'FD-881');
  await userEvent.click(dialog.getByRole('button', { name: 'Receive into stock' }));
  const post = await expect.poll(() => calls.find((c) => c.path.endsWith('/receipts'))).toBeTruthy();
  void post;
  const r = calls.find((c) => c.path.endsWith('/receipts'))!;
  expect(r.body).toEqual({ supplierInvoiceNo: 'FD-881', approveOverReceipt: true, lines: [{ purchaseLineId: 'l1', quantity: 2.5 }] });
  expect(r.headers.get('Idempotency-Key')).toBeTruthy();
});

test('a supplier’s GSTIN and phone are checked before saving', async () => {
  const calls = mockApi({ ...base, 'GET /purchase-orders': { data: [] }, 'POST /suppliers': { status: 201, data: { id: 's2', name: 'Veg Mart' } } });
  renderAt(<Purchasing />);
  await userEvent.click(await screen.findByRole('tab', { name: 'Suppliers' }));
  await userEvent.click(await screen.findByRole('button', { name: 'Add a supplier' }));
  const dialog = within(screen.getByRole('dialog'));
  await userEvent.type(dialog.getByLabelText('Name'), 'Veg Mart');
  await userEvent.type(dialog.getByLabelText('GSTIN'), '29abc');
  expect(dialog.getByText('Enter a 15-character GSTIN.')).toBeTruthy();
  await userEvent.clear(dialog.getByLabelText('GSTIN'));
  await userEvent.type(dialog.getByLabelText('Mobile number'), '9812345678');
  await userEvent.click(dialog.getByRole('button', { name: 'Save' }));
  await expect.poll(() => calls.find((c) => c.path === '/suppliers' && c.method === 'POST')?.body).toEqual({ name: 'Veg Mart', phone: '+919812345678', archived: false });
});
