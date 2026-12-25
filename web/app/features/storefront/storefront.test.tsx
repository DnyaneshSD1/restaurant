import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, expect, test, vi } from 'vitest';
import type { Schemas } from '~/lib/api';
import type { StorefrontData } from '~/lib/server-api';
import { mockApi, order, owner, publicMenu, renderAt } from '~/test-utils';
import { Storefront } from './storefront';

const customer: Schemas['Me'] = { ...owner, permissions: [], experience: { kind: 'CUSTOMER', homeScreen: 'CUSTOMER' } };
const branchA = { id: 'b1', name: 'Indiranagar', line1: '12 MG Road', city: 'Bengaluru', pinCode: '560001', open: true, takeaway: true, delivery: true };
const page: Schemas['PublicRestaurantPage'] = { slug: 'spice', name: 'Spice House', cuisines: ['North Indian'], rating: 4.5, ratingCount: 2, branches: [branchA], payOnline: true };
const review = { id: 'r1', rating: 5, body: 'Lovely dal', authorName: 'Meera', createdAt: '2026-12-20T10:00:00Z' };
const data = (over: Partial<StorefrontData> = {}): StorefrontData => ({ page, menu: publicMenu, reviews: [review], reviewsNext: null, origin: 'https://example.in', ...over });
const quote = { data: { subtotal: 18000, discount: 0, tax: 900, delivery: 0, total: 18900, unavailable: [] } };
beforeEach(() => { vi.stubGlobal('scrollTo', () => {}); });

test('a visitor sees the restaurant, its menu and reviews, and signs in with a code to order', async () => {
  mockApi({ 'GET /me': { status: 401, code: 'UNAUTHENTICATED' }, 'POST /auth/refresh': { status: 401, code: 'UNAUTHENTICATED' } });
  renderAt(<Storefront data={data()} />);
  expect(screen.getByRole('heading', { name: 'Spice House' })).toBeTruthy();
  expect(screen.getByText('4.5 from 2 reviews')).toBeTruthy();
  expect(screen.getByText('Lovely dal')).toBeTruthy();
  expect(screen.getByText('5 out of 5')).toBeTruthy();
  await userEvent.click(screen.getByRole('button', { name: 'Add Dal' }));
  expect(await screen.findByRole('button', { name: 'Send code' })).toBeTruthy();
  expect(screen.queryByRole('button', { name: 'Place order' })).toBeNull();
});

test('a signed-in customer orders for pick-up and goes to the order page', async () => {
  const calls = mockApi({ 'GET /me': { data: customer }, 'POST /orders/quote': quote, 'POST /orders': { status: 201, data: { ...order, id: 'o9', fulfilment: 'TAKEAWAY' } } });
  renderAt(<Storefront data={data()} />, '/restaurant/spice');
  await userEvent.click(screen.getByRole('button', { name: 'Add Dal' }));
  const place = await screen.findByRole('button', { name: 'Place order' });
  await expect.poll(() => (place as HTMLButtonElement).disabled).toBe(false);
  expect(screen.getByText(/You can pay online once the restaurant has your order/)).toBeTruthy();
  await userEvent.click(place);
  expect(await screen.findByText('Went to /orders/o9')).toBeTruthy();
  expect(calls.find((c) => c.method === 'POST' && c.path === '/orders')?.body).toMatchObject({ branchId: 'b1', fulfilment: 'TAKEAWAY', lines: [{ menuItemId: 'dal', quantity: 1 }] });
  expect(calls.find((c) => c.method === 'POST' && c.path === '/orders')?.body).not.toHaveProperty('deliveryAddress');
});

test('delivery needs an address, which can be saved for next time', async () => {
  const calls = mockApi({ 'GET /me': { data: customer }, 'GET /me/addresses': { data: [] }, 'POST /orders/quote': { data: { ...quote.data, delivery: 3000, total: 21900 } },
    'POST /me/addresses': { status: 201, data: { id: 'a1', label: 'Home', address: { line1: '4 Lake View', city: 'Bengaluru', stateCode: '29', pinCode: '560038' } } },
    'POST /orders': { status: 201, data: { ...order, id: 'o7', fulfilment: 'DELIVERY' } } });
  renderAt(<Storefront data={data()} />, '/restaurant/spice');
  await userEvent.click(screen.getByRole('radio', { name: 'Delivery' }));
  await userEvent.click(screen.getByRole('button', { name: 'Add Dal' }));
  expect(await screen.findByText('Choose where to deliver first.')).toBeTruthy();
  expect((screen.getByRole('button', { name: 'Place order' }) as HTMLButtonElement).disabled).toBe(true);
  await userEvent.click(screen.getByRole('button', { name: 'Deliver here' }));
  expect(screen.getByText('Enter the house and street')).toBeTruthy();
  expect((screen.getByLabelText('Mobile number') as HTMLInputElement).value).toBe('9876543210');
  await userEvent.type(screen.getByLabelText('House and street'), '4 Lake View');
  await userEvent.type(screen.getByLabelText('City'), 'Bengaluru');
  await userEvent.type(screen.getByLabelText('PIN code'), '560038');
  await userEvent.click(screen.getByLabelText('Save this address for next time'));
  await userEvent.click(screen.getByRole('button', { name: 'Deliver here' }));
  expect(screen.getByText('Choose the state', { selector: 'p, span' })).toBeTruthy();
  await userEvent.selectOptions(screen.getByLabelText('State'), '29');
  await userEvent.type(screen.getByLabelText('Call it (optional)'), 'Home');
  await userEvent.click(screen.getByRole('button', { name: 'Deliver here' }));
  expect(await screen.findByText('Deliver to Asha Rao, +919876543210')).toBeTruthy();
  const place = screen.getByRole('button', { name: 'Place order' });
  await expect.poll(() => (place as HTMLButtonElement).disabled).toBe(false);
  await userEvent.click(place);
  expect(await screen.findByText('Went to /orders/o7')).toBeTruthy();
  expect(calls.find((c) => c.method === 'POST' && c.path === '/me/addresses')?.body).toEqual({ label: 'Home', address: { line1: '4 Lake View', city: 'Bengaluru', stateCode: '29', pinCode: '560038' } });
  expect(calls.find((c) => c.method === 'POST' && c.path === '/orders')?.body).toMatchObject({ fulfilment: 'DELIVERY', deliveryAddress: { name: 'Asha Rao', phone: '+919876543210', line1: '4 Lake View', pinCode: '560038' } });
});

test('a saved address fills the form', async () => {
  mockApi({ 'GET /me': { data: customer }, 'GET /me/addresses': { data: [{ id: 'a1', label: 'Office', address: { line1: '9 Church St', city: 'Bengaluru', stateCode: '29', pinCode: '560001' } }] }, 'POST /orders/quote': quote });
  renderAt(<Storefront data={data()} />);
  await userEvent.click(screen.getByRole('radio', { name: 'Delivery' }));
  await userEvent.click(screen.getByRole('button', { name: 'Add Dal' }));
  await userEvent.click(await screen.findByRole('radio', { name: /Office/ }));
  expect(screen.queryByLabelText('House and street')).toBeNull();
  await userEvent.click(screen.getByRole('button', { name: 'Deliver here' }));
  expect(await screen.findByText('9 Church St, Bengaluru, 560001')).toBeTruthy();
});

test('a branch that does not deliver offers pick-up only, and a closed restaurant says so', async () => {
  mockApi({ 'GET /me': { data: customer } });
  renderAt(<Storefront data={data({ page: { ...page, branches: [{ ...branchA, delivery: false }] } })} />);
  expect((screen.getByRole('radio', { name: 'Delivery' }) as HTMLInputElement).disabled).toBe(true);
  expect(screen.getByText('This branch does not deliver.')).toBeTruthy();
  mockApi({ 'GET /me': { data: customer } });
  renderAt(<Storefront data={data({ page: { ...page, branches: [{ ...branchA, open: false }] } })} />);
  expect(await screen.findByText(/Spice House is not taking orders right now/)).toBeTruthy();
});

test('choosing another branch loads its menu and empties the cart', async () => {
  const other = { ...branchA, id: 'b2', name: 'Koramangala' };
  const calls = mockApi({ 'GET /me': { data: customer }, 'POST /orders/quote': quote, 'GET /public/restaurants/spice/menu': { data: { ...publicMenu, branchId: 'b2', categories: [{ name: 'Starters', items: [{ ...publicMenu.categories[0]!.items[1]! }] }] } } });
  renderAt(<Storefront data={data({ page: { ...page, branches: [branchA, other] } })} />);
  await userEvent.click(screen.getByRole('button', { name: 'Add Dal' }));
  await userEvent.selectOptions(screen.getByLabelText('Branch'), 'b2');
  expect(await screen.findByRole('heading', { name: 'Starters' })).toBeTruthy();
  expect(calls.some((c) => c.path === '/public/restaurants/spice/menu')).toBe(true);
  expect(within(screen.getByRole('region', { name: 'Your order' })).getByText('Nothing here yet. Add dishes from the menu.')).toBeTruthy();
});

test('more reviews load on request', async () => {
  mockApi({ 'GET /me': { status: 401, code: 'UNAUTHENTICATED' }, 'POST /auth/refresh': { status: 401, code: 'UNAUTHENTICATED' },
    'GET /public/restaurants/spice/reviews': { data: [{ ...review, id: 'r2', body: 'Quick pick-up', authorName: undefined, rating: 3 }] } });
  renderAt(<Storefront data={data({ reviewsNext: 'c1' })} />);
  await userEvent.click(screen.getByRole('button', { name: 'More reviews' }));
  expect(await screen.findByText('Quick pick-up')).toBeTruthy();
  expect(screen.getByText('A customer')).toBeTruthy();
  expect(screen.queryByRole('button', { name: 'More reviews' })).toBeNull();
});
