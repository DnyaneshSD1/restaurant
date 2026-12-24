import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, test } from 'vitest';
import type { Schemas } from '~/lib/api';
import { boss, branch, mockApi, plan, renderAt, rider } from '~/test-utils';
import { Deliveries, mapLink } from './deliveries';

const address = { name: 'Asha Rao', phone: '+919876500001', line1: '4 Lake View Road', city: 'Bengaluru', pinCode: '560038' };
const delivery: Schemas['Delivery'] = { id: 'o1', orderId: 'o1', number: '261221-4', status: 'READY', zone: 'Near', customerName: 'Asha Rao', phone: '+919876500001', address, landmark: 'Near the temple',
  items: [{ name: 'Dal', quantity: 2 }], total: 21900, cashToCollect: 21900, version: 3, allowedNext: ['OUT_FOR_DELIVERY'], promisedAt: '2026-12-21T10:30:00Z' };
const partners = { data: [{ id: 'pt1', name: 'Ravi on bike', active: true, membershipId: 'm1' }, { id: 'pt2', name: 'Off', active: false, provider: 'Porter' }] };

test('the map link searches for the full address', () => {
  expect(mapLink(address)).toBe('https://www.google.com/maps/search/?api=1&query=4%20Lake%20View%20Road%2C%20Bengaluru%2C%20560038');
});

test('dispatch assigns a rider, and only active partners are offered', async () => {
  const calls = mockApi({ 'GET /me': { data: boss }, 'GET /branches': { data: [branch] }, 'GET /me/entitlements': plan(['delivery.own']), 'GET /deliveries': { data: [delivery] },
    'GET /delivery-partners': partners, 'PUT /orders/o1/delivery': { data: { ...delivery, partnerId: 'pt1', partnerName: 'Ravi on bike' } } });
  renderAt(<Deliveries />);
  const card = within(await screen.findByRole('article', { name: 'Delivery 261221-4, Ready' }));
  expect(card.getByText('Collect ₹219.00')).toBeTruthy();
  expect(card.getByText('Landmark: Near the temple')).toBeTruthy();
  expect(card.getByRole('link', { name: 'Call Asha Rao' }).getAttribute('href')).toBe('tel:+919876500001');
  expect(await card.findByRole('option', { name: 'Ravi on bike' })).toBeTruthy();
  expect(card.queryByRole('option', { name: 'Off' })).toBeNull();
  expect(card.queryByRole('button', { name: /Picked up/ })).toBeNull(); // nobody to carry it yet
  await userEvent.selectOptions(card.getByLabelText('Delivered by'), 'pt1');
  await userEvent.click(card.getByRole('button', { name: 'Assign delivery 261221-4' }));
  await expect.poll(() => calls.find((c) => c.method === 'PUT')?.body).toEqual({ partnerId: 'pt1' });
});

test('a rider sees only their own deliveries and marks them picked up', async () => {
  const calls = mockApi({ 'GET /me': { data: rider }, 'GET /me/entitlements': plan(['delivery.own']), 'GET /deliveries/mine': { data: [delivery] }, 'GET /delivery-partners': { status: 403, code: 'FORBIDDEN', message: 'No' },
    'POST /orders/o1/transitions': { data: {} } });
  renderAt(<Deliveries />);
  expect(await screen.findByRole('heading', { name: 'My deliveries' })).toBeTruthy();
  expect(screen.queryByLabelText('Delivered by')).toBeNull();
  await userEvent.click(await screen.findByRole('button', { name: 'Picked up: delivery 261221-4' }));
  await expect.poll(() => calls.find((c) => c.path === '/orders/o1/transitions')?.body).toEqual({ to: 'OUT_FOR_DELIVERY', version: 3 });
});

test('a zone needs PIN codes, a fee and a time', async () => {
  const calls = mockApi({ 'GET /me': { data: boss }, 'GET /branches': { data: [branch] }, 'GET /me/entitlements': plan(['delivery.own']), 'GET /deliveries': { data: [] },
    'GET /delivery-zones': { data: [] }, 'POST /delivery-zones': { status: 201, data: {} } });
  renderAt(<Deliveries />);
  await userEvent.click(await screen.findByRole('tab', { name: 'Zones' }));
  await userEvent.click(await screen.findByRole('button', { name: 'Add a zone' }));
  const dialog = within(screen.getByRole('dialog'));
  await userEvent.type(dialog.getByLabelText('Name'), 'Near');
  await userEvent.type(dialog.getByLabelText('PIN codes'), '560038, 56008');
  expect(dialog.getByText('Enter 6-digit PIN codes.')).toBeTruthy();
  await userEvent.type(dialog.getByLabelText('PIN codes'), '0');
  await userEvent.type(dialog.getByLabelText('Fee, ₹'), '30');
  await userEvent.type(dialog.getByLabelText('Minimum order, ₹'), '150');
  await userEvent.click(dialog.getByRole('button', { name: 'Save' }));
  await expect.poll(() => calls.find((c) => c.method === 'POST')?.body).toEqual({ branchId: 'b1', name: 'Near', pinCodes: ['560038', '560080'], fee: 3000, minimumOrder: 15000, etaMinutes: 30, active: true });
});
