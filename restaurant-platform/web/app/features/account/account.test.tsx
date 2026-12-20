import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, test } from 'vitest';
import { admin, mockApi, owner, renderAt } from '~/test-utils';
import { Account } from './account';
import { RestaurantOverview } from '~/features/restaurant/overview';

const base = {
  'GET /me/sessions': { data: [{ id: 's1', deviceName: 'Chrome on Windows', createdAt: '2026-12-20T10:00:00Z', current: true }, { id: 's2', deviceName: 'Pixel 9', createdAt: '2026-12-19T10:00:00Z', current: false }] },
  'GET /me/consents': { data: [{ purpose: 'OFFERS', noticeVersion: '2026-12', granted: false }] },
};
test('another device can be signed out, but not this one', async () => {
  const calls = mockApi({ ...base, 'DELETE /me/sessions/s2': {} });
  renderAt(<Account me={owner} />);
  expect(await screen.findByText('This device')).toBeTruthy();
  await userEvent.click(screen.getByRole('button', { name: 'Sign out Pixel 9' }));
  await expect.poll(() => calls.some((c) => c.method === 'DELETE')).toBe(true);
});
test('erasing asks first, and a refusal is explained', async () => {
  const calls = mockApi({ ...base, 'DELETE /me': { status: 409, code: 'CONFLICT', message: 'You are the only owner of Spice House. Close it or add another owner first.' } });
  renderAt(<Account me={owner} />);
  await userEvent.click(screen.getByRole('button', { name: 'Erase my account' }));
  expect(calls.some((c) => c.method === 'DELETE')).toBe(false);
  await userEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Erase for good' }));
  expect(await screen.findByText(/only owner of Spice House/)).toBeTruthy();
});
test('setting up two-step sign-in ends with recovery codes', async () => {
  mockApi({ ...base, 'POST /me/mfa': { data: { secret: 'JBSWY3DPEHPK3PXP', otpauthUri: 'otpauth://totp/x?secret=JBSWY3DPEHPK3PXP' } }, 'POST /me/mfa/confirm': { data: { codes: ['aaaa-bbbb', 'cccc-dddd'] } }, 'GET /me': { data: owner } });
  renderAt(<Account me={owner} />);
  await userEvent.click(screen.getByRole('button', { name: 'Set up' }));
  await userEvent.type(await screen.findByLabelText('6-digit code'), '123456');
  await userEvent.click(screen.getByRole('button', { name: 'Turn on' }));
  expect(await screen.findByText('aaaa-bbbb')).toBeTruthy();
});
test('Super Admin cannot turn two-step sign-in off', async () => {
  mockApi(base);
  renderAt(<Account me={admin} />);
  expect(screen.getByText('Two-step sign-in is on.')).toBeTruthy();
  expect(screen.queryByRole('button', { name: 'Turn off' })).toBeNull();
});
test('locked features name the plan that opens them', async () => {
  const f = (feature: string, included: boolean, lowestPlan: string) => ({ feature, included, lowestPlan });
  mockApi({ 'GET /me/entitlements': { data: { plan: 'BASIC', subscriptionStatus: 'GRACE', features: [f('menu.core', true, 'BASIC'), f('inventory.stock', false, 'PRO')] } } });
  renderAt(<RestaurantOverview me={owner} />);
  expect(await screen.findByText('Locked. Needs Pro')).toBeTruthy();
  expect(screen.getByRole('alert').textContent).toMatch(/last payment did not go through/);
});
