import type { Route } from './+types/robots';

// The brief puts public pages (/restaurant/:slug) and private ones (/restaurant/orders) under
// one prefix. The private names are listed here and must be reserved as restaurant slugs.
const portal = ['dashboard', 'orders', 'menu', 'inventory', 'billing', 'payments', 'employees', 'settings', 'tables', 'branches', 'audit-log', 'support', 'kitchen',
  'floor', 'purchasing', 'deliveries', 'subscription'];
const closed = ['/super-admin', '/customer', '/waiter', '/chef', '/login', '/register', '/account', '/start', '/invite', '/forgot-password', '/reset-password', '/q/', '/orders', '/addresses', // Exact, so a restaurant called "menu-house" is not hidden by accident.
  ...portal.flatMap((p) => [`/restaurant/${p}$`, `/restaurant/${p}/`])];

export function loader({ request }: Route.LoaderArgs) {
  const origin = process.env.PUBLIC_ORIGIN ?? new URL(request.url).origin;
  const body = ['User-agent: *', ...closed.map((p) => `Disallow: ${p}`), '', `Sitemap: ${origin}/sitemap.xml`, ''].join('\n');
  return new Response(body, { headers: { 'Content-Type': 'text/plain; charset=utf-8', 'Cache-Control': 'public, max-age=3600' } });
}
