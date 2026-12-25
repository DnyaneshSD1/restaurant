import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, test } from 'vitest';
import { mockApi, renderAt } from '~/test-utils';
import { Addresses } from './addresses';
import { MyOrders } from './my-orders';

test('a customer keeps, adds and deletes addresses', async () => {
  let rows = [{ id: 'a1', label: 'Home', address: { line1: '4 Lake View', city: 'Bengaluru', stateCode: '29', pinCode: '560038' } }];
  const calls = mockApi({
    'GET /me/addresses': () => ({ data: rows }),
    'POST /me/addresses': (c) => { rows = [...rows, { ...(c.body as Omit<typeof rows[0], 'id'>), id: 'a2' }]; return { status: 201, data: rows[1] }; },
    'DELETE /me/addresses/a1': () => { rows = rows.filter((r) => r.id !== 'a1'); return { data: null }; },
  });
  renderAt(<Addresses />);
  expect(await screen.findByText('4 Lake View, Bengaluru, 560038')).toBeTruthy();
  await userEvent.click(screen.getByRole('button', { name: 'Save address' }));
  expect(screen.getByText('Enter the house and street')).toBeTruthy();
  expect(calls.some((c) => c.method === 'POST')).toBe(false);
  await userEvent.type(screen.getByLabelText('House and street'), '9 Church St');
  await userEvent.type(screen.getByLabelText('City'), 'Bengaluru');
  await userEvent.selectOptions(screen.getByLabelText('State'), '29');
  await userEvent.type(screen.getByLabelText('PIN code'), '560001');
  await userEvent.click(screen.getByRole('button', { name: 'Save address' }));
  expect(await screen.findByText('9 Church St, Bengaluru, 560001')).toBeTruthy();
  expect(calls.find((c) => c.method === 'POST')?.body).toEqual({ address: { line1: '9 Church St', city: 'Bengaluru', stateCode: '29', pinCode: '560001' } });
  await userEvent.click(screen.getByRole('button', { name: 'Delete Home' }));
  await expect.poll(() => screen.queryByText('4 Lake View, Bengaluru, 560038')).toBeNull();
});

test('order history spans restaurants and links to each order', async () => {
  mockApi({ 'GET /me/orders': { data: [
    { id: 'o2', number: 'B-1', status: 'COMPLETED', fulfilment: 'TAKEAWAY', total: 16800, createdAt: '2026-12-25T06:00:00Z', restaurantName: 'Dosa Point', slug: 'dosa', branchName: 'Koramangala', reviewed: false, items: 2 },
    { id: 'o1', number: 'A-1', status: 'PREPARING', fulfilment: 'DELIVERY', total: 13500, createdAt: '2026-12-24T06:00:00Z', restaurantName: 'Spice House', slug: 'spice', branchName: 'Indiranagar', reviewed: false, items: 1 },
  ] } });
  renderAt(<MyOrders />);
  const dosa = await screen.findByRole('link', { name: /Dosa Point/ });
  expect(dosa.getAttribute('href')).toBe('/orders/o2');
  expect(dosa.textContent).toContain('Add a review');
  expect(screen.getByRole('link', { name: /Spice House/ }).textContent).toContain('Being prepared');
});
