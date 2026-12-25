import { Form, Link } from 'react-router';
import { Field, Button } from '~/components/ui';
import type { Schemas } from '~/lib/api';
import { publicGet } from '~/lib/server-api';
import type { Route } from './+types/discover';

/** Finding restaurants. Off until the CA's opinion on decision 1; until then this page says how to order instead. */
export async function loader({ request, params }: Route.LoaderArgs) {
  const url = new URL(request.url);
  const q = url.searchParams.get('q')?.trim() ?? '';
  const city = (url.searchParams.get('city') ?? (params as { city?: string }).city ?? '').trim();
  const query = new URLSearchParams();
  if (q) query.set('q', q);
  if (city) query.set('city', city);
  const r = await publicGet<Schemas['PublicRestaurant'][]>(`/public/restaurants?${query}`);
  return { available: r.status !== 404, failed: r.status >= 500 ? r.message : undefined, rows: r.data ?? [], q, city };
}

export const meta = ({ loaderData }: Route.MetaArgs) => [{ title: 'Find a restaurant' }, ...(loaderData?.available ? [] : [{ name: 'robots', content: 'noindex' }])];

export default function Discover({ loaderData: d }: Route.ComponentProps) {
  return (
    <main className="mx-auto max-w-2xl px-5 py-8">
      <h1 className="mb-6 text-3xl font-bold">Find a restaurant</h1>
      {!d.available ? (
        <p className="text-lg">Searching for restaurants is not open yet. To order, scan the code on your table or open the restaurant’s own link.</p>
      ) : (
        <>
          <Form method="get" action="/restaurants" className="mb-8 grid gap-4 sm:grid-cols-[1fr_1fr_auto] sm:items-end">
            <Field label="Restaurant or cuisine" name="q" defaultValue={d.q} />
            <Field label="City" name="city" defaultValue={d.city} />
            <Button type="submit">Search</Button>
          </Form>
          {d.failed ? <p role="alert">{d.failed}</p> : d.rows.length === 0 ? <p className="text-ink-soft">No restaurants found. Try another name or city.</p> : (
            <ul className="space-y-3">
              {d.rows.map((r) => (
                <li key={r.slug}>
                  <Link to={`/restaurant/${r.slug}`} className="flex items-center gap-4 rounded-card border border-line bg-surface p-4">
                    {r.logoUrl && <img src={r.logoUrl} alt="" width={48} height={48} className="size-12 rounded-control object-contain" />}
                    <span>
                      <span className="block font-bold">{r.name}</span>
                      <span className="text-ink-soft">{[r.city, r.cuisines.join(', '), r.ratingCount > 0 && r.rating != null ? `${r.rating.toFixed(1)}★ (${r.ratingCount})` : null,
                        r.distanceMetres != null ? `${(r.distanceMetres / 1000).toFixed(1)} km` : null].filter(Boolean).join(' · ')}</span>
                    </span>
                  </Link>
                </li>
              ))}
            </ul>
          )}
        </>
      )}
    </main>
  );
}
