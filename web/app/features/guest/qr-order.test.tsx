import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, expect, test, vi } from 'vitest';
import { mockApi, order, owner, publicMenu, renderAt } from '~/test-utils';
import { QrOrder } from './qr-order';

const guest = { ...owner, permissions: [], experience: { kind: 'CUSTOMER', homeScreen: 'CUSTOMER' } };
const greeting = { restaurantName: 'Spice House', branchName: 'Indiranagar', signInRequired: true, branches: [{ id: 'b1', name: 'Indiranagar' }] };
const visit = { sessionId: 's1', branchId: 'b1', tableLabel: 'T4', menu: publicMenu };
const mine = { ...order, allowedNext: ['CANCELLED'] };
beforeEach(() => { sessionStorage.clear(); vi.stubGlobal('scrollTo', () => {}); });

test('the phone number comes before the menu', async () => {
  const calls = mockApi({ 'GET /qr/abc': { data: greeting }, 'GET /me': { status: 401, code: 'UNAUTHENTICATED' }, 'POST /auth/refresh': { status: 401, code: 'UNAUTHENTICATED' } });
  renderAt(<QrOrder publicId="abc" />);
  expect(await screen.findByRole('button', { name: 'Send code' })).toBeTruthy();
  expect(screen.getByRole('heading', { name: 'Spice House' })).toBeTruthy();
  expect(screen.queryByText('Dal')).toBeNull();
  expect(calls.some((c) => c.path.endsWith('/sessions'))).toBe(false);
});
test('a guest orders, follows the order and takes it back', async () => {
  let status = 'CREATED';
  const calls = mockApi({
    'GET /qr/abc': { data: greeting }, 'GET /me': { data: guest }, 'POST /qr/abc/sessions': { status: 201, data: visit }, 'POST /orders/quote': { data: { subtotal: 18000, discount: 0, tax: 900, delivery: 0, total: 18900, unavailable: [] } },
    'POST /orders': { status: 201, data: mine }, 'GET /orders/o1': () => ({ data: { ...mine, status, allowedNext: status === 'CREATED' ? ['CANCELLED'] : [] } }), 'POST /orders/o1/transitions': () => { status = 'CANCELLED'; return { data: mine }; },
  });
  renderAt(<QrOrder publicId="abc" />);
  expect(await screen.findByText('You are at table T4')).toBeTruthy();
  await userEvent.click(screen.getByRole('button', { name: 'Add Dal' }));
  await userEvent.click(screen.getByRole('button', { name: 'Add note for Dal' }));
  await userEvent.type(screen.getByLabelText('For the kitchen'), 'Less spicy');
  await userEvent.click(screen.getByRole('button', { name: 'Save' }));
  const place = screen.getByRole('button', { name: 'Place order' });
  await expect.poll(() => (place as HTMLButtonElement).disabled).toBe(false);
  await userEvent.click(place);
  expect(await screen.findByText('Sent. Waiting for the restaurant')).toBeTruthy();
  expect(calls.find((c) => c.method === 'POST' && c.path === '/orders')?.body).toMatchObject({ tableSessionId: 's1', fulfilment: 'DINE_IN', lines: [{ instructions: 'Less spicy' }] });
  await userEvent.click(screen.getByRole('button', { name: 'Cancel this order' }));
  expect(await screen.findByText('Cancelled')).toBeTruthy();
});
test('a code for the whole restaurant asks for the branch', async () => {
  const calls = mockApi({ 'GET /qr/abc': { data: { ...greeting, branchName: undefined, branches: [...greeting.branches, { id: 'b2', name: 'Koramangala' }] } }, 'GET /me': { data: guest }, 'POST /qr/abc/sessions': { status: 201, data: { branchId: 'b2', menu: publicMenu } } });
  renderAt(<QrOrder publicId="abc" />);
  await userEvent.selectOptions(await screen.findByLabelText('Which branch are you at?'), 'b2');
  expect(await screen.findByText('Order to take away')).toBeTruthy();
  expect(calls.find((c) => c.path.endsWith('/sessions'))?.body).toEqual({ branchId: 'b2' });
});
test('a replaced code, a closed restaurant and a work account are explained', async () => {
  mockApi({ 'GET /qr/old': { status: 404, code: 'NOT_FOUND', message: 'This QR code is no longer in use. Please ask the staff for help.' } });
  renderAt(<QrOrder publicId="old" />);
  expect((await screen.findByRole('alert')).textContent).toContain('no longer in use');
  mockApi({ 'GET /qr/shut': { data: { ...greeting, branches: [] } } });
  renderAt(<QrOrder publicId="shut" />);
  expect(await screen.findByText(/We are closed right now/)).toBeTruthy();
  mockApi({ 'GET /qr/abc': { data: greeting }, 'GET /me': { data: owner } });
  renderAt(<QrOrder publicId="abc" />);
  expect(await screen.findByText(/signed in to your work account/)).toBeTruthy();
});
