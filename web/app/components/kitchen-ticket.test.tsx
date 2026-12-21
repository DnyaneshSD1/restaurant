import { fireEvent, render, screen } from '@testing-library/react';
import { expect, test, vi } from 'vitest';
import type { Schemas } from '~/lib/api';
import { KitchenTicket } from './kitchen-ticket';

const ticket: Schemas['KitchenTicket'] = { orderId: '1', number: 'A-41', place: 'Table 7', fulfilment: 'DINE_IN', status: 'CONFIRMED', priority: 0, placedAt: '2026-12-20T14:30:00Z', version: 1, allowedNext: ['ACCEPTED', 'REJECTED'],
  lines: [{ id: 'l', name: 'Masala dosa', quantity: 2, unitPrice: 9000, lineTotal: 18000, choices: ['Extra chutney'], instructions: 'No onion', prep: 'WAITING' }] };
const at = (minutes: number) => new Date(new Date(ticket.placedAt).getTime() + minutes * 60_000);

test('a new ticket shows the table, the dish, the note and the moves the cook may make', () => {
  const onMove = vi.fn();
  render(<KitchenTicket ticket={ticket} now={at(5)} onMove={onMove} />);
  for (const text of ['Table 7', 'Masala dosa', 'No onion', 'Extra chutney', '5 min', 'New']) expect(screen.getByText(text)).toBeTruthy();
  fireEvent.click(screen.getByRole('button', { name: 'Accept' }));
  expect(onMove).toHaveBeenCalledWith('ACCEPTED');
  fireEvent.click(screen.getByRole('button', { name: 'Reject' }));
  expect(onMove).toHaveBeenLastCalledWith('REJECTED');
});

test('rush and late tickets say so in words, not only in colour', () => {
  render(<KitchenTicket ticket={{ ...ticket, priority: 1 }} now={at(25)} onMove={vi.fn()} />);
  expect(screen.getByRole('article', { name: 'A-41, Table 7, New, rush, late' })).toBeTruthy();
  expect(screen.getByText('Rush')).toBeTruthy();
  expect(screen.getByText('25 min (late)')).toBeTruthy();
});

test('while cooking, tapping a dish starts it and tapping again marks it done', () => {
  const onPrep = vi.fn();
  const cooking = { ...ticket, status: 'PREPARING' as const, allowedNext: ['READY'] };
  const { rerender } = render(<KitchenTicket ticket={cooking} now={at(1)} onMove={vi.fn()} onPrep={onPrep} />);
  fireEvent.click(screen.getByRole('button', { name: '2 Masala dosa: start' }));
  expect(onPrep).toHaveBeenCalledWith(cooking.lines[0], 'PREPARING');
  rerender(<KitchenTicket ticket={{ ...cooking, lines: [{ ...cooking.lines[0]!, prep: 'PREPARING' }] }} now={at(1)} onMove={vi.fn()} onPrep={onPrep} />);
  fireEvent.click(screen.getByRole('button', { name: '2 Masala dosa: mark done' }));
  expect(onPrep).toHaveBeenLastCalledWith(expect.objectContaining({ id: 'l' }), 'PREPARED');
  rerender(<KitchenTicket ticket={{ ...cooking, lines: [{ ...cooking.lines[0]!, prep: 'PREPARED' }] }} now={at(1)} onMove={vi.fn()} onPrep={onPrep} />);
  expect(screen.queryByRole('button', { name: /Masala dosa/ })).toBeNull();
  expect(screen.getByText('Done')).toBeTruthy();
  expect(screen.getByRole('button', { name: 'Order ready' })).toBeTruthy();
});

test('a waiter sees the ticket without the cook’s controls', () => {
  render(<KitchenTicket ticket={{ ...ticket, status: 'ACCEPTED', allowedNext: [] }} now={at(1)} onMove={vi.fn()} />);
  expect(screen.queryAllByRole('button')).toHaveLength(0);
});
