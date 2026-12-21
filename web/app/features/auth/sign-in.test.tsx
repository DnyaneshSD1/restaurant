import { screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, test } from 'vitest';
import { mockApi, renderAt } from '~/test-utils';
import { SignIn } from './sign-in';

const portal = { kind: 'STAFF', tenantId: 't1', restaurantName: 'Spice House', role: 'Owner', homeScreen: 'PORTAL' };
const signedIn = { data: { next: 'SIGNED_IN', experience: portal } };

test('a wrong number is caught before anything is sent', async () => {
  const calls = mockApi({});
  renderAt(<SignIn />);
  await userEvent.type(screen.getByLabelText('Mobile number'), '12345');
  await userEvent.click(screen.getByRole('button', { name: 'Send code' }));
  expect(await screen.findByText('Enter a 10-digit Indian mobile number')).toBeTruthy();
  expect(calls).toHaveLength(0);
});

test('a code signs a customer in', async () => {
  const calls = mockApi({ 'POST /auth/codes': { data: { expiresInSeconds: 300, resendInSeconds: 30 } }, 'POST /auth/codes/verify': { data: { next: 'SIGNED_IN', experience: { kind: 'CUSTOMER', homeScreen: 'CUSTOMER' } } } });
  renderAt(<SignIn />);
  await userEvent.type(screen.getByLabelText('Mobile number'), '98765 43210');
  await userEvent.click(screen.getByRole('button', { name: 'Send code' }));
  const again = await screen.findByRole('button', { name: /Send again in/ });
  expect(again).toHaveProperty('disabled', true);
  await userEvent.type(screen.getByLabelText('Code'), '123456');
  await userEvent.click(screen.getByRole('button', { name: 'Continue' }));
  expect(await screen.findByText('Went to /account')).toBeTruthy();
  expect(calls[1]?.body).toEqual({ phone: '+919876543210', code: '123456' });
});

test('an owner with two-step sign-in is asked for a code', async () => {
  const calls = mockApi({ 'POST /auth/email': { data: { next: 'MFA', mfaChallengeId: 'c1' } }, 'POST /auth/mfa': signedIn });
  renderAt(<SignIn only="email" next="/account" />);
  await userEvent.type(screen.getByLabelText('Email'), 'asha@example.com');
  await userEvent.type(screen.getByLabelText('Password'), 'a long sentence');
  await userEvent.click(screen.getByRole('button', { name: 'Sign in' }));
  await userEvent.type(await screen.findByLabelText('Authenticator code'), '654321');
  await userEvent.click(screen.getByRole('button', { name: 'Continue' }));
  expect(await screen.findByText('Went to /account')).toBeTruthy();
  expect(calls[1]?.body).toEqual({ challengeId: 'c1', code: '654321' });
});

test('staff never see a role choice, only the result of their job', async () => {
  mockApi({ 'POST /auth/staff': { data: { next: 'SIGNED_IN', experience: { ...portal, role: 'Waiter', homeScreen: 'WAITER' } } } });
  renderAt(<SignIn />);
  await userEvent.click(screen.getByRole('button', { name: 'Staff password' }));
  await userEvent.type(screen.getByLabelText('Mobile number'), '9876543210');
  await userEvent.type(screen.getByLabelText('Password'), 'a long sentence');
  await userEvent.click(screen.getByRole('button', { name: 'Sign in' }));
  expect(await screen.findByText('Went to /restaurant/orders')).toBeTruthy();
});

test('a person with two places to go chooses, and only real ones are listed', async () => {
  const calls = mockApi({ 'POST /auth/email': { data: { next: 'CHOOSE_EXPERIENCE', experiences: [portal, { kind: 'CUSTOMER', homeScreen: 'CUSTOMER' }] } }, 'POST /auth/experience': signedIn });
  renderAt(<SignIn only="email" />);
  await userEvent.type(screen.getByLabelText('Email'), 'asha@example.com');
  await userEvent.type(screen.getByLabelText('Password'), 'x');
  await userEvent.click(screen.getByRole('button', { name: 'Sign in' }));
  await userEvent.click(await screen.findByRole('button', { name: /Spice House/ }));
  expect(await screen.findByText('Went to /restaurant/dashboard')).toBeTruthy();
  expect(calls[1]?.body).toEqual({ kind: 'STAFF', tenantId: 't1' });
});

test('the server’s refusal is shown and the form still works', async () => {
  mockApi({ 'POST /auth/email': { status: 401, code: 'UNAUTHENTICATED', message: 'That email and password do not match.' } });
  renderAt(<SignIn only="email" />);
  await userEvent.type(screen.getByLabelText('Email'), 'asha@example.com');
  await userEvent.type(screen.getByLabelText('Password'), 'wrong');
  await userEvent.click(screen.getByRole('button', { name: 'Sign in' }));
  expect((await screen.findByRole('alert')).textContent).toBe('That email and password do not match.');
  await waitFor(() => expect(screen.getByRole('button', { name: 'Sign in' })).toHaveProperty('disabled', false));
});
