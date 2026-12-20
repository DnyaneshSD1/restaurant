import { expect, test, vi } from 'vitest';
import { body, createApi, unwrap } from './api';

const json = (status: number, data?: unknown, code?: string) => Response.json({ success: status < 400, message: 'm', data, code, timestamp: '', correlationId: '' }, { status });

test('calls refused together share one refresh, then each is tried again', async () => {
  let signedIn = false;
  const seen: string[] = [];
  const fetcher = vi.fn(async (input: RequestInfo | URL) => {
    const url = input instanceof Request ? input.url : String(input);
    seen.push(new URL(url).pathname);
    if (url.endsWith('/auth/refresh')) { await new Promise((r) => setTimeout(r, 5)); signedIn = true; return json(200, { next: 'SIGNED_IN', csrfToken: 'fresh' }); }
    return signedIn ? json(200, []) : json(401, undefined, 'UNAUTHENTICATED');
  });
  const api = createApi('http://x.test/api/v1', fetcher);
  await Promise.all([unwrap(api.GET('/me/sessions')), unwrap(api.GET('/me/consents'))]);
  expect(seen.filter((p) => p.endsWith('/refresh'))).toHaveLength(1);
  expect(seen).toHaveLength(5);
});

test('a retried change keeps its body and gets the new CSRF token', async () => {
  const bodies: string[] = []; const tokens: (string | null)[] = [];
  let first = true;
  const api = createApi('http://x.test/api/v1', async (input) => {
    if (!(input instanceof Request)) return json(200, { next: 'SIGNED_IN', csrfToken: 'after-refresh' });
    bodies.push(await input.text()); tokens.push(input.headers.get('X-CSRF-Token'));
    if (first) { first = false; return json(401, undefined, 'UNAUTHENTICATED'); }
    return json(200, {});
  });
  await unwrap(api.PATCH('/me', { body: { fullName: 'Asha' } }));
  expect(bodies).toEqual(['{"fullName":"Asha"}', '{"fullName":"Asha"}']);
  expect(tokens[1]).toBe('after-refresh');
});

test('a wrong password is not treated as an expired session', async () => {
  const fetcher = vi.fn(async () => json(401, undefined, 'UNAUTHENTICATED'));
  await expect(unwrap(createApi('http://x.test/api/v1', fetcher).POST('/auth/email', { body: { email: 'a@b.c', password: 'x' } }))).rejects.toMatchObject({ status: 401 });
  expect(fetcher).toHaveBeenCalledTimes(1);
});

test('a dropped connection gives a message people can act on', async () => {
  const api = createApi('http://x.test/api/v1', async () => { throw new TypeError('fetch failed'); });
  await expect(body(api.GET('/me'))).rejects.toMatchObject({ status: 0, problem: { code: 'NETWORK' } });
});
