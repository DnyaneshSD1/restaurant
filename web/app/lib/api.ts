import createClient from 'openapi-fetch';
import type { components, paths } from './api-types';

export type Schemas = components['schemas'];
export type Problem = Schemas['Problem'];

export class ApiError extends Error {
  constructor(readonly status: number, readonly problem: Problem) {
    super(problem.message);
  }
}

let csrfToken = '';
export const rememberCsrf = (token?: string) => { if (token) csrfToken = token; };

/**
 * Cookies carry the session. A call refused as signed out is tried once more after a refresh.
 * Calls refused together share one refresh: the server treats a second use of the same
 * refresh token as theft and would end the session.
 */
export function createApi(baseUrl: string, fetcher: typeof fetch = (...a) => fetch(...a)) {
  let refreshing: Promise<boolean> | null = null;
  const refresh = () => (refreshing ??= fetcher(`${baseUrl}/auth/refresh`, {
    method: 'POST', credentials: 'include', headers: { 'Content-Type': 'application/json' }, body: '{}',
  }).then(async (r) => {
    if (!r.ok) return false;
    rememberCsrf(((await r.json()) as { data?: Schemas['SignInResult'] }).data?.csrfToken);
    return true;
  }).catch(() => false).finally(() => { refreshing = null; }));

  const send = (request: Request) => {
    const headers = new Headers(request.headers);
    if (request.method !== 'GET' && csrfToken) headers.set('X-CSRF-Token', csrfToken);
    return fetcher(new Request(request, { headers }));
  };
  return createClient<paths>({
    baseUrl, credentials: 'include',
    fetch: async (request) => {
      const spare = request.clone();
      const response = await send(request);
      // On the sign-in calls a 401 means a wrong password. Choosing a place needs a live session, so it may refresh.
      const { pathname } = new URL(request.url);
      if (response.status !== 401 || (pathname.includes('/auth/') && !pathname.endsWith('/auth/experience'))) return response;
      return (await refresh()) ? send(spare) : response;
    },
  });
}

/** Returns the body's data, or throws an ApiError that carries the server's code and fields. */
export async function unwrap<T>(call: Promise<{ data?: { data: T }; error?: Problem; response: Response }>): Promise<T> {
  return (await body(call)).data;
}

/** For lists: the whole body, with nextCursor. Also for calls that return no data. */
export async function body<B>(call: Promise<{ data?: B; error?: Problem; response: Response }>): Promise<B> {
  let result;
  try {
    result = await call;
  } catch {
    throw new ApiError(0, offline());
  }
  if (result.data) return result.data;
  throw new ApiError(result.response.status, result.error?.code ? result.error : offline(result.response));
}

const offline = (response?: Response): Problem => ({
  success: false, code: 'NETWORK', message: 'We could not reach the server. Check your connection and try again.',
  timestamp: new Date().toISOString(), correlationId: response?.headers.get('X-Correlation-Id') ?? '',
});

// Only ever called in the browser: server-rendered pages hold no personal data.
export const api = createApi(typeof window === 'undefined' ? 'http://localhost/api/v1' : `${window.location.origin}/api/v1`);
