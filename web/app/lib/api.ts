import createClient from 'openapi-fetch';
import type { components, paths } from './api-types';

export type Schemas = components['schemas'];
export type Problem = Schemas['Problem'];

export class ApiError extends Error {
  constructor(readonly status: number, readonly problem: Problem) {
    super(problem.message);
  }
}

/** Typed from api/openapi.yaml. Cookies carry the session, so no token is handled here. */
export const createApi = (baseUrl: string, fetcher?: typeof fetch) =>
  createClient<paths>({ baseUrl, credentials: 'include', ...(fetcher && { fetch: fetcher }) });

/** Returns the data, or throws an ApiError that carries the server's code and fields. */
export async function unwrap<T>(call: Promise<{ data?: { data: T }; error?: Problem; response: Response }>): Promise<T> {
  const { data, error, response } = await call;
  if (data) return data.data;
  throw new ApiError(response.status, error ?? {
    success: false, code: 'NETWORK', message: 'The server could not be reached. Please try again.',
    timestamp: new Date().toISOString(), correlationId: response.headers.get('X-Correlation-Id') ?? '',
  });
}
