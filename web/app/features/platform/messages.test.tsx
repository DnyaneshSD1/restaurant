import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, test } from 'vitest';
import { mockApi, renderAt } from '~/test-utils';
import { Messages, valuesIn } from './messages';

test('finds the values in braces', () => {
  expect(valuesIn('{place}: order {number} for {place}')).toEqual(['number', 'place']);
});

test('Super Admin rewords a message but cannot lose a value in braces, and registered texts are locked', async () => {
  const calls = mockApi({
    'GET /admin/templates': { data: [{ code: 'order.ready', channel: 'IN_APP', body: '{place}: order {number} is ready to serve' }, { code: 'otp', channel: 'SMS', body: 'Your code is {code}', dltTemplateRef: '1107' }] },
    'PUT /admin/templates/order.ready': (c) => ({ data: c.body }),
  });
  renderAt(<Messages />);
  const [ready] = await screen.findAllByRole('textbox', { name: 'Text' });
  const form = within(ready!.closest('form')!);
  await userEvent.clear(ready!);
  await userEvent.type(ready!, '{{place}: food is ready');
  expect(form.getByText('Put back {number}.')).toBeTruthy();
  expect(form.getByRole('button', { name: 'Save' })).toHaveProperty('disabled', true);
  await userEvent.type(ready!, ' for order {{number}');
  await userEvent.click(form.getByRole('button', { name: 'Save' }));
  await expect.poll(() => calls.find((c) => c.method === 'PUT')?.body).toEqual({ code: 'order.ready', channel: 'IN_APP', body: '{place}: food is ready for order {number}' });
  expect(screen.getByText('Registered with the operators as 1107.')).toBeTruthy();
  expect(screen.getAllByRole('button', { name: 'Save' })).toHaveLength(1);
});
