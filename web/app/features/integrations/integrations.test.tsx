import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, test } from 'vitest';
import type { Schemas } from '~/lib/api';
import { PlatformIntegrations } from '~/features/platform/integrations';
import { admin, boss, branch, mockApi, plan, renderAt } from '~/test-utils';
import { Integrations } from './integrations';

const owner = { ...boss, permissions: [...boss.permissions, 'integration.manage'] };
const waiting: Schemas['Connection'] = { id: 'c1', branchId: 'b1', branchName: 'Indiranagar', provider: 'ZOMATO', outletRef: 'Z-44120', status: 'AWAITING_APPROVAL', adapterInstalled: false, mappedItems: 0, requestedAt: '2026-12-25T07:00:00Z' };
const items = [{ id: 'dal', name: 'Dal', categoryId: 'm', diet: 'VEG', price: 18000, taxCode: 'RESTAURANT_5', variants: [] },
  { id: 'thali', name: 'Thali', categoryId: 'm', diet: 'VEG', price: 20000, taxCode: 'RESTAURANT_5', variants: [{ id: 'full', name: 'Full', price: 25000 }] }];

test('a lower plan is told which plan connects delivery apps', async () => {
  mockApi({ 'GET /me': { data: owner }, 'GET /me/entitlements': plan([], ['integrations.delivery']) });
  renderAt(<Integrations />);
  expect(await screen.findByText(/Connecting delivery apps needs the Pro plan or higher/)).toBeTruthy();
});

test('the page says plainly that Zomato and Swiggy have not approved the platform, and a branch can still ask', async () => {
  let list: Schemas['Connection'][] = [];
  const calls = mockApi({ 'GET /me': { data: owner }, 'GET /me/entitlements': plan(['integrations.delivery']), 'GET /branches': { data: [branch] },
    'GET /integrations': () => ({ data: list }), 'POST /integrations': () => { list = [waiting]; return { status: 201, data: waiting }; } });
  renderAt(<Integrations />);
  expect(await screen.findByText(/they have not approved this platform yet/)).toBeTruthy();
  expect(await screen.findByText('No connections yet.')).toBeTruthy();
  await userEvent.click(screen.getByRole('button', { name: 'Ask to connect a branch' }));
  const dialog = within(screen.getByRole('dialog'));
  await userEvent.type(dialog.getByLabelText("The branch's ID on the app"), 'Z-44120');
  await userEvent.click(dialog.getByRole('button', { name: 'Ask to connect' }));
  const card = within(await screen.findByRole('article', { name: 'Zomato, Indiranagar' }));
  expect(card.getByText(/Waiting for approval/)).toBeTruthy();
  expect(card.getByText('Zomato has not approved the platform yet, so this waits.')).toBeTruthy();
  expect(calls.find((c) => c.method === 'POST')?.body).toEqual({ branchId: 'b1', provider: 'ZOMATO', outletRef: 'Z-44120' });
});

test('app items are matched to dishes and sizes, and the history is listed', async () => {
  const calls = mockApi({ 'GET /me': { data: owner }, 'GET /me/entitlements': plan(['integrations.delivery']), 'GET /branches': { data: [branch] }, 'GET /integrations': { data: [waiting] },
    'GET /integrations/c1/items': { data: [{ externalItemRef: 'z-dal', menuItemId: 'dal', name: 'Dal' }] }, 'GET /menu/items': { data: items },
    'PUT /integrations/c1/items': { data: [] }, 'GET /integrations/c1/log': { data: [{ id: 'l1', operation: 'REQUEST', outcome: 'OK', detail: 'Zomato has not approved the platform yet.', at: '2026-12-25T07:00:00Z' }] },
    'DELETE /integrations/c1': { data: null } });
  renderAt(<Integrations />);
  await userEvent.click(await screen.findByRole('button', { name: 'Match items for Zomato, Indiranagar' }));
  const dialog = within(screen.getByRole('dialog'));
  expect(await dialog.findByDisplayValue('z-dal')).toBeTruthy();
  await userEvent.click(dialog.getByRole('button', { name: 'Add a match' }));
  await userEvent.type(dialog.getByLabelText('App item ID 2'), 'z-thali');
  await userEvent.selectOptions(dialog.getByLabelText('Dish 2'), 'thali');
  await userEvent.selectOptions(dialog.getByLabelText('Size 2'), 'full');
  await userEvent.click(dialog.getByRole('button', { name: 'Save matches' }));
  await expect.poll(() => calls.find((c) => c.method === 'PUT')?.body).toEqual([{ externalItemRef: 'z-dal', menuItemId: 'dal' }, { externalItemRef: 'z-thali', menuItemId: 'thali', variantId: 'full' }]);
  await userEvent.click(await screen.findByRole('button', { name: 'History for Zomato, Indiranagar' }));
  expect(await screen.findByText('Zomato has not approved the platform yet.')).toBeTruthy();
  await userEvent.click(screen.getByRole('button', { name: 'Close' }));
  await userEvent.click(screen.getByRole('button', { name: 'Remove Zomato, Indiranagar' }));
  await userEvent.click(screen.getByRole('button', { name: 'Yes, remove' }));
  await expect.poll(() => calls.some((c) => c.method === 'DELETE')).toBe(true);
});

test('Super Admin sees the requests waiting for an app, and who uses Borzo', async () => {
  mockApi({ 'GET /me': { data: admin }, 'GET /admin/integrations': { data: { connections: [{ restaurantName: 'Spice House', branchName: 'Indiranagar', provider: 'SWIGGY', outletRef: 'S-1', status: 'AWAITING_APPROVAL', requestedAt: '2026-12-25T07:00:00Z' }],
    riders: [{ restaurantName: 'Dosa Point', provider: 'BORZO', mode: 'live', status: 'ACTIVE', connectedAt: '2026-12-24T07:00:00Z' }] } } });
  renderAt(<PlatformIntegrations />);
  expect(await screen.findByRole('cell', { name: 'Swiggy' })).toBeTruthy();
  expect(screen.getByRole('cell', { name: 'Waiting for approval' })).toBeTruthy();
  expect(screen.getByText(/Borzo, live/)).toBeTruthy();
});
