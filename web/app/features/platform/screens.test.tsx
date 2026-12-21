import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, test } from 'vitest';
import { mockApi, renderAt } from '~/test-utils';
import { Overview, Registrations, RestaurantDetail, Restaurants, Settings, SupportQueue } from './screens';

const waiting = { id: 'r1', tenantId: 't1', slug: 'spice-house', status: 'SUBMITTED', restaurantName: 'Spice House', ownerName: 'Asha Rao', city: 'Bengaluru', plan: 'PRO' };

test('the overview points at waiting registrations', async () => {
  mockApi({ 'GET /admin/overview': { data: { activeRestaurants: 12, activeBranches: 15, monthlyRecurring: 598500, inGrace: 1, pendingApprovals: 2 } } });
  renderAt(<Overview />);
  expect(await screen.findByText('2 registrations are waiting for a decision')).toBeTruthy();
  expect(screen.getByText('₹5,985.00')).toBeTruthy();
});
test('rejecting needs a reason, and the list refreshes', async () => {
  let rows = [waiting];
  const calls = mockApi({ 'GET /admin/registrations': () => ({ data: rows }), 'POST /admin/registrations/r1/decision': () => { rows = []; return { data: { ...waiting, status: 'REJECTED' } }; } });
  renderAt(<Registrations />);
  await userEvent.click(await screen.findByRole('button', { name: 'Reject Spice House' }));
  const dialog = within(screen.getByRole('dialog'));
  expect(dialog.getByRole('button', { name: 'Reject' })).toHaveProperty('disabled', true);
  await userEvent.type(dialog.getByLabelText('Reason'), 'FSSAI number is missing');
  await userEvent.click(dialog.getByRole('button', { name: 'Reject' }));
  expect(await screen.findByText('Nothing is waiting for a decision.')).toBeTruthy();
  expect(calls.find((c) => c.method === 'POST')?.body).toEqual({ approve: false, reason: 'FSSAI number is missing' });
});
test('lists load page by page', async () => {
  const row = (n: number) => ({ id: `${n}`, slug: `r-${n}`, name: `Restaurant ${n}`, cuisines: [], status: 'ACTIVE' });
  let page = 0;
  mockApi({ 'GET /admin/restaurants': () => (page++ === 0 ? { data: [row(1)], nextCursor: 'next' } : { data: [row(2)] }) });
  renderAt(<Restaurants />);
  await userEvent.click(await screen.findByRole('button', { name: 'Show more' }));
  expect(await screen.findByText('Restaurant 2')).toBeTruthy();
  expect(screen.getByText('Restaurant 1')).toBeTruthy();
  expect(screen.queryByRole('button', { name: 'Show more' })).toBeNull();
});
test('settings keep their type when saved', async () => {
  const calls = mockApi({ 'GET /admin/feature-flags': { data: [] }, 'GET /admin/settings': { data: [{ key: 'subscription.grace_days', value: 7, description: 'Grace days' }] }, 'PUT /admin/settings/subscription.grace_days': { data: { key: 'subscription.grace_days', value: 10 } } });
  renderAt(<Settings />);
  const box = await screen.findByLabelText('Grace days');
  await userEvent.clear(box); await userEvent.type(box, '10');
  await userEvent.click(screen.getByRole('button', { name: 'Save' }));
  await expect.poll(() => calls.find((c) => c.method === 'PUT')?.body).toEqual({ key: 'subscription.grace_days', value: 10 });
});
test('a feature is switched for one restaurant with a reason', async () => {
  const calls = mockApi({ 'GET /admin/restaurants/r1/entitlements': { data: { plan: 'BASIC', subscriptionStatus: 'ACTIVE', features: [{ feature: 'delivery.own', included: false, lowestPlan: 'PRO' }] } }, 'PUT /admin/restaurants/r1/entitlements': { data: { plan: 'BASIC', subscriptionStatus: 'ACTIVE', features: [] } } });
  renderAt(<RestaurantDetail id="r1" />);
  await userEvent.click(await screen.findByRole('button', { name: 'Turn on delivery.own' }));
  await userEvent.type(screen.getByLabelText('Reason'), 'Pilot customer');
  await userEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Turn on' }));
  await expect.poll(() => calls.find((c) => c.method === 'PUT')?.body).toEqual({ feature: 'delivery.own', granted: true, reason: 'Pilot customer' });
});
test('a support ticket is marked resolved', async () => {
  const calls = mockApi({ 'GET /admin/support-tickets': { data: [{ id: 's1', subject: 'Printer', body: 'Prints twice', status: 'OPEN', restaurantName: 'Spice House', createdAt: '2026-12-20T10:00:00Z' }] }, 'POST /admin/support-tickets/s1/status': { data: {} } });
  renderAt(<SupportQueue />);
  await userEvent.click(await screen.findByRole('button', { name: 'Mark Printer as resolved' }));
  await expect.poll(() => calls.find((c) => c.method === 'POST')?.body).toEqual({ status: 'RESOLVED' });
});
