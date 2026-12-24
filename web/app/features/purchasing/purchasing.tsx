import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { PagedList } from '~/components/paged';
import { QueryView } from '~/components/query-view';
import { ReasonDialog } from '~/components/reason-dialog';
import { Button, Check, Choice, Dialog, Field, Notice, PageTitle } from '~/components/ui';
import { api, body, unwrap, type Schemas } from '~/lib/api';
import { formatMoney, toPaise, toRupees, when } from '~/lib/format';
import { PlanGate } from '~/lib/plan';
import { useCan } from '~/lib/session';
import { toQuantity, unitsFor } from '~/lib/stock';
import { useBranches } from '../restaurant/shared';

type Supplier = Schemas['Supplier'];
type PO = Schemas['PurchaseOrder'];
const statusWords: Record<PO['status'] & string, string> = { DRAFT: 'Draft', SENT: 'Sent', PART_RECEIVED: 'Partly received', RECEIVED: 'Received', CANCELLED: 'Cancelled' };

/** Suppliers and what is bought from them; goods received here go straight into stock. */
export function Purchasing() {
  const [tab, setTab] = useState<'Orders' | 'Suppliers'>('Orders');
  return (
    <>
      <PageTitle>Purchasing</PageTitle>
      <PlanGate feature="inventory.purchasing" what="Suppliers and purchase orders">
        <div role="tablist" aria-label="Purchasing" className="mb-6 flex gap-1">
          {(['Orders', 'Suppliers'] as const).map((t) => <button key={t} type="button" role="tab" aria-selected={tab === t} onClick={() => setTab(t)} className={`min-h-12 rounded-control px-4 font-semibold ${tab === t ? 'bg-ink text-bg' : 'border border-line bg-surface'}`}>{t}</button>)}
        </div>
        <div role="tabpanel" aria-label={tab}>{tab === 'Orders' ? <Orders /> : <Suppliers />}</div>
      </PlanGate>
    </>
  );
}

const useSuppliers = () => useQuery({ queryKey: ['suppliers'], queryFn: () => unwrap(api.GET('/suppliers')) });

function Suppliers() {
  const q = useSuppliers();
  const [editing, setEditing] = useState<Supplier | 'new' | null>(null);
  return (
    <>
      <Button className="mb-4" onClick={() => setEditing('new')}>Add a supplier</Button>
      <QueryView query={q}>{(list) => list.length === 0 ? <p className="text-ink-soft">No suppliers yet.</p> : (
        <ul className="divide-y divide-line rounded-card border border-line bg-surface">
          {list.map((s) => (
            <li key={s.id} className="flex min-h-14 flex-wrap items-center justify-between gap-3 px-4 py-2">
              <span className={s.archived ? 'text-ink-soft' : ''}><strong>{s.name}</strong>{s.archived && ', archived'}<span className="block text-sm text-ink-soft">{[s.phone, s.email, s.gstin && `GSTIN ${s.gstin}`].filter(Boolean).join(' · ')}</span></span>
              <Button look="secondary" aria-label={`Change ${s.name}`} onClick={() => setEditing(s)}>Change</Button>
            </li>
          ))}
        </ul>
      )}</QueryView>
      {editing && <SupplierForm supplier={editing === 'new' ? undefined : editing} onClose={() => setEditing(null)} />}
    </>
  );
}

function SupplierForm({ supplier, onClose }: { supplier?: Supplier; onClose: () => void }) {
  const queries = useQueryClient();
  const [f, setF] = useState({ name: supplier?.name ?? '', phone: supplier?.phone?.replace(/^\+91/, '') ?? '', email: supplier?.email ?? '', gstin: supplier?.gstin ?? '', address: supplier?.address ?? '', archived: !!supplier?.archived });
  const phoneOk = !f.phone || /^[6-9]\d{9}$/.test(f.phone);
  const gstinOk = !f.gstin || /^[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]$/.test(f.gstin);
  const save = useMutation({
    mutationFn: () => {
      const b = { name: f.name.trim(), phone: f.phone ? `+91${f.phone}` : undefined, email: f.email.trim() || undefined, gstin: f.gstin || undefined, address: f.address.trim() || undefined, archived: f.archived };
      return supplier?.id ? unwrap(api.PUT('/suppliers/{id}', { params: { path: { id: supplier.id } }, body: b })) : unwrap(api.POST('/suppliers', { body: b }));
    },
    onSuccess: () => { void queries.invalidateQueries({ queryKey: ['suppliers'] }); onClose(); },
  });
  return (
    <Dialog title={supplier ? `Change ${supplier.name}` : 'Add a supplier'} onClose={onClose}>
      <Field label="Name" value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} maxLength={120} />
      <Field label="Mobile number" inputMode="numeric" hint="10 digits" value={f.phone} onChange={(e) => setF({ ...f, phone: e.target.value.replace(/\D/g, '').slice(0, 10) })} error={phoneOk ? undefined : 'Enter a 10-digit Indian mobile number.'} />
      <Field label="Email" type="email" value={f.email} onChange={(e) => setF({ ...f, email: e.target.value })} />
      <Field label="GSTIN" value={f.gstin} onChange={(e) => setF({ ...f, gstin: e.target.value.toUpperCase().slice(0, 15) })} error={gstinOk ? undefined : 'Enter a 15-character GSTIN.'} />
      <Field label="Address" value={f.address} onChange={(e) => setF({ ...f, address: e.target.value })} maxLength={300} />
      {supplier && <Check label="Archived" hint="No new orders to this supplier; past ones stay." checked={f.archived} onChange={(e) => setF({ ...f, archived: e.target.checked })} />}
      {save.isError && <Notice tone="error">{save.error.message}</Notice>}
      <div className="flex gap-3"><Button busy={save.isPending} disabled={!f.name.trim() || !phoneOk || !gstinOk} onClick={() => save.mutate()}>Save</Button><Button look="secondary" onClick={onClose}>Cancel</Button></div>
    </Dialog>
  );
}

function Orders() {
  const branches = useBranches();
  const [status, setStatus] = useState('');
  const [open, setOpen] = useState<string | 'new' | null>(null);
  return (
    <>
      <div className="mb-4 flex flex-wrap items-end gap-4">
        <Button onClick={() => setOpen('new')}>New purchase order</Button>
        <div className="w-56"><Choice label="Show" value={status} onChange={(e) => setStatus(e.target.value)}><option value="">All orders</option>{Object.entries(statusWords).map(([k, v]) => <option key={k} value={k}>{v}</option>)}</Choice></div>
      </div>
      <PagedList<PO> queryKey={['purchase-orders', status]} empty="No purchase orders yet." load={(cursor) => body(api.GET('/purchase-orders', { params: { query: { cursor, status: (status || undefined) as PO['status'] } } }))}>
        {(p) => (
          <li key={p.id}>
            <button type="button" onClick={() => setOpen(p.id!)} className="flex min-h-14 w-full flex-wrap items-center justify-between gap-3 py-3 text-left">
              <span><strong>{p.supplierName}</strong> <span className="text-sm">{statusWords[p.status!]}</span><span className="block text-sm text-ink-soft">{(branches.data?.length ?? 0) > 1 && `${p.branchName}, `}{when(p.createdAt!)}, {p.lines.length} {p.lines.length === 1 ? 'item' : 'items'}</span></span>
              <strong>{formatMoney(p.total ?? 0)}</strong>
            </button>
          </li>
        )}
      </PagedList>
      {open === 'new' && <OrderForm onClose={() => setOpen(null)} onSaved={(id) => setOpen(id)} />}
      {open && open !== 'new' && <OrderDialog id={open} onClose={() => setOpen(null)} />}
    </>
  );
}

type Draft = { ingredientId: string; quantity: string; unit: string; price: string };
const toDraft = (l: Schemas['PurchaseLine']): Draft => ({ ingredientId: l.ingredientId, quantity: String(l.quantity), unit: l.unit, price: toRupees(l.unitCost) });

function OrderForm({ order, onClose, onSaved }: { order?: PO; onClose: () => void; onSaved: (id: string) => void }) {
  const queries = useQueryClient();
  const branches = useBranches();
  const suppliers = useSuppliers();
  const ingredients = useQuery({ queryKey: ['ingredients'], queryFn: () => unwrap(api.GET('/ingredients')) });
  const [branchId, setBranch] = useState(order?.branchId ?? '');
  const [supplierId, setSupplier] = useState(order?.supplierId ?? '');
  const [expectedOn, setExpected] = useState(order?.expectedOn ?? '');
  const [notes, setNotes] = useState(order?.notes ?? '');
  const [lines, setLines] = useState<Draft[]>(order?.lines.map(toDraft) ?? [{ ingredientId: '', quantity: '', unit: 'kg', price: '' }]);
  const branch = branchId || branches.data?.[0]?.id || '';
  const baseOf = (id: string) => ingredients.data?.find((i) => i.id === id)?.baseUnit ?? 'g';
  const bad = !branch || !supplierId || lines.some((l) => !l.ingredientId || (toQuantity(l.quantity) ?? 0) <= 0 || toPaise(l.price) === null);
  const total = lines.reduce((s, l) => s + Math.round((toQuantity(l.quantity) ?? 0) * (toPaise(l.price) ?? 0)), 0);
  const save = useMutation({
    mutationFn: () => {
      const b = { branchId: branch, supplierId, expectedOn: expectedOn || undefined, notes: notes.trim() || undefined, version: order?.version,
        lines: lines.map((l) => ({ ingredientId: l.ingredientId, quantity: toQuantity(l.quantity)!, unit: l.unit, unitCost: toPaise(l.price)! })) };
      return order?.id ? unwrap(api.PUT('/purchase-orders/{id}', { params: { path: { id: order.id } }, body: b })) : unwrap(api.POST('/purchase-orders', { body: b }));
    },
    onSuccess: (p) => { void queries.invalidateQueries({ queryKey: ['purchase-orders'] }); onSaved(p.id!); },
  });
  const set = (i: number, patch: Partial<Draft>) => setLines(lines.map((l, j) => (j === i ? { ...l, ...patch } : l)));
  return (
    <Dialog title={order ? 'Change the draft' : 'New purchase order'} onClose={onClose} wide>
      <div className="grid gap-3 sm:grid-cols-2">
        <Choice label="Supplier" value={supplierId} onChange={(e) => setSupplier(e.target.value)}><option value="">Choose</option>{suppliers.data?.filter((s) => !s.archived).map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}</Choice>
        {(branches.data?.length ?? 0) > 1 && <Choice label="Deliver to" value={branch} onChange={(e) => setBranch(e.target.value)}>{branches.data?.map((b) => <option key={b.id} value={b.id}>{b.name}</option>)}</Choice>}
        <Field label="Expected on" type="date" value={expectedOn} onChange={(e) => setExpected(e.target.value)} />
      </div>
      <ul className="space-y-3">
        {lines.map((l, i) => (
          <li key={i} className="grid grid-cols-2 items-end gap-2 sm:grid-cols-[minmax(0,1fr)_5.5rem_6.5rem_7rem_auto]">
            <Choice label="Ingredient" value={l.ingredientId} onChange={(e) => set(i, { ingredientId: e.target.value, unit: unitsFor[baseOf(e.target.value)]!.at(-1)!.code })}>
              <option value="">Choose</option>{ingredients.data?.filter((x) => !x.archived).map((x) => <option key={x.id} value={x.id}>{x.name}</option>)}
            </Choice>
            <Field label="Amount" inputMode="decimal" value={l.quantity} onChange={(e) => set(i, { quantity: e.target.value })} />
            <Choice label="Unit" value={l.unit} onChange={(e) => set(i, { unit: e.target.value })}>{unitsFor[baseOf(l.ingredientId)]!.map((u) => <option key={u.code} value={u.code}>{u.label}</option>)}</Choice>
            <Field label={`₹ per ${unitsFor[baseOf(l.ingredientId)]!.find((u) => u.code === l.unit)?.label ?? l.unit}`} inputMode="decimal" value={l.price} onChange={(e) => set(i, { price: e.target.value })} />
            <Button look="secondary" aria-label={`Remove line ${i + 1}`} disabled={lines.length === 1} onClick={() => setLines(lines.filter((_, j) => j !== i))}>×</Button>
          </li>
        ))}
      </ul>
      <Button look="secondary" onClick={() => setLines([...lines, { ingredientId: '', quantity: '', unit: 'kg', price: '' }])}>Add another</Button>
      <Field label="Notes for the supplier" value={notes} onChange={(e) => setNotes(e.target.value)} maxLength={500} />
      <p className="text-lg font-bold">About {formatMoney(total)}</p>
      {save.isError && <Notice tone="error">{save.error.message}</Notice>}
      <div className="flex gap-3"><Button busy={save.isPending} disabled={bad} onClick={() => save.mutate()}>Save draft</Button><Button look="secondary" onClick={onClose}>Cancel</Button></div>
    </Dialog>
  );
}

function OrderDialog({ id, onClose }: { id: string; onClose: () => void }) {
  const queries = useQueryClient();
  const q = useQuery({ queryKey: ['purchase-orders', 'one', id], queryFn: () => unwrap(api.GET('/purchase-orders/{id}', { params: { path: { id } } })) });
  const [mode, setMode] = useState<'view' | 'edit' | 'receive' | 'cancel'>('view');
  const refresh = () => { void queries.invalidateQueries({ queryKey: ['purchase-orders'] }); void queries.invalidateQueries({ queryKey: ['stock'] }); };
  const move = useMutation({
    mutationFn: ({ p, to }: { p: PO; to: 'send' | 'close' }) => unwrap(to === 'send'
      ? api.POST('/purchase-orders/{id}/send', { params: { path: { id } }, body: { version: p.version! } })
      : api.POST('/purchase-orders/{id}/close', { params: { path: { id } }, body: { version: p.version! } })),
    onSuccess: refresh,
  });
  return (
    <QueryView query={q}>{(p) => mode === 'edit' ? <OrderForm order={p} onClose={() => setMode('view')} onSaved={() => { refresh(); setMode('view'); }} />
      : mode === 'receive' ? <ReceiveGoods order={p} onClose={() => setMode('view')} onDone={() => { refresh(); setMode('view'); }} />
      : mode === 'cancel' ? <ReasonDialog title="Cancel this purchase order?" text="The supplier is not told by the app; let them know yourself." label="Cancel order" danger
          act={(reason) => unwrap(api.POST('/purchase-orders/{id}/cancel', { params: { path: { id } }, body: { reason, version: p.version } }))} onClose={() => setMode('view')} onDone={() => { refresh(); setMode('view'); }} />
      : (
        <Dialog title={`${p.supplierName}, ${statusWords[p.status!].toLowerCase()}`} onClose={onClose} wide>
          <p className="text-ink-soft">For {p.branchName}{p.expectedOn && `, expected ${new Intl.DateTimeFormat('en-IN', { dateStyle: 'medium' }).format(new Date(p.expectedOn))}`}{p.cancelReason && `. Cancelled: ${p.cancelReason}`}</p>
          <ul className="divide-y divide-line">
            {p.lines.map((l) => (
              <li key={l.id} className="grid grid-cols-[1fr_auto] gap-x-3 py-2">
                <span><strong>{l.name}</strong><span className="block text-sm text-ink-soft">{l.quantity} {l.unit} at {formatMoney(l.unitCost)} a {l.unit}{p.status !== 'DRAFT' && `, ${l.received} ${l.unit} arrived`}</span></span>
                <span>{formatMoney(Math.round(l.quantity * l.unitCost))}</span>
              </li>
            ))}
          </ul>
          <p className="text-lg font-bold">Total {formatMoney(p.total ?? 0)}</p>
          {p.notes && <p>Notes: {p.notes}</p>}
          {move.isError && <Notice tone="error">{move.error.message}</Notice>}
          <div className="flex flex-wrap gap-2">
            {p.status === 'DRAFT' && <><Button busy={move.isPending} onClick={() => move.mutate({ p, to: 'send' })}>Mark as sent</Button><Button look="secondary" onClick={() => setMode('edit')}>Change</Button></>}
            {(p.status === 'SENT' || p.status === 'PART_RECEIVED') && <Button onClick={() => setMode('receive')}>Receive goods</Button>}
            {p.status === 'PART_RECEIVED' && <Button look="secondary" busy={move.isPending} onClick={() => move.mutate({ p, to: 'close' })}>Stop waiting for the rest</Button>}
            {(p.status === 'DRAFT' || p.status === 'SENT') && <Button look="secondary" onClick={() => setMode('cancel')}>Cancel order</Button>}
            <Button look="secondary" onClick={onClose}>Close</Button>
          </div>
        </Dialog>
      )}</QueryView>
  );
}

function ReceiveGoods({ order, onClose, onDone }: { order: PO; onClose: () => void; onDone: () => void }) {
  const can = useCan();
  const [key] = useState(() => crypto.randomUUID());
  const [invoice, setInvoice] = useState('');
  const [over, setOver] = useState(false);
  const [rows, setRows] = useState(order.lines.map((l) => ({ id: l.id!, name: l.name!, unit: l.unit, left: Math.max(0, l.quantity - (l.received ?? 0)), quantity: String(Math.max(0, l.quantity - (l.received ?? 0))), expiresOn: '', batchCode: '' })));
  const chosen = rows.filter((r) => (toQuantity(r.quantity) ?? 0) > 0);
  const tooMuch = rows.some((r) => (toQuantity(r.quantity) ?? 0) > r.left);
  const bad = chosen.length === 0 || rows.some((r) => r.quantity.trim() !== '' && toQuantity(r.quantity) === null) || (tooMuch && !over);
  const go = useMutation({
    mutationFn: () => unwrap(api.POST('/purchase-orders/{id}/receipts', { params: { path: { id: order.id! }, header: { 'Idempotency-Key': key } },
      body: { supplierInvoiceNo: invoice.trim() || undefined, approveOverReceipt: over || undefined, lines: chosen.map((r) => ({ purchaseLineId: r.id, quantity: toQuantity(r.quantity)!, expiresOn: r.expiresOn || undefined, batchCode: r.batchCode.trim() || undefined })) } })),
    onSuccess: onDone,
  });
  const set = (i: number, patch: Partial<(typeof rows)[number]>) => setRows(rows.map((r, j) => (j === i ? { ...r, ...patch } : r)));
  return (
    <Dialog title={`Goods from ${order.supplierName}`} onClose={onClose} wide>
      <p className="text-ink-soft">Enter what actually arrived. Leave a line at 0 if it did not come. Each line goes into stock at the order's price.</p>
      <ul className="space-y-4">
        {rows.map((r, i) => (
          <li key={r.id} className="grid gap-2 sm:grid-cols-[minmax(0,1fr)_7rem_10rem_7rem] sm:items-end">
            <p className="font-semibold sm:pb-3">{r.name}<span className="block text-sm font-normal text-ink-soft">{r.left} {r.unit} still expected</span></p>
            <Field label={`Arrived, ${r.unit}`} inputMode="decimal" value={r.quantity} onChange={(e) => set(i, { quantity: e.target.value })} />
            <Field label="Use by" type="date" value={r.expiresOn} onChange={(e) => set(i, { expiresOn: e.target.value })} />
            <Field label="Batch" value={r.batchCode} maxLength={40} onChange={(e) => set(i, { batchCode: e.target.value })} />
          </li>
        ))}
      </ul>
      <Field label="Supplier's invoice number" value={invoice} maxLength={40} onChange={(e) => setInvoice(e.target.value)} />
      {tooMuch && (can('inventory.adjust')
        ? <Check label="Accept more than ordered" hint="Your name goes on the receipt as the person who approved it." checked={over} onChange={(e) => setOver(e.target.checked)} />
        : <Notice tone="error">More arrived than was ordered. Someone who may change stock must accept the extra.</Notice>)}
      {go.isError && <Notice tone="error">{go.error.message}</Notice>}
      <div className="flex gap-3"><Button busy={go.isPending} disabled={bad} onClick={() => go.mutate()}>Receive into stock</Button><Button look="secondary" onClick={onClose}>Cancel</Button></div>
    </Dialog>
  );
}
