import type { Schemas } from '~/lib/api';
import { publicGet } from '~/lib/server-api';
import type { Route } from './+types/sitemap';

const MOST = 2_000;

/** The home page, and restaurant pages once discovery is switched on. Until then a directory of restaurants is not published. */
export async function loader({ request }: Route.LoaderArgs) {
  const origin = process.env.PUBLIC_ORIGIN ?? new URL(request.url).origin;
  const pages = ['/'];
  let cursor: string | null | undefined;
  do {
    const r = await publicGet<Schemas['PublicRestaurant'][]>(`/public/restaurants?limit=100${cursor ? `&cursor=${encodeURIComponent(cursor)}` : ''}`);
    if (!r.data) break;
    pages.push(...r.data.map((x) => `/restaurant/${x.slug}`));
    cursor = r.nextCursor;
  } while (cursor && pages.length < MOST);
  const urls = pages.map((p) => `<url><loc>${origin}${p}</loc></url>`).join('');
  return new Response(`<?xml version="1.0" encoding="UTF-8"?><urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">${urls}</urlset>`,
    { headers: { 'Content-Type': 'application/xml; charset=utf-8', 'Cache-Control': 'public, max-age=3600' } });
}
