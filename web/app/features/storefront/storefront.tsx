import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { Choice, Loading, Notice } from '~/components/ui';
import { MenuPicker, useCart } from '~/features/restaurant/menu-picker';
import { api, body, unwrap, type Schemas } from '~/lib/api';
import { when } from '~/lib/format';
import type { StorefrontData } from '~/lib/server-api';
import { Checkout } from './checkout';
import { CustomerNav } from './customer-nav';

export type Fulfilment = 'TAKEAWAY' | 'DELIVERY';

export const stars = (rating: number) => `${'★'.repeat(Math.round(rating))}${'☆'.repeat(5 - Math.round(rating))}`;

/** A restaurant's own page: choose a branch, takeaway or delivery, add dishes, then check out. */
export function Storefront({ data }: { data: StorefrontData }) {
  const { page } = data;
  const open = page.branches.filter((b) => b.open);
  const [branchId, setBranch] = useState(open[0]?.id ?? '');
  const branch = page.branches.find((b) => b.id === branchId);
  const [fulfilment, setFulfilment] = useState<Fulfilment>('TAKEAWAY');
  const cart = useCart();
  const menu = useQuery({
    queryKey: ['public-menu', page.slug, branchId], enabled: !!branchId,
    initialData: data.menu?.branchId === branchId ? data.menu : undefined, staleTime: 60_000,
    queryFn: () => unwrap(api.GET('/public/restaurants/{slug}/menu', { params: { path: { slug: page.slug }, query: { branchId } } })),
  });
  const choose = (id: string) => { setBranch(id); cart.clear(); setFulfilment('TAKEAWAY'); };
  const count = cart.lines.reduce((n, l) => n + l.quantity, 0);
  return (
    <main className="mx-auto max-w-3xl px-5 py-8">
      <CustomerNav />
      <header className="mb-8 flex items-center gap-4">
        {page.logoUrl && <img src={page.logoUrl} alt="" width={72} height={72} className="size-18 rounded-card object-contain" />}
        <div>
          <h1 className="text-3xl font-bold">{page.name}</h1>
          {page.cuisines.length > 0 && <p className="text-ink-soft">{page.cuisines.join(' · ')}</p>}
          {page.rating != null && page.ratingCount > 0 && (
            <p><span aria-hidden="true" className="text-accent">{stars(page.rating)}</span> <span>{page.rating.toFixed(1)} from {page.ratingCount} {page.ratingCount === 1 ? 'review' : 'reviews'}</span></p>
          )}
        </div>
      </header>

      {open.length === 0 ? <Notice>{page.name} is not taking orders right now. Please try again later.</Notice> : (
        <div className="space-y-8">
          <section aria-label="How you want it" className="grid gap-4 sm:grid-cols-2">
            {open.length > 1 ? (
              <Choice label="Branch" value={branchId} onChange={(e) => choose(e.target.value)}>
                {open.map((b) => <option key={b.id} value={b.id}>{b.name}, {b.city}</option>)}
              </Choice>
            ) : <div><p className="font-semibold">{branch?.name}</p><p className="text-ink-soft">{branch?.line1}, {branch?.city} {branch?.pinCode}</p></div>}
            <fieldset>
              <legend className="mb-2 font-semibold">How do you want it?</legend>
              <div className="flex gap-2">
                {(['TAKEAWAY', 'DELIVERY'] as const).map((f) => {
                  const allowed = f === 'TAKEAWAY' ? branch?.takeaway : branch?.delivery;
                  return (
                    <label key={f} className={`flex min-h-12 flex-1 items-center justify-center rounded-control border px-4 font-semibold ${fulfilment === f ? 'border-ink bg-ink text-bg' : 'border-line bg-surface'} ${allowed ? 'cursor-pointer' : 'opacity-50'}`}>
                      <input type="radio" name="fulfilment" className="sr-only" value={f} checked={fulfilment === f} disabled={!allowed} onChange={() => setFulfilment(f)} />
                      {f === 'TAKEAWAY' ? 'Pick up' : 'Delivery'}
                    </label>
                  );
                })}
              </div>
              {!branch?.delivery && <p className="mt-1 text-sm text-ink-soft">This branch does not deliver.</p>}
            </fieldset>
          </section>

          {menu.isPending ? <Loading label="Loading the menu" /> : menu.isError ? <Notice tone="error">{menu.error.message}</Notice> : <MenuPicker menu={menu.data} cart={cart} />}
          {count > 0 && <a href="#cart" className="sticky bottom-4 mx-auto flex min-h-14 max-w-md items-center justify-center rounded-control bg-ink font-semibold text-bg">Review {count} {count === 1 ? 'item' : 'items'}</a>}
          <section id="cart" aria-label="Your order" className="rounded-card border border-line bg-surface p-5">
            <h2 className="mb-3 text-xl font-bold">Your order</h2>
            <Checkout cart={cart} branchId={branchId} fulfilment={fulfilment} payOnline={page.payOnline} />
          </section>
        </div>
      )}
      <Reviews slug={page.slug} first={data.reviews} next={data.reviewsNext} count={page.ratingCount} />
    </main>
  );
}

function Reviews({ slug, first, next, count }: { slug: string; first: Schemas['Review'][]; next: string | null; count: number }) {
  const [more, setMore] = useState<{ rows: Schemas['Review'][]; next: string | null }>({ rows: [], next });
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const load = async () => {
    setBusy(true);
    setError('');
    try {
      const r = await body(api.GET('/public/restaurants/{slug}/reviews', { params: { path: { slug }, query: { cursor: more.next ?? undefined, limit: 10 } } }));
      setMore((m) => ({ rows: [...m.rows, ...r.data], next: r.nextCursor ?? null }));
    } catch (e) { setError((e as Error).message); } finally { setBusy(false); }
  };
  const rows = [...first, ...more.rows];
  return (
    <section aria-labelledby="reviews" className="mt-12">
      <h2 id="reviews" className="mb-4 text-2xl font-bold">Reviews</h2>
      {count === 0 ? <p className="text-ink-soft">No reviews yet. Customers can review an order once it is finished.</p> : (
        <ul className="space-y-4">
          {rows.map((r) => (
            <li key={r.id} className="rounded-card border border-line bg-surface p-4">
              <p><span aria-hidden="true" className="text-accent">{stars(r.rating)}</span><span className="sr-only">{r.rating} out of 5</span> <span className="font-semibold">{r.authorName ?? 'A customer'}</span> <span className="text-sm text-ink-soft">{when(r.createdAt)}</span></p>
              {r.body && <p className="mt-1 whitespace-pre-line">{r.body}</p>}
            </li>
          ))}
        </ul>
      )}
      {error && <Notice tone="error">{error}</Notice>}
      {more.next && <button type="button" className="mt-4 min-h-12 rounded-control border border-line px-5 font-semibold" disabled={busy} onClick={() => void load()}>{busy ? 'Loading…' : 'More reviews'}</button>}
    </section>
  );
}
