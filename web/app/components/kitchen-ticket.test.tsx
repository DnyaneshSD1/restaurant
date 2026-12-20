import { fireEvent, render, screen } from '@testing-library/react';
import { expect, test, vi } from 'vitest';
import { KitchenTicket } from './kitchen-ticket';

const ticket = { orderId: '1', number: 'A-41', place: 'Table 7', fulfilment: 'DINE_IN', status: 'CONFIRMED', priority: 0, placedAt: '2026-12-20T14:30:00Z', version: 1,
  lines: [{ id: 'l', name: 'Masala dosa', quantity: 2, unitPrice: 9000, lineTotal: 18000, choices: [], instructions: 'No onion', prep: 'WAITING' }] } as const;

test('a new ticket shows the table, the dish, the note and one action', () => {
  const onMove = vi.fn();
  render(<KitchenTicket ticket={{ ...ticket, lines: [...ticket.lines].map((l) => ({ ...l, choices: [] })) }} now={new Date('2026-12-20T14:35:00Z')} onMove={onMove} />);
  for (const text of ['Table 7', 'Masala dosa', 'No onion', '5 min', 'New']) expect(screen.getByText(text)).toBeTruthy();
  fireEvent.click(screen.getByRole('button', { name: 'Accept' }));
  expect(onMove).toHaveBeenCalledWith('ACCEPTED');
});
