import { data } from 'react-router';
import { Storefront } from '~/features/storefront/storefront';
import { publicGet, type StorefrontData } from '~/lib/server-api';
import type { Schemas } from '~/lib/api';
import type { Route } from './+types/restaurant-page';

/** A restaurant's own page, rendered on the server so its link previews and loads fast on a slow phone (decision 7). */
export async function loader({ params, request }: Route.LoaderArgs) {
  const slug = params.slug;
  const page = await publicGet<Schemas['PublicRestaurantPage']>(`/public/restaurants/${encodeURIComponent(slug)}`);
  if (page.status === 404 || !page.data) {
    throw data({ message: page.status === 404 ? 'There is no restaurant at this address.' : page.message }, { status: page.status === 404 ? 404 : 503 });
  }
  const first = page.data.branches.find((b) => b.open) ?? page.data.branches[0];
  const [menu, reviews] = await Promise.all([
    first ? publicGet<Schemas['PublicMenu']>(`/public/restaurants/${encodeURIComponent(slug)}/menu?branchId=${first.id}`) : Promise.resolve({ status: 404, data: undefined }),
    publicGet<Schemas['Review'][]>(`/public/restaurants/${encodeURIComponent(slug)}/reviews?limit=5`),
  ]);
  const result: StorefrontData = { page: page.data, menu: menu.data ?? null, reviews: reviews.data ?? [], reviewsNext: reviews.nextCursor ?? null,
    origin: process.env.PUBLIC_ORIGIN ?? new URL(request.url).origin };
  return data(result, { headers: { 'Cache-Control': 'public, max-age=0, s-maxage=60' } });
}

export function headers({ loaderHeaders }: Route.HeadersArgs) {
  return { 'Cache-Control': loaderHeaders.get('Cache-Control') ?? 'no-store' };
}

export function meta({ loaderData: d }: Route.MetaArgs) {
  if (!d) return [{ title: 'Restaurant not found' }, { name: 'robots', content: 'noindex' }];
  const { page, origin } = d;
  const url = `${origin}/restaurant/${page.slug}`;
  const where = [...new Set(page.branches.map((b) => b.city))].join(', ');
  const description = `Order from ${page.name}${where ? ` in ${where}` : ''}${page.cuisines.length ? `. ${page.cuisines.join(', ')}` : ''}.`;
  const place = {
    '@context': 'https://schema.org', '@type': 'Restaurant', name: page.name, url, servesCuisine: page.cuisines, ...(page.logoUrl ? { image: page.logoUrl } : {}),
    ...(page.rating && page.ratingCount > 0 ? { aggregateRating: { '@type': 'AggregateRating', ratingValue: page.rating, reviewCount: page.ratingCount } } : {}),
    address: page.branches.map((b) => ({ '@type': 'PostalAddress', streetAddress: b.line1, addressLocality: b.city, postalCode: b.pinCode, addressCountry: 'IN' })),
  };
  return [
    { title: `${page.name} · Order online` },
    { name: 'description', content: description },
    { tagName: 'link', rel: 'canonical', href: url },
    { property: 'og:title', content: page.name },
    { property: 'og:description', content: description },
    { property: 'og:url', content: url },
    ...(page.logoUrl ? [{ property: 'og:image', content: page.logoUrl }] : []),
    { 'script:ld+json': place },
  ];
}

export default function RestaurantPage({ loaderData }: Route.ComponentProps) {
  return <Storefront data={loaderData} />;
}

export function ErrorBoundary({ error }: Route.ErrorBoundaryProps) {
  const message = (error as { data?: { message?: string } } | undefined)?.data?.message ?? 'Something went wrong.';
  return (
    <main className="mx-auto max-w-xl px-5 py-16">
      <h1 className="mb-3 text-3xl font-bold">{message}</h1>
      <p className="text-ink-soft">Check the link, or scan the code at the restaurant.</p>
    </main>
  );
}
