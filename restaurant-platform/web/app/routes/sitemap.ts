import type { Route } from './+types/sitemap';

// Restaurant pages join this list in Phase 7, read from the API.
const pages = ['/'];

export function loader({ request }: Route.LoaderArgs) {
  const origin = process.env.PUBLIC_ORIGIN ?? new URL(request.url).origin;
  const urls = pages.map((p) => `<url><loc>${origin}${p}</loc></url>`).join('');
  return new Response(`<?xml version="1.0" encoding="UTF-8"?><urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">${urls}</urlset>`,
    { headers: { 'Content-Type': 'application/xml; charset=utf-8', 'Cache-Control': 'public, max-age=3600' } });
}
