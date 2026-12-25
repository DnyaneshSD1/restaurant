import { useMutation, useQuery } from '@tanstack/react-query';
import { useEffect, useState } from 'react';
import { Link } from 'react-router';
import { QueryView } from '~/components/query-view';
import { Button, Choice, Loading, Notice } from '~/components/ui';
import { SignIn } from '~/features/auth/sign-in';
import { MenuPicker, useCart } from '~/features/restaurant/menu-picker';
import { PlaceOrder } from '~/features/restaurant/place-order';
import { finished, statusLook, statusWords } from '~/features/restaurant/shared';
import { api, unwrap, type Schemas } from '~/lib/api';
import { LiveProvider, usePollWhenOffline } from '~/lib/live';
import { formatMoney } from '~/lib/format';
import { useMe } from '~/lib/session';

/** What a guest sees after scanning: who we are, then their phone number, then the menu. */
export function QrOrder({ publicId }: { publicId: string }) {
  const greeting = useQuery({ queryKey: ['qr', publicId], retry: false, queryFn: () => unwrap(api.GET('/qr/{publicId}', { params: { path: { publicId } } })) });
  return (
    <main className="mx-auto max-w-3xl px-5 py-8">
      <QueryView query={greeting}>{(g) => (
        <>
          <header className="mb-8 flex items-center gap-4">
            {g.logoUrl && <img src={g.logoUrl} alt="" width={64} height={64} className="size-16 rounded-card object-contain" />}
            <div><h1 className="text-3xl font-bold">{g.restaurantName}</h1>{g.branchName && <p className="text-ink-soft">{g.branchName}</p>}</div>
          </header>
          {g.branches.length === 0 ? <Notice>We are closed right now. Please ask the staff for help.</Notice> : <Entry publicId={publicId} greeting={g} />}
        </>
      )}</QueryView>
    </main>
  );
}

function Entry({ publicId, greeting }: { publicId: string; greeting: Schemas['QrGreeting'] }) {
  const me = useMe();
  if (me.isPending) return <Loading />;
  if (!me.data) {
    return <section className="max-w-md"><h2 className="mb-1 text-xl font-bold">See the menu</h2><p className="mb-6 text-ink-soft">Confirm your mobile number to see the menu and order.</p><SignIn only="code" onDone={() => {}} /></section>;
  }
  if (me.data.experience.kind !== 'CUSTOMER') {
    return <Notice>You are signed in to your work account. Sign out, or use another phone, to order as a guest.</Notice>;
  }
  return <Visit publicId={publicId} branches={greeting.branches} />;
}

function Visit({ publicId, branches }: { publicId: string; branches: Schemas['BranchName'][] }) {
  const [branchId, setBranch] = useState(branches.length === 1 ? branches[0]!.id : '');
  const join = useMutation({ mutationFn: (id: string) => unwrap(api.POST('/qr/{publicId}/sessions', { params: { path: { publicId } }, body: { branchId: id } })) });
  const { mutate } = join;
  useEffect(() => { if (branchId) mutate(branchId); }, [branchId, mutate]);
  if (join.data) return <Table visit={join.data} />;
  if (!branchId) return <Choice label="Which branch are you at?" value="" onChange={(e) => setBranch(e.target.value)}><option value="">Choose a branch</option>{branches.map((b) => <option key={b.id} value={b.id}>{b.name}</option>)}</Choice>;
  if (join.isError) return <div className="space-y-3"><Notice tone="error">{join.error.message}</Notice><Button look="secondary" onClick={() => mutate(branchId)}>Try again</Button></div>;
  return <Loading label="Opening the menu" />;
}

const remembered = (key: string): string[] => { try { return JSON.parse(sessionStorage.getItem(key) ?? '[]') as string[]; } catch { return []; } };

function Table({ visit }: { visit: Schemas['TableSession'] }) {
  const cart = useCart();
  const key = `orders:${visit.sessionId ?? visit.branchId}`;
  const [ids, setIds] = useState(() => remembered(key));
  const placed = (o: Schemas['Order']) => {
    const next = [o.id, ...ids];
    setIds(next);
    try { sessionStorage.setItem(key, JSON.stringify(next)); } catch { /* private mode: the list lasts until the page closes */ }
    window.scrollTo({ top: 0 });
  };
  const count = cart.lines.reduce((n, l) => n + l.quantity, 0);
  return (
    <div className="space-y-8">
      <p className="text-lg font-semibold">{visit.tableLabel ? `You are at table ${visit.tableLabel}` : 'Order to take away'}</p>
      {ids.length > 0 && <LiveProvider>{ids.map((id) => <MyOrder key={id} id={id} />)}</LiveProvider>}
      <MenuPicker menu={visit.menu} cart={cart} />
      {/* Stays at the bottom of the screen until the cart itself comes into view. */}
      {count > 0 && <a href="#cart" className="sticky bottom-4 mx-auto flex min-h-14 max-w-md items-center justify-center rounded-control bg-ink font-semibold text-bg">Review {count} {count === 1 ? 'item' : 'items'}</a>}
      <section id="cart" aria-label="Your order" className="rounded-card border border-line bg-surface p-5">
        <h2 className="mb-3 text-xl font-bold">Your order</h2>
        <PlaceOrder cart={cart} label="Place order" where={{ branchId: visit.branchId, fulfilment: visit.sessionId ? 'DINE_IN' : 'TAKEAWAY', tableSessionId: visit.sessionId }} onPlaced={placed} />
        <p className="mt-3 text-sm text-ink-soft">Pay at the restaurant.</p>
      </section>
    </div>
  );
}

function MyOrder({ id }: { id: string }) {
  // Live updates tell the guest when the kitchen moves; without them it asks every few seconds.
  const poll = usePollWhenOffline(5_000);
  const q = useQuery({ queryKey: ['orders', 'mine', id], queryFn: () => unwrap(api.GET('/orders/{id}', { params: { path: { id } } })), refetchInterval: (query) => (query.state.data && finished.includes(query.state.data.status) ? false : poll) });
  const cancel = useMutation({ mutationFn: (version: number) => unwrap(api.POST('/orders/{id}/transitions', { params: { path: { id } }, body: { to: 'CANCELLED', version } })), onSettled: () => q.refetch() });
  return (
    <QueryView query={q}>{(o) => (
      <section aria-label={`Order ${o.number}`} className="overflow-hidden rounded-card border border-line bg-surface">
        <div role="status"><h2 className={`px-4 py-3 text-lg font-bold ${statusLook[o.status] ?? 'border-b border-line'}`}>{o.status === 'CREATED' ? 'Sent. Waiting for the restaurant' : statusWords[o.status]}</h2></div>
        <div className="space-y-2 p-4">
          <p className="text-ink-soft">Order {o.number}</p>
          <ul>{o.lines.map((l) => <li key={l.id}>{l.quantity} × {l.name}</li>)}</ul>
          {o.statusReason && <p>{o.statusReason}</p>}
          <p className="font-bold">{formatMoney(o.total)}</p>
          <Link to={`/orders/${o.id}`} className="inline-flex min-h-12 items-center font-semibold underline">Follow this order</Link>
          {cancel.isError && <Notice tone="error">{cancel.error.message}</Notice>}
          {o.allowedNext.includes('CANCELLED') && <Button look="secondary" busy={cancel.isPending} onClick={() => cancel.mutate(o.version)}>Cancel this order</Button>}
        </div>
      </section>
    )}</QueryView>
  );
}
