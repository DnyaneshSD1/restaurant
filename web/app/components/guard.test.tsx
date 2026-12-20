import { screen } from '@testing-library/react';
import { expect, test } from 'vitest';
import { mockApi, owner, renderAt } from '~/test-utils';
import { Guard } from './guard';

test('signed-out people go to sign-in and come back afterwards', async () => {
  mockApi({ 'GET /me': { status: 401, code: 'UNAUTHENTICATED' }, 'POST /auth/refresh': { status: 401, code: 'UNAUTHENTICATED' } });
  renderAt(<Guard>{() => <p>Secret</p>}</Guard>, '/super-admin/dashboard');
  expect(await screen.findByText('Went to /login?next=%2Fsuper-admin%2Fdashboard')).toBeTruthy();
});
test('an owner cannot open the Super Admin portal', async () => {
  mockApi({ 'GET /me': { data: owner } });
  renderAt(<Guard allow={['PLATFORM']}>{() => <p>Secret</p>}</Guard>, '/super-admin/dashboard');
  expect(await screen.findByText('Went to /restaurant/dashboard')).toBeTruthy();
  expect(screen.queryByText('Secret')).toBeNull();
});
test('an outage is not mistaken for being signed out', async () => {
  mockApi({ 'GET /me': { status: 500, code: 'INTERNAL_ERROR', message: 'Something went wrong on our side.' } });
  renderAt(<Guard>{() => <p>Secret</p>}</Guard>);
  expect((await screen.findByRole('alert')).textContent).toBe('Something went wrong on our side.');
});
