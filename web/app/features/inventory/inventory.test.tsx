import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, test } from 'vitest';
import type { Schemas } from '~/lib/api';
import { amount, toQuantity } from '~/lib/stock';
import { boss, branch, mockApi, plan, renderAt } from '~/test-utils';
import { Inventory } from './inventory';

const paneer: Schemas['Stock'] = { ingredientId: 'p', name: 'Paneer', unit: 'g', quantity: 1250, reorderLevel: 2000, value: 40000, unitCost: 0.32, low: true };
const oil: Schemas['Stock'] = { ingredientId: 'o', name: 'Oil', unit: 'ml', quantity: -50, value: 0, unitCost: 0, low: false };
const base = { 'GET /me': { data: boss }, 'GET /branches': { data: [branch] }, 'GET /me/entitlements': plan(['inventory.stock', 'inventory.alerts', 'inventory.reports']),
  'GET /inventory/alerts': { data: { low: [{ branchId: 'b1', branchName: 'Indiranagar', ingredientId: 'p', name: 'Paneer', unit: 'g', quantity: 1250, reorderLevel: 2000 }], expiring: [] } },
  'GET /ingredients': { data: [{ id: 'p', name: 'Paneer', baseUnit: 'g' }, { id: 'o', name: 'Oil', baseUnit: 'ml' }] } };

test('quantities read the way a cook says them', () => {
  expect([amount(1250, 'g'), amount(500, 'ml'), amount(1, 'pc'), amount(24, 'pc'), amount(-1500, 'ml')]).toEqual(['1.25 kg', '500 ml', '1 piece', '24 pieces', '-1.5 l']);
  expect([toQuantity('1.5'), toQuantity('1,000'), toQuantity('1.2345'), toQuantity('abc')]).toEqual([1.5, 1000, null, null]);
});

test('stock shows value, low items and negative counts, and waste needs a reason', async () => {
  const calls = mockApi({ ...base, 'GET /branches/b1/stock': { data: [paneer, oil] }, 'POST /stock-movements': { status: 201, data: {} } });
  renderAt(<Inventory />);
  expect(await screen.findByText('Worth ₹400.00 at cost')).toBeTruthy();
  expect(screen.getByText('1.25 kg')).toBeTruthy();
  expect(screen.getByText('-50 ml')).toBeTruthy();
  expect(within(await screen.findByRole('region', { name: 'Needs attention' })).getByRole('listitem').textContent).toBe('Paneer is low: 1.25 kg left, reorder at 2 kg');
  await userEvent.click(screen.getByRole('button', { name: 'Record waste of Paneer' }));
  const dialog = within(screen.getByRole('dialog'));
  await userEvent.type(dialog.getByLabelText('How much was thrown away'), '0.2');
  await userEvent.selectOptions(dialog.getByLabelText('Unit'), 'kg');
  expect(dialog.getByRole('button', { name: 'Save' })).toHaveProperty('disabled', true);
  await userEvent.type(dialog.getByLabelText('Reason'), 'Spoiled');
  await userEvent.click(dialog.getByRole('button', { name: 'Save' }));
  await expect.poll(() => calls.find((c) => c.path === '/stock-movements')?.body).toEqual({ branchId: 'b1', ingredientId: 'p', kind: 'WASTE', unit: 'kg', reason: 'Spoiled', quantity: 0.2 });
  expect(calls.find((c) => c.path === '/stock-movements')?.headers.get('Idempotency-Key')).toBeTruthy();
});

test('a count that is short is sent as a negative correction', async () => {
  const calls = mockApi({ ...base, 'GET /branches/b1/stock': { data: [paneer] }, 'POST /stock-movements': { status: 201, data: {} } });
  renderAt(<Inventory />);
  await userEvent.click(await screen.findByRole('button', { name: 'Correct the count of Paneer' }));
  const dialog = within(screen.getByRole('dialog'));
  await userEvent.type(dialog.getByLabelText('By how much'), '250');
  await userEvent.type(dialog.getByLabelText('Reason'), 'Weekly count');
  await userEvent.click(dialog.getByRole('button', { name: 'Save' }));
  await expect.poll(() => (calls.find((c) => c.path === '/stock-movements')?.body as { quantity: number })?.quantity).toBe(-250);
});

test('a recipe per size is saved in the units typed', async () => {
  const dish = { id: 'm', categoryId: 'c', name: 'Paneer Tikka', diet: 'VEG', allergens: [], price: 24000, taxCode: 'RESTAURANT_5', visible: true, variants: [{ id: 'full', name: 'Full', price: 24000 }], addonGroups: [], version: 0 };
  const calls = mockApi({ ...base, 'GET /menu/items': { data: [dish] }, 'GET /menu/items/m/recipe': { data: [{ lines: [{ ingredientId: 'p', name: 'Paneer', quantity: 100, unit: 'g' }] }] }, 'PUT /menu/items/m/recipe': (c) => ({ data: c.body }) });
  renderAt(<Inventory />);
  await userEvent.click(await screen.findByRole('tab', { name: 'Recipes' }));
  await userEvent.selectOptions(await screen.findByLabelText('Dish'), 'm');
  const full = within(await screen.findByRole('region', { name: 'Recipe: Full' }));
  expect(full.getByText('Uses the dish’s recipe.')).toBeTruthy();
  expect(within(screen.getByRole('region', { name: 'Recipe: Every size without its own' })).getByDisplayValue('100')).toBeTruthy();
  await userEvent.click(full.getByRole('button', { name: 'Add an ingredient' }));
  await userEvent.selectOptions(full.getByLabelText('Ingredient'), 'p');
  await userEvent.type(full.getByLabelText('Amount'), '0.2');
  await userEvent.selectOptions(full.getByLabelText('Unit'), 'kg');
  await userEvent.click(full.getByRole('button', { name: 'Save recipe for full' }));
  await expect.poll(() => calls.find((c) => c.method === 'PUT')?.body).toEqual({ variantId: 'full', lines: [{ ingredientId: 'p', quantity: 0.2, unit: 'kg' }] });
});

test('the report adds up the period and refuses an end before the start', async () => {
  mockApi({ ...base, 'GET /branches/b1/stock': { data: [] },
    'GET /inventory/report': { data: { from: '2026-12-15', to: '2026-12-21', usedValue: 12000, wastedValue: 2000, receivedValue: 40000, stockValue: 66000,
      rows: [{ ingredientId: 'p', name: 'Paneer', unit: 'g', opening: 1000, received: 1000, used: 300, wasted: 50, adjusted: 0, transferred: 0, closing: 1650 }] } } });
  renderAt(<Inventory />);
  await userEvent.click(await screen.findByRole('tab', { name: 'Report' }));
  expect(await screen.findByText('₹660.00')).toBeTruthy();
  const row = within(screen.getByRole('row', { name: /Paneer/ }));
  expect(row.getByText('1.65 kg')).toBeTruthy();
  await userEvent.clear(screen.getByLabelText('From'));
  await userEvent.type(screen.getByLabelText('From'), '2027-01-01');
  expect(await screen.findByText('The end comes before the start.')).toBeTruthy();
});

test('on Basic the screen says which plan includes stock', async () => {
  mockApi({ 'GET /me': { data: boss }, 'GET /branches': { data: [branch] }, 'GET /me/entitlements': plan([], ['inventory.stock']) });
  renderAt(<Inventory />);
  expect(await screen.findByText('Stock and recipes needs the Pro plan or higher.')).toBeTruthy();
});
