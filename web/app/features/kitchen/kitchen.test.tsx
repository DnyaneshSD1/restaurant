import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, test } from 'vitest';
import type { Schemas } from '~/lib/api';
import { branch, chef, mockApi, renderAt } from '~/test-utils';
import { Kitchen } from './kitchen';

const line = (id: string, name: string, prep: Schemas['OrderLine']['prep'] = 'WAITING'): Schemas['OrderLine'] => ({ id, name, quantity: 1, unitPrice: 10000, lineTotal: 10000, choices: [], prep });
const ticket = (n: number, status: Schemas['KitchenTicket']['status'], allowedNext: string[], lines: Schemas['OrderLine'][], priority = 0): Schemas['KitchenTicket'] =>
  ({ orderId: `o${n}`, number: `A-${n}`, place: `Table ${n}`, fulfilment: 'DINE_IN', status, priority, placedAt: new Date().toISOString(), version: 2, allowedNext, lines });

test('tickets sit in columns, and the cook moves orders and dishes along', async () => {
  let tickets = [ticket(1, 'CONFIRMED', ['ACCEPTED', 'REJECTED'], [line('a', 'Dal')], 1), ticket(2, 'PREPARING', ['READY'], [line('b', 'Naan')]), ticket(3, 'READY', [], [line('c', 'Rice', 'PREPARED')])];
  const calls = mockApi({
    'GET /me': { data: chef }, 'GET /branches': { data: [branch] }, 'GET /kitchen/tickets': () => ({ data: tickets }),
    'POST /orders/o1/transitions': () => { tickets = tickets.map((t) => (t.orderId === 'o1' ? { ...t, status: 'ACCEPTED', allowedNext: ['PREPARING'], version: 3 } : t)); return { data: {} }; },
    'POST /kitchen/lines/b/prep': { data: {} },
  });
  renderAt(<Kitchen />);
  const fresh = within(await screen.findByRole('region', { name: 'New' }));
  expect(fresh.getByRole('article', { name: 'A-1, Table 1, New, rush' })).toBeTruthy();
  expect(within(screen.getByRole('region', { name: 'Ready to serve' })).getByText('Table 3')).toBeTruthy();
  await userEvent.click(fresh.getByRole('button', { name: 'Accept' }));
  expect(await within(screen.getByRole('region', { name: 'Cooking' })).findByRole('article', { name: /A-1, Table 1, Accepted/ })).toBeTruthy();
  expect(calls.find((c) => c.path === '/orders/o1/transitions')?.body).toEqual({ to: 'ACCEPTED', version: 2 });
  await userEvent.click(screen.getByRole('button', { name: '1 Naan: start' }));
  expect(calls.find((c) => c.path === '/kitchen/lines/b/prep')?.body).toEqual({ prep: 'PREPARING' });
  expect(screen.getByText(/Live updates are reconnecting/)).toBeTruthy();
});

test('rejecting asks for a reason first', async () => {
  const calls = mockApi({ 'GET /me': { data: chef }, 'GET /branches': { data: [branch] }, 'GET /kitchen/tickets': { data: [ticket(1, 'CONFIRMED', ['ACCEPTED', 'REJECTED'], [line('a', 'Dal')])] }, 'POST /orders/o1/transitions': { data: {} } });
  renderAt(<Kitchen />);
  await userEvent.click(await screen.findByRole('button', { name: 'Reject' }));
  const dialog = within(screen.getByRole('dialog'));
  await userEvent.type(dialog.getByLabelText('Reason'), 'Out of lentils');
  await userEvent.click(dialog.getByRole('button', { name: 'Reject order' }));
  await expect.poll(() => calls.find((c) => c.path === '/orders/o1/transitions')?.body).toEqual({ to: 'REJECTED', reason: 'Out of lentils', version: 2 });
});

test('an empty kitchen says what to expect', async () => {
  mockApi({ 'GET /me': { data: chef }, 'GET /branches': { data: [branch] }, 'GET /kitchen/tickets': { data: [] } });
  renderAt(<Kitchen />);
  expect(await screen.findByText(/No new orders/)).toBeTruthy();
});
