import type { Schemas } from './api';

/**
 * Reads a public API page while rendering on the server. Only public, cacheable data passes through here:
 * no cookies are sent, so a server-rendered page never holds anyone's personal data.
 */
export async function publicGet<T>(path: string): Promise<{ status: number; data?: T; nextCursor?: string | null; message?: string }> {
  const origin = process.env.API_ORIGIN ?? 'http://localhost:8080';
  try {
    const r = await fetch(`${origin}/api/v1${path}`, { headers: { Accept: 'application/json' }, signal: AbortSignal.timeout(5_000) });
    const body = (await r.json().catch(() => ({}))) as { data?: T; nextCursor?: string | null; message?: string };
    return { status: r.status, data: r.ok ? body.data : undefined, nextCursor: body.nextCursor, message: body.message };
  } catch {
    return { status: 503, message: 'We could not reach the server. Try again in a moment.' };
  }
}

export type StorefrontData = { page: Schemas['PublicRestaurantPage']; menu: Schemas['PublicMenu'] | null; reviews: Schemas['Review'][]; reviewsNext: string | null; origin: string };
