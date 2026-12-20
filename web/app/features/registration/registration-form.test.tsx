import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, test, vi } from 'vitest';
import { ApiError } from '~/lib/api';
import { renderAt } from '~/test-utils';
import { RegistrationForm } from './registration-form';

async function fill() {
  const type = (label: string | RegExp, text: string) => userEvent.type(screen.getByLabelText(label), text);
  await type('Restaurant name', 'Spice House'); await type('Cuisines', 'Tandoor'); await type('Street address', '1 MG Road'); await type('City', 'Bengaluru');
  await userEvent.selectOptions(screen.getByLabelText('State'), '29');
  await type('PIN code', '560001'); await type('Full name', 'Asha Rao'); await type('Email', 'asha@example.com');
}
test('an empty form explains every problem and sends nothing', async () => {
  const onSubmit = vi.fn();
  renderAt(<RegistrationForm label="Send" onSubmit={onSubmit} />);
  await userEvent.click(screen.getByRole('button', { name: 'Send' }));
  for (const text of ['Enter the restaurant’s name', 'Choose the state', 'Enter a 6-digit PIN code', 'Enter at least one cuisine', 'Enter a valid email address']) expect(await screen.findByText(text)).toBeTruthy();
  expect(onSubmit).not.toHaveBeenCalled();
});
test('a complete form is sent, with the verified number locked', async () => {
  const onSubmit = vi.fn().mockResolvedValue(undefined);
  renderAt(<RegistrationForm ownerPhone="+919876543210" label="Send" onSubmit={onSubmit} />);
  expect(screen.getByLabelText('Mobile number')).toHaveProperty('readOnly', true);
  await fill();
  await userEvent.click(screen.getByRole('button', { name: 'Send' }));
  await vi.waitFor(() => expect(onSubmit).toHaveBeenCalledWith(expect.objectContaining({ restaurantName: 'Spice House', ownerPhone: '+919876543210', cuisines: ['Tandoor'], plan: 'BASIC' })));
});
test('a server message lands beside its field', async () => {
  const problem = { success: false, code: 'VALIDATION_FAILED', message: 'Check', timestamp: '', correlationId: '', fields: [{ field: 'gstin', message: 'This GSTIN is already registered' }] };
  renderAt(<RegistrationForm ownerPhone="+919876543210" label="Send" onSubmit={() => Promise.reject(new ApiError(422, problem))} />);
  await fill();
  await userEvent.click(screen.getByRole('button', { name: 'Send' }));
  await screen.findByText('This GSTIN is already registered');
  expect(screen.getByLabelText('GSTIN (optional)').getAttribute('aria-invalid')).toBe('true');
});
