import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link } from 'react-router';
import { PagedList } from '~/components/paged';
import { QueryView } from '~/components/query-view';
import { ReasonDialog } from '~/components/reason-dialog';
import { Button, Choice, Dialog, Notice, PageTitle } from '~/components/ui';
import { api, body, unwrap, type Schemas } from '~/lib/api';
import { formatMoney, formatTime, when } from '~/lib/format';
import { usePollWhenOffline } from '~/lib/live';
import { useCan } from '~/lib/session';
import { place, statusLook, statusWords, useBranches, type Status } from './shared';

type Order = Schemas['Order'];
const actions: Partial<Record<Status, string>> = { CONFIRMED: 'Confirm', ACCEPTED: 'Accept', PREPARING: 'Start cooking', READY: 'Mark ready', COMPLETED: 'Complete', CANCELLED: 'Cancel', REJECTED: 'Reject' };
const move = (o: Order, to: Status, reason?: string) => unwrap(api.POST('/orders/{id}/transitions', { params: { path: { id: o.id } }, body: { to, reason, version: o.version } }));

export function Orders() {
  const can = useCan();
  const branches = useBranches();
  const [branchId, setBranch] = useState('');
  const [live, setLive] = useState(true);
  return (
    <>
      <PageTitle action={can('order.create') && <Link to="/restaurant/orders/new" className="flex min-h-12 items-center rounded-control bg-accent px-5 font-semibold text-on-accent">New order</Link>}>Orders</PageTitle>
      <div className="mb-6 flex flex-wrap items-end gap-4">
        <div role="group" aria-label="Which orders" className="grid grid-cols-2 overflow-hidden rounded-control border border-line">
          {[true, false].map((v) => <button key={String(v)} type="button" aria-pressed={live === v} onClick={() => setLive(v)} className={`min-h-12 px-5 font-semibold ${live === v ? 'bg-ink text-bg' : 'bg-surface'}`}>{v ? 'Open now' : 'All orders'}</button>)}
        </div>
        {(branches.data?.length ?? 0) > 1 && <Choice label="Branch" value={branchId} onChange={(e) => setBranch(e.target.value)}><option value="">All my branches</option>{branches.data?.map((b) => <option key={b.id} value={b.id}>{b.name}</option>)}</Choice>}
      </div>
      {live ? <LiveOrders branchId={branchId || undefined} /> : (
        <PagedList<Order> queryKey={['orders', 'all', branchId]} empty="No orders yet." load={(cursor) => body(api.GET('/orders', { params: { query: { cursor, branchId: branchId || undefined } } }))}>
          {(o) => <li key={o.id} className="py-4"><OrderCard order={o} /></li>}
        </PagedList>
      )}
    </>
  );
}

function LiveOrders({ branchId }: { branchId?: string }) {
  // Live updates refresh this list; while they are down it asks again every few seconds.
  const poll = usePollWhenOffline(5_000);
  const q = useQuery({ queryKey: ['orders', 'live', branchId ?? ''], refetchInterval: poll, queryFn: () => body(api.GET('/orders', { params: { query: { live: true, branchId, limit: 100 } } })) });
  return (
    <QueryView query={q}>{({ data, nextCursor }) => data.length === 0 ? <p className="py-8 text-ink-soft">No open orders. New ones appear here by themselves.</p> : (
      <>
        {nextCursor && <Notice>Showing the newest 100 open orders. Complete finished ones to see the rest.</Notice>}
        <ul className="grid items-start gap-4 xl:grid-cols-2">{data.map((o) => <li key={o.id}><OrderCard order={o} /></li>)}</ul>
      </>
    )}</QueryView>
  );
}

export function OrderCard({ order: o }: { order: Order }) {
  const queries = useQueryClient();
  const can = useCan();
  const [asking, setAsking] = useState<Status | null>(null);
  const [history, setHistory] = useState(false);
  const refresh = () => Promise.all([queries.invalidateQueries({ queryKey: ['orders'] }), queries.invalidateQueries({ queryKey: ['tables'] })]);
  const go = useMutation({ mutationFn: (to: Status) => move(o, to), onSettled: refresh });
  const extra = can('order.create') && ['CREATED', 'CONFIRMED'].includes(o.status);
  return (
    <article aria-label={`Order ${o.number}, ${place(o)}, ${statusWords[o.status]}`} className="overflow-hidden rounded-card border border-line bg-surface">
      <header className={`flex flex-wrap items-baseline justify-between gap-x-3 px-4 py-3 ${statusLook[o.status] ?? 'border-b border-line'}`}><h2 className="text-xl font-bold">{place(o)}</h2><span className="font-semibold">{statusWords[o.status]}</span></header>
      <div className="space-y-3 p-4">
        <p className="text-ink-soft">{o.number}, {formatTime(o.createdAt)}{o.customerName && `, ${o.customerName}`}</p>
        <ul className="space-y-1">
          {o.lines.map((l) => (
            <li key={l.id} className="grid grid-cols-[2rem_1fr_auto] gap-x-2"><strong>{l.quantity}</strong>
              <span>{l.name}{l.choices.length > 0 && <span className="block text-sm text-ink-soft">{l.choices.join(', ')}</span>}{l.instructions && <span className="block font-semibold text-danger">{l.instructions}</span>}</span>
              <span>{formatMoney(l.lineTotal)}</span></li>
          ))}
        </ul>
        {o.notes && <p className="font-semibold">Note: {o.notes}</p>}
        {o.statusReason && <p>Reason: {o.statusReason}</p>}
        <p className="flex justify-between border-t border-line pt-3 text-lg font-bold"><span>Total with tax</span><span>{formatMoney(o.total)}</span></p>
        {go.isError && <Notice tone="error">{go.error.message}</Notice>}
        <div className="flex flex-wrap gap-2">
          {o.allowedNext.map((to) => {
            const bad = to === 'CANCELLED' || to === 'REJECTED';
            return <Button key={to} look={bad ? 'secondary' : 'primary'} busy={go.isPending} onClick={() => (bad ? setAsking(to) : go.mutate(to))} aria-label={`${actions[to]} order ${o.number}`}>{actions[to]}</Button>;
          })}
          {extra && <Link to={`/restaurant/orders/new?order=${o.id}`} className="flex min-h-12 items-center rounded-control border border-line px-5 font-semibold" aria-label={`Add items to order ${o.number}`}>Add items</Link>}
          <button type="button" className="min-h-12 px-2 underline" onClick={() => setHistory(true)} aria-label={`History of order ${o.number}`}>History</button>
        </div>
      </div>
      {asking && <ReasonDialog title={`${actions[asking]} order ${o.number}?`} text={asking === 'REJECTED' ? 'The kitchen will not make this order.' : 'The kitchen stops work on this order.'} label={`${actions[asking]} order`} danger
        act={(reason) => move(o, asking, reason)} onClose={() => setAsking(null)} onDone={() => { setAsking(null); void refresh(); }} />}
      {history && <History order={o} onClose={() => setHistory(false)} />}
    </article>
  );
}

function History({ order, onClose }: { order: Order; onClose: () => void }) {
  const q = useQuery({ queryKey: ['orders', 'events', order.id, order.version], queryFn: () => unwrap(api.GET('/orders/{id}/events', { params: { path: { id: order.id } } })) });
  return (
    <Dialog title={`Order ${order.number}`} onClose={onClose}>
      <QueryView query={q}>{(events) => <ol className="space-y-3">{events.map((e) => <li key={e.seq}><strong>{statusWords[e.to as Status]}</strong><span className="block text-ink-soft">{when(e.at)}{e.actorName && `, ${e.actorName}`}</span>{e.reason}</li>)}</ol>}</QueryView>
      <Button look="secondary" onClick={onClose}>Close</Button>
    </Dialog>
  );
}
