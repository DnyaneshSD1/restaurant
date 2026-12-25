import { afterEach, expect, test, vi } from 'vitest';
import { publicGet } from './server-api';

afterEach(() => { vi.unstubAllGlobals(); vi.unstubAllEnvs(); });

test('reads public data from the API without cookies', async () => {
  vi.stubEnv('API_ORIGIN', 'http://api:8080');
  const fetch = vi.fn(async () => Response.json({ success: true, data: { name: 'Spice House' }, nextCursor: 'c2' }));
  vi.stubGlobal('fetch', fetch);
  expect(await publicGet('/public/restaurants/spice')).toEqual({ status: 200, data: { name: 'Spice House' }, nextCursor: 'c2', message: undefined });
  const [url, init] = fetch.mock.calls[0] as unknown as [string, RequestInit];
  expect(url).toBe('http://api:8080/api/v1/public/restaurants/spice');
  expect(init.credentials).toBeUndefined();
  expect(new Headers(init.headers).has('Cookie')).toBe(false);
});

test('a missing page and an unreachable API are told apart', async () => {
  vi.stubGlobal('fetch', async () => Response.json({ success: false, message: 'There is no restaurant at this address.' }, { status: 404 }));
  expect(await publicGet('/public/restaurants/x')).toMatchObject({ status: 404, data: undefined, message: 'There is no restaurant at this address.' });
  vi.stubGlobal('fetch', async () => { throw new TypeError('fetch failed'); });
  expect(await publicGet('/public/restaurants/x')).toMatchObject({ status: 503 });
});
