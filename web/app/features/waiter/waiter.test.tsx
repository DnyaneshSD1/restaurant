import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, test } from 'vitest';
import type { Schemas } from '~/lib/api';
import { branch, mockApi, order, publicMenu, renderAt, waiter } from '~/test-utils';
import { tableState, Waiter } from './waiter';

const table = (label: string, extra: Partial<Schemas['Table']> = {}): Schemas['Table'] => ({ id: `t-${label}`, branchId: 'b1', label, seats: 4, active: true, ...extra });
const at = (label: string, status: Schemas['Order']['status']): Schemas['Order'] => ({ ...order, id: `o-${label}`, tableLabel: label, status, allowedNext: [] });

test('a table shows what it needs most', () => {
  expect(tableState(table('1'), [])).toBe('FREE');
  expect(tableState(table('1', { openSessionId: 's' }), [])).toBe('SEATED');
  expect(tableState(table('1'), [at('1', 'PREPARING')])).toBe('ORDERED');
  expect(tableState(table('1'), [at('1', 'PREPARING'), at('1', 'READY')])).toBe('READY');
  expect(tableState(table('1', { billRequestedAt: '2026-12-20T10:00:00Z' }), [at('1', 'READY')])).toBe('BILL');
});

test('the floor puts my tables first, lists ready food and asks the till for a bill', async () => {
  const calls = mockApi({
    'GET /me': { data: waiter }, 'GET /branches': { data: [branch] }, 'GET /branches/b1/menu': { data: publicMenu },
    'GET /tables': { data: [table('T1'), table('T2', { mine: true })] }, 'GET /orders': { data: [at('T1', 'READY')] }, 'POST /orders/o-T1/bill-request': { data: null },
  });
  renderAt(<Waiter />);
  const tiles = await screen.findAllByRole('button', { name: /T\d/ });
  expect(tiles.map((t) => t.textContent)).toEqual([expect.stringContaining('T2'), expect.stringContaining('T1')]);
  expect(screen.getByText('Yours')).toBeTruthy();
  expect(within(screen.getByRole('region', { name: /Ready to serve/ })).getByText('Table T1')).toBeTruthy();
  await userEvent.click(screen.getByRole('button', { name: /T1.*Food ready/ }));
  const dialog = within(screen.getByRole('dialog'));
  expect(dialog.getByRole('link', { name: 'New order for T1' }).getAttribute('href')).toBe('/restaurant/orders/new?table=t-T1');
  await userEvent.click(dialog.getByRole('button', { name: 'Ask the till for the bill' }));
  expect(await dialog.findByText('The till has been told.')).toBeTruthy();
  expect(calls.some((c) => c.path === '/orders/o-T1/bill-request')).toBe(true);
});

test('menu search shows price, diet and whether a dish is available', async () => {
  mockApi({ 'GET /me': { data: waiter }, 'GET /branches': { data: [branch] }, 'GET /branches/b1/menu': { data: publicMenu }, 'GET /tables': { data: [] }, 'GET /orders': { data: [] } });
  renderAt(<Waiter />);
  await userEvent.type(await screen.findByLabelText('Dish name'), 'fi');
  expect(await screen.findByText('Not available now')).toBeTruthy();
  expect(screen.getByText('Non-veg')).toBeTruthy();
  await userEvent.clear(screen.getByLabelText('Dish name'));
  await userEvent.type(screen.getByLabelText('Dish name'), 'pizza');
  expect(screen.getByText('No dish matches “pizza”.')).toBeTruthy();
});
