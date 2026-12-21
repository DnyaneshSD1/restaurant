import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, test } from 'vitest';
import type { Schemas } from '~/lib/api';
import { mockApi, renderAt } from '~/test-utils';
import { NotificationBell } from './notification-bell';

const ready: Schemas['Notification'] = { id: '1', kind: 'order.ready', title: 'Order ready', body: 'Table T1: order 7 is ready to serve', createdAt: '2026-12-20T10:00:00Z' };
const bill: Schemas['Notification'] = { id: '2', kind: 'bill.requested', title: 'Bill requested', body: 'Table T2 asked for the bill', createdAt: '2026-12-20T10:05:00Z' };

test('the bell counts unread notices, and they can be read one by one or all together', async () => {
  let unread = [ready, bill];
  const calls = mockApi({
    'GET /me/notifications': () => ({ data: unread }),
    'POST /me/notifications/1/read': () => { unread = unread.filter((n) => n.id !== '1'); return { data: null }; },
    'POST /me/notifications/read-all': () => { unread = []; return { data: null }; },
  });
  renderAt(<NotificationBell />);
  await userEvent.click(await screen.findByRole('button', { name: 'Notifications, 2 unread' }));
  const dialog = within(screen.getByRole('dialog'));
  expect(await dialog.findByText('Table T1: order 7 is ready to serve')).toBeTruthy();
  await userEvent.click(dialog.getByRole('button', { name: 'Mark “Order ready” as read' }));
  expect(await screen.findByRole('button', { name: 'Notifications, 1 unread' })).toBeTruthy();
  await userEvent.click(dialog.getByRole('button', { name: 'Mark all as read' }));
  expect(await screen.findByRole('button', { name: 'Notifications, none unread' })).toBeTruthy();
  expect(calls.filter((c) => c.method === 'POST').map((c) => c.path)).toEqual(['/me/notifications/1/read', '/me/notifications/read-all']);
});
