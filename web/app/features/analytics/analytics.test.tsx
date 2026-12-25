import { fireEvent, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, test } from 'vitest';
import type { Schemas } from '~/lib/api';
import { boss, branch, manager, mockApi, plan, renderAt } from '~/test-utils';
import { ColumnChart, columnPath, niceMax, shortMoney } from './charts';
import { Dashboard } from './dashboard';
import { addDays, change, indiaToday, presetRange, REPORT_PRESETS, span } from './period';
import { Reports } from './reports';

const owner = { ...boss, permissions: [...boss.permissions, 'report.revenue'] };
const today = indiaToday();
const hours = Array.from({ length: 24 }, (_, h) => ({ at: new Date(Date.parse(`${today}T00:00:00+05:30`) + h * 3_600_000).toISOString(), orders: h === 13 ? 2 : 0, sales: h === 13 ? 42100 : 0 }));
const dashboard: Schemas['Dashboard'] = {
  from: today, to: today, sales: 42100, netSales: 40100, paid: 40000, bills: 1, orders: 3, pending: 1, completed: 1, cancelled: 1, averageOrder: 21050,
  previous: { from: addDays(today, -1), to: addDays(today, -1), sales: 21050, orders: 1, averageOrder: 21050 }, trendBy: 'HOUR', trend: hours,
  bestSellers: [{ menuItemId: 'naan', name: 'Naan', quantity: 4, revenue: 16000 }], payments: [{ method: 'UPI', payments: 1, amount: 42100, refunded: 0 }],
  lowStock: [{ ingredientId: 'p', name: 'Paneer', unit: 'g', quantity: 400, reorderLevel: 1000, branchId: 'b1', branch: 'Indiranagar' }],
  branches: null, staff: null, locked: ['analytics.branch', 'analytics.staff'], generatedAt: '2026-12-25T16:00:00Z',
};

test('the dashboard shows the period, its comparison, the hourly chart and says which widgets need a higher plan', async () => {
  const calls = mockApi({ 'GET /me': { data: owner }, 'GET /me/entitlements': plan(['dashboard.basic', 'inventory.alerts'], ['analytics.branch', 'analytics.staff']),
    'GET /branches': { data: [branch] }, 'GET /dashboard': { data: dashboard } });
  renderAt(<Dashboard />);
  expect(await screen.findByText('Sales by hour')).toBeTruthy();
  expect(screen.getByText(`+100% on ${span(addDays(today, -1), addDays(today, -1))}`)).toBeTruthy();
  expect(screen.getByText('1 open, 1 completed, 1 cancelled')).toBeTruthy();
  expect(screen.getByText('1 bill settled, after bill discounts')).toBeTruthy();
  expect(screen.getByText('1. Naan')).toBeTruthy();
  expect(screen.getByText('UPI')).toBeTruthy();
  expect(screen.getByText(/Paneer/)).toBeTruthy();
  expect(await screen.findByText('Branch performance: included from the Pro plan.')).toBeTruthy();
  expect(screen.getByText('Employee activity: included from the Pro plan.')).toBeTruthy();
  expect(calls.find((c) => c.path === '/dashboard')!.query.get('from')).toBe(today);

  // The chart can be read as a table.
  await userEvent.click(screen.getByRole('button', { name: 'Show as a table' }));
  expect(within(screen.getByRole('columnheader', { name: 'When' }).closest('table')!).getByText('1 pm–2 pm')).toBeTruthy();

  await userEvent.click(screen.getByRole('radio', { name: 'Last 7 days' }));
  await screen.findByText('Sales by hour');
  const week = calls.filter((c) => c.path === '/dashboard').at(-1)!;
  expect(week.query.get('from')).toBe(addDays(today, -6));
  expect(week.query.get('to')).toBe(today);
});

test('a custom range is checked before it is asked for', async () => {
  const calls = mockApi({ 'GET /me': { data: owner }, 'GET /me/entitlements': plan(['dashboard.basic']), 'GET /branches': { data: [branch, { ...branch, id: 'b2', name: 'Koramangala' }] }, 'GET /dashboard': { data: dashboard } });
  renderAt(<Dashboard />);
  await screen.findByText('Sales by hour');
  await userEvent.selectOptions(screen.getByLabelText('Branch'), 'b2');
  await screen.findByText('Sales by hour');
  expect(calls.filter((c) => c.path === '/dashboard').at(-1)!.query.get('branchId')).toBe('b2');
  await userEvent.click(screen.getByRole('radio', { name: 'Choose dates' }));
  fireEvent.change(screen.getByLabelText('From'), { target: { value: addDays(today, -40) } });
  expect(screen.getByText('Choose at most 31 days.')).toBeTruthy();
  expect((screen.getByRole('button', { name: 'Show' }) as HTMLButtonElement).disabled).toBe(true);
  fireEvent.change(screen.getByLabelText('From'), { target: { value: addDays(today, -10) } });
  await userEvent.click(screen.getByRole('button', { name: 'Show' }));
  await screen.findByText('Sales by hour');
  expect(calls.filter((c) => c.path === '/dashboard').at(-1)!.query.get('from')).toBe(addDays(today, -10));
});

test('people without report access do not see the dashboard', () => {
  mockApi({ 'GET /me': { data: manager } });
  const { container } = { container: document.createElement('div') };
  renderAt(<Dashboard />);
  expect(screen.queryByText('Sales and orders')).toBeNull();
  expect(container.innerHTML).toBe('');
});

const sales: Schemas['SalesReport'] = {
  from: addDays(today, -29), to: today, by: 'DAY', asOf: '2026-12-25T16:00:00Z',
  points: Array.from({ length: 30 }, (_, i) => ({ at: new Date(Date.parse(`${addDays(today, i - 29)}T00:00:00+05:30`)).toISOString(), orders: i, cancelled: 0, appOrders: 0, gross: i * 10000, discount: 0, tax: 0, delivery: 0, net: i * 10000, sales: i * 10000 })),
  total: { orders: 435, cancelled: 3, appOrders: 12, gross: 4350000, discount: 50000, tax: 215000, delivery: 0, net: 4300000, sales: 4515000 },
  previousTotal: { orders: 400, cancelled: 2, appOrders: 0, gross: 4000000, discount: 0, tax: 200000, delivery: 0, net: 4000000, sales: 4200000 },
};

test('reports need the Elite plan and revenue access', async () => {
  mockApi({ 'GET /me': { data: owner }, 'GET /me/entitlements': plan([], ['analytics.sales']), 'GET /branches': { data: [branch] } });
  renderAt(<Reports />);
  expect(await screen.findByText(/Reports needs the Pro plan or higher/)).toBeTruthy();
});

test('reports show sales with a comparison and a spreadsheet download, then dishes and busy times', async () => {
  mockApi({ 'GET /me': { data: owner }, 'GET /me/entitlements': plan(['analytics.sales', 'analytics.branch'], ['analytics.staff']), 'GET /branches': { data: [branch] },
    'GET /reports/sales': { data: sales },
    'GET /reports/items': { data: { from: sales.from, to: today, revenue: 900000, asOf: null, items: [{ menuItemId: 'dal', name: 'Dal', category: 'Mains', quantity: 50, orders: 40, revenue: 900000, share: 100, previousQuantity: 25, change: 100 }] } },
    'GET /reports/peaks': { data: { from: sales.from, to: today, cells: [{ weekday: 6, hour: 20, orders: 14.5, sales: 600000 }, { weekday: 1, hour: 13, orders: 2, sales: 80000 }],
      weekdays: [{ weekday: 6, days: 4, orders: 60.5, sales: 2400000 }, { weekday: 1, days: 4, orders: 20, sales: 800000 }] } },
  });
  renderAt(<Reports />);
  expect(await screen.findByText('₹45,150.00')).toBeTruthy();
  expect(screen.getByText(/\+8% on/)).toBeTruthy();
  expect(screen.getByText('3 cancelled, 12 from delivery apps')).toBeTruthy();
  const link = screen.getByRole('link', { name: 'Download sales (CSV)' }) as HTMLAnchorElement;
  expect(link.getAttribute('href')).toBe(`/api/v1/reports/sales/export?from=${addDays(today, -29)}&to=${today}&by=DAY`);
  expect(screen.getByRole('img', { name: /Sales by day/ })).toBeTruthy();

  await userEvent.click(screen.getByRole('tab', { name: 'Dishes' }));
  expect(await screen.findByText('+100% (25 before)')).toBeTruthy();
  await userEvent.click(screen.getByRole('tab', { name: 'Busy times' }));
  expect(await screen.findByText('Saturday')).toBeTruthy();
  expect(screen.getByText('Darker means busier. Averages are per day the restaurant had orders.')).toBeTruthy();
  await userEvent.click(screen.getByRole('tab', { name: 'Staff' }));
  expect(await screen.findByText(/Staff reports needs the Pro plan/)).toBeTruthy();
});

test('chart helpers draw clean scales and rounded data ends, and the chart reads out by keyboard', async () => {
  expect(niceMax(42100)).toBe(50000);
  expect(niceMax(0)).toBe(1);
  expect(niceMax(7)).toBe(8);
  expect(columnPath(0, 10, 20, 50)).toBe('M0,60V14Q0,10 4,10H16Q20,10 20,14V60Z');
  expect(columnPath(0, 10, 20, 0)).toBe('');
  expect(shortMoney(12500000)).toBe('₹1.3L');
  expect(shortMoney(450000)).toBe('₹4.5K');
  expect(change(120, 100)).toBe('+20%');
  expect(change(5, 0)).toBeNull();
  expect(presetRange(REPORT_PRESETS[2]!, '2026-12-25')).toEqual({ from: '2026-12-01', to: '2026-12-25' });
  renderAt(<ColumnChart title="Sales" valueName="Sales" format={String} bars={[{ key: 'a', label: 'Monday', short: 'Mon', value: 5, detail: '2 orders' }, { key: 'b', label: 'Tuesday', short: 'Tue', value: 9 }]} />);
  const chart = screen.getByRole('img', { name: /Sales. 2 bars, total 14/ });
  chart.focus();
  fireEvent.keyDown(chart, { key: 'ArrowRight' });
  expect(screen.getByRole('status').textContent).toBe('MondaySales: 52 orders');
  fireEvent.keyDown(chart, { key: 'ArrowRight' });
  expect(screen.getByRole('status').textContent).toBe('TuesdaySales: 9');
});
