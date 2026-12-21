import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { useNavigate, useSearchParams } from 'react-router';
import { QueryView } from '~/components/query-view';
import { Button, Choice, Notice, PageTitle } from '~/components/ui';
import { api, unwrap, type Schemas } from '~/lib/api';
import { asInput, CartLines, MenuPicker, useCart } from './menu-picker';
import { PlaceOrder } from './place-order';
import { place, useBranches, useTables } from './shared';

const useBranchMenu = (branchId: string) => useQuery({ queryKey: ['branch-menu', branchId], enabled: !!branchId, queryFn: () => unwrap(api.GET('/branches/{branchId}/menu', { params: { path: { branchId } } })) });

export function NewOrder() {
  const [params] = useSearchParams();
  const orderId = params.get('order');
  return orderId ? <AddToOrder id={orderId} /> : <TakeOrder firstTable={params.get('table') ?? ''} />;
}

function TakeOrder({ firstTable }: { firstTable: string }) {
  const branches = useBranches();
  const tables = useTables();
  const navigate = useNavigate();
  const queries = useQueryClient();
  const cart = useCart();
  const [chosen, setChosen] = useState('');
  const [tableId, setTable] = useState(firstTable);
  const open = branches.data?.filter((b) => b.status === 'OPEN') ?? [];
  const branchId = chosen || tables.data?.find((t) => t.id === firstTable)?.branchId || open[0]?.id || '';
  const menu = useBranchMenu(branchId);
  const here = tables.data?.filter((t) => t.branchId === branchId && t.active) ?? [];
  const takeaway = tableId === 'TAKEAWAY';
  return (
    <>
      <PageTitle>New order</PageTitle>
      {branches.isSuccess && open.length === 0 ? <Notice>Open a branch first. Orders need one.</Notice> : (
        <div className="grid gap-8 lg:grid-cols-[minmax(0,1fr)_22rem]">
          <div className="space-y-6">
            <div className="grid gap-4 sm:grid-cols-2">
              {open.length > 1 && <Choice label="Branch" value={branchId} onChange={(e) => { setChosen(e.target.value); setTable(''); cart.clear(); }}>{open.map((b) => <option key={b.id} value={b.id}>{b.name}</option>)}</Choice>}
              <Choice label="For" value={tableId} onChange={(e) => setTable(e.target.value)}>
                <option value="">Choose a table</option><option value="TAKEAWAY">Takeaway</option>
                {here.map((t) => <option key={t.id} value={t.id}>Table {t.label}</option>)}
              </Choice>
            </div>
            {branchId && <QueryView query={menu}>{(m) => <MenuPicker menu={m} cart={cart} />}</QueryView>}
          </div>
          <aside aria-label="This order" className="self-start rounded-card border border-line bg-surface p-5 lg:sticky lg:top-6">
            <h2 className="mb-3 text-xl font-bold">This order</h2>
            <PlaceOrder cart={cart} label="Send to the kitchen" missing={tableId ? undefined : 'Choose a table or takeaway.'} where={{ branchId, fulfilment: takeaway ? 'TAKEAWAY' : 'DINE_IN', tableId: takeaway || !tableId ? undefined : tableId }}
              onPlaced={() => { void queries.invalidateQueries({ queryKey: ['orders'] }); void queries.invalidateQueries({ queryKey: ['tables'] }); void navigate('/restaurant/orders'); }} />
          </aside>
        </div>
      )}
    </>
  );
}

function AddToOrder({ id }: { id: string }) {
  const order = useQuery({ queryKey: ['orders', 'one', id], queryFn: () => unwrap(api.GET('/orders/{id}', { params: { path: { id } } })) });
  return <QueryView query={order}>{(o) => <AddItems order={o} />}</QueryView>;
}

function AddItems({ order }: { order: Schemas['Order'] }) {
  const cart = useCart();
  const navigate = useNavigate();
  const queries = useQueryClient();
  const menu = useBranchMenu(order.branchId);
  const add = useMutation({
    mutationFn: () => unwrap(api.POST('/orders/{id}/lines', { params: { path: { id: order.id } }, body: { version: order.version, lines: asInput(cart.lines) } })),
    onSuccess: async () => { await queries.invalidateQueries({ queryKey: ['orders'] }); void navigate('/restaurant/orders'); },
  });
  return (
    <>
      <PageTitle>Add to {place(order)}, {order.number}</PageTitle>
      <div className="grid gap-8 lg:grid-cols-[minmax(0,1fr)_22rem]">
        <QueryView query={menu}>{(m) => <MenuPicker menu={m} cart={cart} />}</QueryView>
        <aside aria-label="Items to add" className="self-start rounded-card border border-line bg-surface p-5 lg:sticky lg:top-6">
          <h2 className="mb-3 text-xl font-bold">Items to add</h2>
          <CartLines cart={cart} />
          {add.isError && <Notice tone="error">{add.error.message}</Notice>}
          <Button className="mt-4 w-full" busy={add.isPending} disabled={cart.lines.length === 0} onClick={() => add.mutate()}>Add to the order</Button>
        </aside>
      </div>
    </>
  );
}
