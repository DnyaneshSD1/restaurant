import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { useNavigate, useSearchParams } from 'react-router';
import { QueryView } from '~/components/query-view';
import { Button, Choice, Field, Notice, PageTitle } from '~/components/ui';
import { useFeature } from '~/lib/plan';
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
  const delivery = tableId === 'DELIVERY';
  const canDeliver = useFeature('delivery.own').included;
  const [address, setAddress] = useState<Address>(blankAddress);
  const addressProblem = delivery ? problemIn(address) : undefined;
  return (
    <>
      <PageTitle>New order</PageTitle>
      {branches.isSuccess && open.length === 0 ? <Notice>Open a branch first. Orders need one.</Notice> : (
        <div className="grid gap-8 lg:grid-cols-[minmax(0,1fr)_22rem]">
          <div className="space-y-6">
            <div className="grid gap-4 sm:grid-cols-2">
              {open.length > 1 && <Choice label="Branch" value={branchId} onChange={(e) => { setChosen(e.target.value); setTable(''); cart.clear(); }}>{open.map((b) => <option key={b.id} value={b.id}>{b.name}</option>)}</Choice>}
              <Choice label="For" value={tableId} onChange={(e) => setTable(e.target.value)}>
                <option value="">Choose a table</option><option value="TAKEAWAY">Takeaway</option>{canDeliver && <option value="DELIVERY">Delivery</option>}
                {here.map((t) => <option key={t.id} value={t.id}>Table {t.label}</option>)}
              </Choice>
            </div>
            {delivery && <AddressForm address={address} onChange={setAddress} />}
            {branchId && <QueryView query={menu}>{(m) => <MenuPicker menu={m} cart={cart} />}</QueryView>}
          </div>
          <aside aria-label="This order" className="self-start rounded-card border border-line bg-surface p-5 lg:sticky lg:top-6">
            <h2 className="mb-3 text-xl font-bold">This order</h2>
            <PlaceOrder cart={cart} label="Send to the kitchen" missing={!tableId ? 'Choose a table, takeaway or delivery.' : addressProblem}
              where={delivery ? { branchId, fulfilment: 'DELIVERY', deliveryAddress: addressProblem ? undefined : cleanAddress(address) } : { branchId, fulfilment: takeaway ? 'TAKEAWAY' : 'DINE_IN', tableId: takeaway || !tableId ? undefined : tableId }}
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

type Address = { name: string; phone: string; line1: string; line2: string; landmark: string; city: string; pinCode: string };
const blankAddress: Address = { name: '', phone: '', line1: '', line2: '', landmark: '', city: '', pinCode: '' };

/** The first thing missing from a delivery address, in words, or nothing when it is complete. */
export function problemIn(a: Address): string | undefined {
  if (!a.name.trim()) return "Enter the guest's name.";
  if (!/^[6-9]\d{9}$/.test(a.phone)) return 'Enter a 10-digit mobile number for the rider to call.';
  if (!a.line1.trim()) return 'Enter the street address.';
  if (!a.city.trim()) return 'Enter the city.';
  if (!/^[1-9][0-9]{5}$/.test(a.pinCode)) return 'Enter a 6-digit PIN code.';
  return undefined;
}

const cleanAddress = (a: Address): Schemas['DeliveryAddress'] => ({ name: a.name.trim(), phone: `+91${a.phone}`, line1: a.line1.trim(), line2: a.line2.trim() || undefined,
  landmark: a.landmark.trim() || undefined, city: a.city.trim(), pinCode: a.pinCode });

/** Where a phone order goes. The PIN code decides the zone, its fee and its minimum order. */
function AddressForm({ address: a, onChange }: { address: Address; onChange: (a: Address) => void }) {
  const set = (k: keyof Address, v: string) => onChange({ ...a, [k]: v });
  return (
    <fieldset className="grid gap-4 rounded-card border border-line bg-surface p-4 sm:grid-cols-2">
      <legend className="px-1 text-lg font-bold">Deliver to</legend>
      <Field label="Guest's name" autoComplete="off" value={a.name} maxLength={80} onChange={(e) => set('name', e.target.value)} />
      <Field label="Mobile number" inputMode="numeric" hint="10 digits, for the rider" value={a.phone} onChange={(e) => set('phone', e.target.value.replace(/\D/g, '').slice(0, 10))} />
      <Field label="Street address" value={a.line1} maxLength={200} onChange={(e) => set('line1', e.target.value)} />
      <Field label="Flat, floor or building" value={a.line2} maxLength={200} onChange={(e) => set('line2', e.target.value)} />
      <Field label="Landmark" value={a.landmark} maxLength={120} onChange={(e) => set('landmark', e.target.value)} />
      <Field label="City" value={a.city} maxLength={80} onChange={(e) => set('city', e.target.value)} />
      <Field label="PIN code" inputMode="numeric" value={a.pinCode} onChange={(e) => set('pinCode', e.target.value.replace(/\D/g, '').slice(0, 6))} />
    </fieldset>
  );
}
