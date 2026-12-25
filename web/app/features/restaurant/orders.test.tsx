import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, test } from 'vitest';
import { branch, manager, mockApi, order, plan, publicMenu, renderAt, waiter } from '~/test-utils';
import { NewOrder } from './new-order';
import { Orders } from './orders';
import { place } from './shared';

const quote = { subtotal: 18000, discount: 0, tax: 900, delivery: 0, total: 18900, unavailable: [] as string[] };
const t1 = { id: 'tb1', branchId: 'b1', label: 'T1', seats: 4, active: true };
const shop = { 'GET /me': { data: waiter }, 'GET /branches': { data: [branch] }, 'GET /tables': { data: [t1] }, 'GET /branches/b1/menu': { data: publicMenu }, 'POST /orders/quote': { data: quote }, 'GET /me/entitlements': plan(['delivery.own']) };

test('an order shows what the kitchen needs and only the moves this person may make', async () => {
  let current = order;
  const calls = mockApi({ ...shop, 'GET /orders': () => ({ data: [current] }), 'POST /orders/o1/transitions': () => { current = { ...order, status: 'CONFIRMED', version: 1, allowedNext: [] }; return { data: current }; } });
  renderAt(<Orders />);
  const card = within(await screen.findByRole('article', { name: 'Order 261220-7, Table T4, New, not confirmed' }));
  expect(card.getByText('Less spicy')).toBeTruthy();
  expect(card.getByText('₹189.00')).toBeTruthy();
  expect(card.queryByRole('button', { name: /^Accept/ })).toBeNull();
  await userEvent.click(card.getByRole('button', { name: 'Confirm order 261220-7' }));
  expect(await screen.findByRole('article', { name: /Confirmed/ })).toBeTruthy();
  expect(calls.find((c) => c.path.endsWith('/transitions'))?.body).toEqual({ to: 'CONFIRMED', version: 0 });
});
test('cancelling asks why, and a conflict is explained', async () => {
  mockApi({ ...shop, 'GET /orders': { data: [order] }, 'POST /orders/o1/transitions': { status: 409, code: 'CONFLICT', message: 'This order has changed. Check it and try again.' } });
  renderAt(<Orders />);
  await userEvent.click(await screen.findByRole('button', { name: 'Cancel order 261220-7' }));
  const dialog = within(screen.getByRole('dialog'));
  await userEvent.type(dialog.getByLabelText('Reason'), 'Guest left');
  await userEvent.click(dialog.getByRole('button', { name: 'Cancel order' }));
  expect((await dialog.findByRole('alert')).textContent).toContain('has changed');
});
test('a waiter picks a table, sizes and add-ons, and the server sets the price', async () => {
  const calls = mockApi({ ...shop, 'POST /orders': { status: 201, data: order }, 'GET /orders': { data: [] } });
  renderAt(<NewOrder />);
  await userEvent.click(await screen.findByRole('button', { name: 'Add Dal' }));
  await userEvent.click(screen.getByRole('button', { name: 'Add Paneer Tikka' }));
  const dialog = within(screen.getByRole('dialog'));
  await userEvent.click(dialog.getByLabelText(/Full/));
  await userEvent.click(dialog.getByRole('button', { name: /^Add for/ }));
  expect(dialog.getByRole('alert').textContent).toBe('Bread: choose at least 1.');
  expect(dialog.getByLabelText(/Roti/)).toHaveProperty('disabled', true);
  await userEvent.click(dialog.getByLabelText(/Naan/));
  await userEvent.click(dialog.getByRole('button', { name: 'Add for ₹280.00' }));
  const send = screen.getByRole('button', { name: 'Send to the kitchen' });
  expect(send).toHaveProperty('disabled', true);
  await userEvent.selectOptions(screen.getByLabelText('For'), 'tb1');
  await userEvent.click(screen.getByRole('button', { name: 'One more Dal' }));
  expect(await screen.findByText('₹189.00')).toBeTruthy();
  await expect.poll(() => (send as HTMLButtonElement).disabled).toBe(false);
  await userEvent.click(send);
  expect(await screen.findByText('Went to /restaurant/orders')).toBeTruthy();
  const sent = calls.find((c) => c.method === 'POST' && c.path === '/orders')!;
  expect(sent.headers.get('Idempotency-Key')).toMatch(/^[0-9a-f-]{36}$/);
  expect(sent.body).toEqual({ branchId: 'b1', fulfilment: 'DINE_IN', tableId: 'tb1', lines: [{ menuItemId: 'dal', addonIds: [], quantity: 2 }, { menuItemId: 'tikka', variantId: 'full', addonIds: ['naan'], quantity: 1 }] });
});
test('after a lost answer, trying again sends the same key', async () => {
  let tries = 0;
  const calls = mockApi({ ...shop, 'GET /orders': { data: [] }, 'POST /orders': () => { if (tries++ === 0) throw new TypeError('Failed to fetch'); return { status: 201, data: order }; } });
  renderAt(<NewOrder />, '/?table=tb1');
  await userEvent.click(await screen.findByRole('button', { name: 'Add Dal' }));
  const send = screen.getByRole('button', { name: 'Send to the kitchen' });
  await expect.poll(() => (send as HTMLButtonElement).disabled).toBe(false);
  await userEvent.click(send);
  expect((await screen.findByRole('alert')).textContent).toContain('could not reach the server');
  await userEvent.click(send);
  await screen.findByText('Went to /restaurant/orders');
  const keys = calls.filter((c) => c.method === 'POST' && c.path === '/orders').map((c) => c.headers.get('Idempotency-Key'));
  expect(keys).toHaveLength(2);
  expect(keys[0]).toBe(keys[1]);
});
test('a dish that sells out meanwhile is named and blocks the order', async () => {
  mockApi({ ...shop, 'GET /me': { data: manager }, 'POST /orders/quote': { data: { ...quote, total: 0, unavailable: ['dal'] } } });
  renderAt(<NewOrder />, '/?table=tb1');
  await userEvent.click(await screen.findByRole('button', { name: 'Add Dal' }));
  expect((await screen.findByRole('alert')).textContent).toBe('Sold out: Dal. Remove it to continue.');
  expect(screen.getByRole('button', { name: 'Send to the kitchen' })).toHaveProperty('disabled', true);
  expect(screen.queryByRole('button', { name: 'Add Fish' })).toBeNull();
});
test('extra items go to the same order with its version', async () => {
  const calls = mockApi({ ...shop, 'GET /orders/o1': { data: order }, 'POST /orders/o1/lines': { status: 201, data: order } });
  renderAt(<NewOrder />, '/?order=o1');
  await userEvent.click(await screen.findByRole('button', { name: 'Add Dal' }));
  await userEvent.click(screen.getByRole('button', { name: 'Add to the order' }));
  await screen.findByText('Went to /restaurant/orders');
  expect(calls.find((c) => c.path.endsWith('/lines'))?.body).toMatchObject({ version: 0, lines: [{ menuItemId: 'dal', quantity: 1 }] });
});

test('a phone order for delivery needs a full address, and the zone fee shows before sending', async () => {
  const calls = mockApi({ ...shop, 'POST /orders/quote': (c) => ({ data: { ...quote, delivery: (c.body as { deliveryAddress?: unknown }).deliveryAddress ? 3000 : 0, total: 21900 } }),
    'POST /orders': { status: 201, data: order }, 'GET /orders': { data: [] } });
  renderAt(<NewOrder />);
  await screen.findByRole('option', { name: 'Delivery' });
  await userEvent.selectOptions(screen.getByLabelText('For'), 'DELIVERY');
  await userEvent.click(await screen.findByRole('button', { name: 'Add Dal' }));
  expect(screen.getByText("Enter the guest's name.")).toBeTruthy();
  await userEvent.type(screen.getByLabelText("Guest's name"), 'Asha Rao');
  await userEvent.type(screen.getByLabelText('Mobile number'), '98765000012');
  await userEvent.type(screen.getByLabelText('Street address'), '4 Lake View Road');
  await userEvent.type(screen.getByLabelText('City'), 'Bengaluru');
  await userEvent.type(screen.getByLabelText('PIN code'), '560038');
  expect(await screen.findByText('₹30.00')).toBeTruthy();
  await userEvent.click(screen.getByRole('button', { name: 'Send to the kitchen' }));
  await expect.poll(() => calls.find((c) => c.path === '/orders' && c.method === 'POST')?.body).toEqual({ branchId: 'b1', fulfilment: 'DELIVERY',
    deliveryAddress: { name: 'Asha Rao', phone: '+919876500001', line1: '4 Lake View Road', city: 'Bengaluru', pinCode: '560038' }, lines: [{ menuItemId: 'dal', addonIds: [], quantity: 1 }] });
});

test('an order from a delivery app is typed in with its order ID, without GST', async () => {
  const calls = mockApi({ ...shop, 'POST /partner-orders': { status: 201, data: { ...order, source: 'ZOMATO', externalRef: 'ZOM-5521', fulfilment: 'TAKEAWAY', tableLabel: undefined } }, 'GET /orders': { data: [] } });
  renderAt(<NewOrder />);
  await userEvent.selectOptions(await screen.findByLabelText('For'), 'APP:ZOMATO');
  await userEvent.click(await screen.findByRole('button', { name: 'Add Dal' }));
  const send = screen.getByRole('button', { name: 'Send to the kitchen' });
  expect(screen.getByText("Enter Zomato's order ID.")).toBeTruthy();
  expect(send).toHaveProperty('disabled', true);
  expect(screen.getByText('Paid on the app, which also pays the GST. Its rider collects it.')).toBeTruthy();
  await userEvent.type(screen.getByLabelText("Zomato's order ID"), 'ZOM-5521');
  expect(screen.getByText('Menu prices').parentElement?.textContent).toBe('Menu prices₹180.00');
  await userEvent.click(send);
  expect(await screen.findByText('Went to /restaurant/orders')).toBeTruthy();
  expect(calls.find((c) => c.path === '/partner-orders')?.body).toEqual({ branchId: 'b1', provider: 'ZOMATO', externalRef: 'ZOM-5521', lines: [{ menuItemId: 'dal', addonIds: [], quantity: 1 }] });
  expect(calls.some((c) => c.path === '/orders/quote')).toBe(false);
});

test('another app needs its name', async () => {
  mockApi({ ...shop, 'GET /orders': { data: [] } });
  renderAt(<NewOrder />);
  await userEvent.selectOptions(await screen.findByLabelText('For'), 'APP:OTHER_PARTNER');
  await userEvent.type(screen.getByLabelText("The app's order ID"), 'MP-1');
  expect(screen.getByText('Name the app.')).toBeTruthy();
});

test('a delivery app order is named by the app and its order ID', () => {
  expect(place({ ...order, source: 'SWIGGY', externalRef: 'SW-9', fulfilment: 'TAKEAWAY', tableLabel: undefined })).toBe('Swiggy SW-9');
  expect(place({ ...order, source: 'OTHER_PARTNER', externalRef: 'MP-1', collectedBy: 'magicpin rider', fulfilment: 'TAKEAWAY', tableLabel: undefined })).toBe('magicpin MP-1');
  expect(place(order)).toBe('Table T4');
});
