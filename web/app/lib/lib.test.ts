import { expect, test } from 'vitest';
import { ApiError, createApi, unwrap } from './api';
import { formatMoney, formatTime, minutesSince } from './format';
import { readTheme } from './theme';

test('money uses rupees and lakh grouping', () => {
  expect(formatMoney(29400)).toBe('₹294.00');
  expect(formatMoney(12500000)).toBe('₹1,25,000.00');
  expect(() => formatMoney(294.5)).toThrow(RangeError);
});
test('times show in India whatever the device is set to', () => {
  expect(formatTime('2026-12-20T14:30:00Z')).toMatch(/8:00\s?pm/i);
  expect(minutesSince('2026-12-20T14:30:00Z', new Date('2026-12-20T14:41:59Z'))).toBe(11);
});
test('an unknown theme cookie falls back to the device setting', () => {
  expect(readTheme('a=1; theme=DARK')).toBe('DARK');
  expect(readTheme('theme=PINK')).toBe('SYSTEM');
});
test('a refused call keeps the code and the plan to upgrade to', async () => {
  const body = { success: false, code: 'FEATURE_NOT_IN_PLAN', message: 'Stock needs the Pro plan.', requiredPlan: 'PRO', timestamp: '2026-12-20T00:00:00Z', correlationId: 'abc' };
  const api = createApi('http://api.test', async () => Response.json(body, { status: 402 }));
  const error = await unwrap(api.GET('/subscription')).catch((e: unknown) => e);
  expect(error).toBeInstanceOf(ApiError);
  expect((error as ApiError).status).toBe(402);
  expect((error as ApiError).problem.requiredPlan).toBe('PRO');
});
