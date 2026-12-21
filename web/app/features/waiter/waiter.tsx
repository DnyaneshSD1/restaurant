import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link } from 'react-router';
import { QueryView } from '~/components/query-view';
import { TableTile, type TableState } from '~/components/table-tile';
import { Button, Dialog, Field, Notice, PageTitle } from '~/components/ui';
import { api, body, unwrap, type Schemas } from '~/lib/api';
import { formatMoney, formatTime } from '~/lib/format';
import { usePollWhenOffline } from '~/lib/live';
import { useCan } from '~/lib/session';
import { OrderCard } from '../restaurant/orders';
import { finished, place, useBranches, useTables } from '../restaurant/shared';

type Order = Schemas['Order'];
type Table = Schemas['Table'];

/** What a table needs most, so the floor reads at a glance. */
export function tableState(t: Table, orders: Order[]): TableState {
  if (t.billRequestedAt) return 'BILL';
  if (orders.some((o) => o.status === 'READY')) return 'READY';
  if (orders.length > 0) return 'ORDERED';
  return t.openSessionId ? 'SEATED' : 'FREE';
}

/** The waiter's floor: tables, food waiting to go out, and a quick menu search. */
export function Waiter() {
  const poll = usePollWhenOffline(10_000);
  const tables = useTables();
  const orders = useQuery({ queryKey: ['orders', 'live', ''], refetchInterval: poll, queryFn: () => body(api.GET('/orders', { params: { query: { live: true, limit: 100 } } })) });
  const [open, setOpen] = useState<Table | null>(null);
  const live = (orders.data?.data ?? []).filter((o) => !finished.includes(o.status));
  const ready = live.filter((o) => o.status === 'READY');
  const mineFirst = (list: Table[]) => [...list].sort((a, b) => Number(isMine(b)) - Number(isMine(a)) || a.label.localeCompare(b.label, 'en', { numeric: true }));
  return (
    <>
      <PageTitle action={<Link to="/restaurant/orders/new" className="flex min-h-12 items-center rounded-control bg-accent px-5 font-semibold text-on-accent">New order</Link>}>Floor</PageTitle>
      <section aria-labelledby="ready" className="mb-10">
        <h2 id="ready" className="mb-3 text-xl font-bold">Ready to serve <span className="text-ink-soft">({ready.length})</span></h2>
        {ready.length === 0 ? <p className="text-ink-soft">Nothing waiting at the pass.</p> : (
          <ul className="grid gap-3 sm:grid-cols-2 xl:grid-cols-3">{ready.map((o) => <li key={o.id} className="flex min-h-16 items-center justify-between gap-3 rounded-card border-2 border-ready bg-surface px-4 font-semibold"><span className="text-lg">{place(o)}</span><span>{o.number}, placed {formatTime(o.createdAt)}</span></li>)}</ul>
        )}
      </section>
      <section aria-labelledby="tables" className="mb-10">
        <h2 id="tables" className="mb-3 text-xl font-bold">Tables</h2>
        <QueryView query={tables}>{(list) => list.length === 0 ? <p className="text-ink-soft">No tables yet. A manager adds them under Tables and QR.</p> : (
          <ul className="grid grid-cols-2 gap-3 sm:grid-cols-3 lg:grid-cols-4 xl:grid-cols-6">
            {mineFirst(list.filter((t) => t.active)).map((t) => {
              const here = live.filter((o) => o.tableLabel === t.label && o.branchId === t.branchId);
              return (
                <li key={t.id} className="relative">
                  <TableTile label={t.label} seats={t.seats} state={tableState(t, here)} total={here.length ? here.reduce((s, o) => s + o.total, 0) : undefined} onOpen={() => setOpen(t)} />
                  {isMine(t) && <span className="pointer-events-none absolute right-2 top-10 text-sm font-semibold">Yours</span>}
                </li>
              );
            })}
          </ul>
        )}</QueryView>
      </section>
      <MenuSearch />
      {open && <TableDialog table={open} orders={live.filter((o) => o.tableLabel === open.label && o.branchId === open.branchId)} onClose={() => setOpen(null)} />}
    </>
  );
}

const isMine = (t: Table) => t.mine === true;

function TableDialog({ table, orders, onClose }: { table: Table; orders: Order[]; onClose: () => void }) {
  const can = useCan();
  const queries = useQueryClient();
  const ask = useMutation({
    mutationFn: () => body(api.POST('/orders/{id}/bill-request', { params: { path: { id: orders[0]!.id } } })),
    onSuccess: () => queries.invalidateQueries({ queryKey: ['tables'] }),
  });
  return (
    <Dialog title={`Table ${table.label}`} onClose={onClose} wide>
      {orders.length === 0 ? <p className="text-ink-soft">No open orders at this table.</p> : <ul className="max-h-[55dvh] space-y-3 overflow-y-auto">{orders.map((o) => <li key={o.id}><OrderCard order={o} /></li>)}</ul>}
      {ask.isSuccess && <Notice tone="success">The till has been told.</Notice>}
      {ask.isError && <Notice tone="error">{ask.error.message}</Notice>}
      <div className="flex flex-wrap gap-2">
        {can('order.create') && <Link to={`/restaurant/orders/new?table=${table.id}`} className="flex min-h-12 items-center rounded-control bg-accent px-5 font-semibold text-on-accent">New order for {table.label}</Link>}
        {can('bill.request') && orders.length > 0 && <Button look="secondary" busy={ask.isPending} disabled={!!table.billRequestedAt || ask.isSuccess} onClick={() => ask.mutate()}>{table.billRequestedAt ? 'Bill asked for' : 'Ask the till for the bill'}</Button>}
        <Button look="secondary" onClick={onClose}>Close</Button>
      </div>
    </Dialog>
  );
}

/** Finds a dish fast when a guest asks: price, what is in it, and whether it is available now. */
function MenuSearch() {
  const branches = useBranches();
  const [text, setText] = useState('');
  const branchId = branches.data?.find((b) => b.status === 'OPEN')?.id ?? branches.data?.[0]?.id;
  const menu = useQuery({ queryKey: ['branch-menu', branchId], enabled: !!branchId, queryFn: () => unwrap(api.GET('/branches/{branchId}/menu', { params: { path: { branchId: branchId! } } })) });
  const term = text.trim().toLowerCase();
  return (
    <section aria-labelledby="search" className="max-w-xl">
      <h2 id="search" className="mb-3 text-xl font-bold">Find a dish</h2>
      <Field label="Dish name" type="search" value={text} onChange={(e) => setText(e.target.value)} hint="Type at least two letters." />
      {term.length >= 2 && (
        <div className="mt-3">
          <QueryView query={menu}>{(m) => {
            const found = m.categories.flatMap((c) => c.items).filter((i) => i.name.toLowerCase().includes(term)).slice(0, 10);
            return found.length === 0 ? <p className="text-ink-soft">No dish matches “{text.trim()}”.</p> : (
              <ul className="divide-y divide-line rounded-card border border-line bg-surface">
                {found.map((i) => (
                  <li key={i.id} className="flex min-h-14 items-center justify-between gap-3 px-4">
                    <span><strong>{i.name}</strong><span className="block text-sm text-ink-soft">{i.diet === 'VEG' ? 'Veg' : i.diet === 'EGG' ? 'Contains egg' : 'Non-veg'}{i.allergens.length > 0 && `. Allergens: ${i.allergens.join(', ')}`}</span></span>
                    <span className="text-right">{formatMoney(i.price)}<span className={`block text-sm font-semibold ${i.available ? 'text-ready' : 'text-danger'}`}>{i.available ? 'Available' : 'Not available now'}</span></span>
                  </li>
                ))}
              </ul>
            );
          }}</QueryView>
        </div>
      )}
    </section>
  );
}
