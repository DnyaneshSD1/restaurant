import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { QueryView } from '~/components/query-view';
import { ReasonDialog } from '~/components/reason-dialog';
import { Button, Choice, Dialog, Field, Notice, PageTitle } from '~/components/ui';
import { api, ApiError, body, unwrap, type Schemas } from '~/lib/api';
import { formatMoney, formatTime, toPaise, when } from '~/lib/format';
import { usePollWhenOffline } from '~/lib/live';
import { useFeature } from '~/lib/plan';
import { useCan } from '~/lib/session';
import { methodWords, PaymentRow } from '../payments/payments';
import { place, statusWords, useBranches } from '../restaurant/shared';

type Bill = Schemas['Bill'];
type Order = Schemas['Order'];

const kinds: Record<string, string> = { TAX_INVOICE: 'Tax invoice', BILL_OF_SUPPLY: 'Bill of supply', RECEIPT: 'Receipt' };
const newKey = () => crypto.randomUUID();

/** Groups unpaid orders by table, or by order for takeaway and delivery: each group is what one bill would hold. */
export function toBill(orders: Order[], onBill: Set<string>) {
  const groups = new Map<string, { key: string; label: string; orders: Order[] }>();
  for (const o of orders) {
    if (o.paymentStatus !== 'UNPAID' || onBill.has(o.id) || ['CANCELLED', 'REJECTED', 'COMPLETED', 'REFUNDED'].includes(o.status)) continue;
    const key = o.tableLabel ? `table:${o.tableLabel}:${o.branchId}` : `order:${o.id}`;
    const g = groups.get(key) ?? { key, label: o.tableLabel ? `Table ${o.tableLabel}` : `${place(o)} ${o.number}`, orders: [] };
    g.orders.push(o);
    groups.set(key, g);
  }
  return [...groups.values()];
}

/** The till: bills for tables and takeaways, discounts, splits, marking paid and printing receipts. */
export function Till() {
  const can = useCan();
  const branches = useBranches();
  const [branchId, setBranch] = useState('');
  const [selected, setSelected] = useState<string | null>(null);
  const [view, setView] = useState<'OPEN' | 'SETTLED'>('OPEN');
  const poll = usePollWhenOffline(10_000);
  const branch = branchId || undefined;
  const bills = useQuery({ queryKey: ['bills', view, branchId], refetchInterval: poll, queryFn: () => body(api.GET('/bills', { params: { query: { status: view, branchId: branch, limit: 100 } } })) });
  const openBills = useQuery({ queryKey: ['bills', 'OPEN', branchId], refetchInterval: poll, queryFn: () => body(api.GET('/bills', { params: { query: { status: 'OPEN', branchId: branch, limit: 100 } } })) });
  const orders = useQuery({ queryKey: ['orders', 'live', branchId], refetchInterval: poll, queryFn: () => body(api.GET('/orders', { params: { query: { live: true, branchId: branch, limit: 100 } } })) });
  const onBill = new Set((openBills.data?.data ?? []).flatMap((b) => b.orderIds));

  return (
    <>
      <PageTitle>Billing</PageTitle>
      {(branches.data?.length ?? 0) > 1 && <div className="mb-6 max-w-xs"><Choice label="Branch" value={branchId} onChange={(e) => { setBranch(e.target.value); setSelected(null); }}><option value="">All my branches</option>{branches.data?.map((b) => <option key={b.id} value={b.id}>{b.name}</option>)}</Choice></div>}
      <div className="grid items-start gap-8 xl:grid-cols-[minmax(0,1fr)_minmax(0,28rem)]">
        <div className="space-y-10">
          {can('bill.create') && (
            <section aria-labelledby="to-bill">
              <h2 id="to-bill" className="mb-3 text-xl font-bold">Waiting for a bill</h2>
              <QueryView query={orders}>{({ data }) => {
                const groups = toBill(data, onBill);
                return groups.length === 0 ? <p className="text-ink-soft">Every open order is on a bill.</p> : (
                  <ul className="grid gap-3 sm:grid-cols-2">{groups.map((g) => <li key={g.key}><ToBill label={g.label} orders={g.orders} onMade={(b) => { setView('OPEN'); setSelected(b.id); }} /></li>)}</ul>
                );
              }}</QueryView>
            </section>
          )}
          <section aria-labelledby="bills">
            <div className="mb-3 flex flex-wrap items-center justify-between gap-3">
              <h2 id="bills" className="text-xl font-bold">Bills</h2>
              <div role="group" aria-label="Which bills" className="grid grid-cols-2 overflow-hidden rounded-control border border-line">
                {(['OPEN', 'SETTLED'] as const).map((v) => <button key={v} type="button" aria-pressed={view === v} onClick={() => setView(v)} className={`min-h-12 px-5 font-semibold ${view === v ? 'bg-ink text-bg' : 'bg-surface'}`}>{v === 'OPEN' ? 'Open' : 'Paid'}</button>)}
              </div>
            </div>
            <QueryView query={bills}>{({ data }) => data.length === 0 ? <p className="text-ink-soft">{view === 'OPEN' ? 'No open bills.' : 'No paid bills yet.'}</p> : (
              <ul className="divide-y divide-line rounded-card border border-line bg-surface">
                {data.map((b) => (
                  <li key={b.id}>
                    <button type="button" onClick={() => setSelected(b.id)} aria-current={selected === b.id || undefined}
                      className={`flex min-h-14 w-full items-center justify-between gap-3 px-4 text-left ${selected === b.id ? 'bg-bg font-semibold' : ''}`}>
                      <span>{b.label}<span className="block text-sm text-ink-soft">{b.invoiceNumber ?? 'Not paid'}, {formatTime(b.settledAt ?? b.createdAt)}</span></span>
                      <strong>{formatMoney(b.total)}</strong>
                    </button>
                  </li>
                ))}
              </ul>
            )}</QueryView>
          </section>
        </div>
        {selected ? <BillPanel id={selected} onGone={() => setSelected(null)} onOpen={(id) => setSelected(id)} /> : <p className="rounded-card border border-dashed border-line p-6 text-ink-soft">Choose a bill to see it, give a discount, split it, mark it paid or print it.</p>}
      </div>
    </>
  );
}

function ToBill({ label, orders, onMade }: { label: string; orders: Order[]; onMade: (b: Bill) => void }) {
  const queries = useQueryClient();
  // One key per set of orders, kept across retries, so a repeated tap or a lost reply never makes a second bill.
  const [keys] = useState(() => new Map<string, string>());
  const keyFor = (ids: string[]) => { const k = ids.join(','); if (!keys.has(k)) keys.set(k, newKey()); return keys.get(k)!; };
  const make = useMutation({
    mutationFn: (ids: string[]) => unwrap(api.POST('/bills', { params: { header: { 'Idempotency-Key': keyFor(ids) } }, body: { branchId: orders[0]!.branchId, orderIds: ids } })),
    onSuccess: (b) => { void queries.invalidateQueries({ queryKey: ['bills'] }); void queries.invalidateQueries({ queryKey: ['orders'] }); onMade(b); },
  });
  const total = orders.reduce((s, o) => s + o.total, 0);
  const needsPro = make.error instanceof ApiError && make.error.status === 402;
  return (
    <article aria-label={`${label}, waiting for a bill`} className="space-y-3 rounded-card border border-line bg-surface p-4">
      <h3 className="flex justify-between text-lg font-bold"><span>{label}</span><span>{formatMoney(total)}</span></h3>
      <ul className="text-ink-soft">{orders.map((o) => <li key={o.id}>{o.number}: {statusWords[o.status]}, {formatMoney(o.total)}</li>)}</ul>
      {make.isError && <Notice tone="error">{needsPro ? `${make.error.message} Bill each order on its own instead.` : make.error.message}</Notice>}
      {orders.length === 1 || needsPro ? (
        <div className="flex flex-wrap gap-2">{orders.map((o) => <Button key={o.id} busy={make.isPending} onClick={() => make.mutate([o.id])} aria-label={orders.length === 1 ? `Make the bill for ${label}` : `Bill order ${o.number} on its own`}>{orders.length === 1 ? 'Make bill' : `Bill ${o.number}`}</Button>)}</div>
      ) : <Button busy={make.isPending} onClick={() => make.mutate(orders.map((o) => o.id))} aria-label={`Make one bill for ${label}`}>Make one bill</Button>}
    </article>
  );
}

function BillPanel({ id, onGone, onOpen }: { id: string; onGone: () => void; onOpen: (id: string) => void }) {
  const can = useCan();
  const queries = useQueryClient();
  const q = useQuery({ queryKey: ['bills', 'one', id], queryFn: () => unwrap(api.GET('/bills/{id}', { params: { path: { id } } })) });
  const [dialog, setDialog] = useState<'discount' | 'split' | 'settle' | 'cancel' | 'pay' | null>(null);
  const online = useFeature('payments.online');
  const refresh = () => Promise.all([queries.invalidateQueries({ queryKey: ['bills'] }), queries.invalidateQueries({ queryKey: ['orders'] }), queries.invalidateQueries({ queryKey: ['tables'] })]);
  return (
    <section aria-label="Bill" className="rounded-card border border-line bg-surface p-5 xl:sticky xl:top-6">
      <QueryView query={q}>{(b) => (
        <>
          <h2 className="text-2xl font-bold">{b.label}</h2>
          <p className="text-ink-soft">
            {b.status === 'OPEN' ? 'Not paid yet' : b.status === 'SETTLED' ? `${kinds[b.invoiceKind ?? ''] ?? 'Invoice'} ${b.invoiceNumber}, paid ${when(b.settledAt!)}` : `Cancelled${b.cancelReason ? `: ${b.cancelReason}` : ''}`}
            {b.creditNoteNumber && `. Credit note ${b.creditNoteNumber}`}
          </p>
          <BillLines bill={b} />
          {can('payment.view') && !online.loading && online.included && <BillPayments bill={b} />}
          <div className="mt-5 flex flex-wrap gap-2">
            {b.status === 'OPEN' && online.included && can('payment.collect') && b.due > 0 && <Button onClick={() => setDialog('pay')}>Take payment</Button>}
            {b.status === 'OPEN' && !online.loading && !online.included && can('bill.close') && <Button onClick={() => setDialog('settle')}>Mark as paid</Button>}
            {b.status === 'OPEN' && can('bill.discount') && !b.paid && !b.pending && <Button look="secondary" onClick={() => setDialog('discount')}>Discount</Button>}
            {b.status === 'OPEN' && can('bill.create') && !b.paid && !b.pending && <Button look="secondary" onClick={() => setDialog('split')}>Split</Button>}
            {b.status !== 'CANCELLED' && <a href={`/api/v1/bills/${b.id}/receipt.pdf`} target="_blank" rel="noreferrer" className="inline-flex min-h-12 items-center rounded-control border border-line px-5 font-semibold">{b.status === 'SETTLED' ? 'Print receipt' : 'Print bill'}</a>}
            {b.status !== 'CANCELLED' && can('bill.cancel') && <Button look="secondary" onClick={() => setDialog('cancel')}>{b.status === 'SETTLED' ? 'Cancel and credit' : 'Cancel bill'}</Button>}
          </div>
          {dialog === 'settle' && <Settle bill={b} onClose={() => setDialog(null)} onDone={() => { setDialog(null); void refresh(); }} />}
          {dialog === 'pay' && <TakePayment bill={b} onClose={() => { setDialog(null); void refresh(); }} />}
          {dialog === 'discount' && <DiscountDialog bill={b} onClose={() => setDialog(null)} onDone={() => { setDialog(null); void refresh(); }} />}
          {dialog === 'split' && <SplitDialog bill={b} onClose={() => setDialog(null)} onDone={(parts) => { setDialog(null); void refresh(); if (parts[0]) onOpen(parts[0].id); }} />}
          {dialog === 'cancel' && <ReasonDialog title={`Cancel the bill for ${b.label}?`} danger label="Cancel bill"
            text={b.status === 'SETTLED' ? (online.included ? `If it was paid through the till, refund its payments instead; each refund gets a credit note. Otherwise a credit note for ${formatMoney(b.total)} is issued against ${b.invoiceNumber}.` : `A credit note for ${formatMoney(b.total)} is issued against ${b.invoiceNumber}, and the orders are owed again. Return any money outside the app.`) : b.paid || b.pending ? 'Refund the payments and cancel any waiting link first.' : 'The orders go back to waiting for a bill.'}
            act={(reason) => unwrap(api.POST('/bills/{id}/cancel', { params: { path: { id: b.id } }, body: { reason, version: b.version } }))}
            onClose={() => setDialog(null)} onDone={() => { setDialog(null); void refresh(); if (b.status === 'OPEN') onGone(); }} />}
        </>
      )}</QueryView>
    </section>
  );
}

export function BillLines({ bill: b }: { bill: Bill }) {
  const rows: [string, number][] = [['Subtotal', b.subtotal], ...(b.discount ? [[`Discount${b.discountReason ? ` (${b.discountReason})` : ''}`, -b.discount] as [string, number]] : []), ['CGST', b.cgst], ['SGST', b.sgst], ...(b.charges ? [['Delivery charge', b.charges] as [string, number]] : []), ...(b.roundOff ? [['Rounding', b.roundOff] as [string, number]] : [])];
  return (
    <div className="mt-4">
      <ul className="space-y-1">
        {b.lines.map((l) => <li key={`${l.orderItemId}-${l.quantity}`} className="grid grid-cols-[3.5rem_1fr_auto] gap-x-2"><strong>{Number.isInteger(l.quantity) ? l.quantity : l.quantity.toFixed(3)}</strong><span>{l.name}</span><span>{formatMoney(l.amount)}</span></li>)}
      </ul>
      <dl className="mt-3 space-y-1 border-t border-line pt-3">
        {rows.map(([label, value]) => <div key={label} className="flex justify-between"><dt>{label}</dt><dd>{value < 0 ? `−${formatMoney(-value)}` : formatMoney(value)}</dd></div>)}
        <div className="flex justify-between border-t border-line pt-2 text-xl font-bold"><dt>Total</dt><dd>{formatMoney(b.total)}</dd></div>
        {b.status === 'OPEN' && (b.paid ?? 0) + (b.pending ?? 0) > 0 && <>
          {!!b.paid && <div className="flex justify-between"><dt>Paid so far</dt><dd>{formatMoney(b.paid)}</dd></div>}
          {!!b.pending && <div className="flex justify-between"><dt>Waiting for a payment link</dt><dd>{formatMoney(b.pending)}</dd></div>}
          <div className="flex justify-between font-bold"><dt>Left to pay</dt><dd>{formatMoney(b.due)}</dd></div>
        </>}
      </dl>
    </div>
  );
}

function Settle({ bill: b, onClose, onDone }: { bill: Bill; onClose: () => void; onDone: () => void }) {
  const [key] = useState(newKey);
  const go = useMutation({ mutationFn: () => unwrap(api.POST('/bills/{id}/settle', { params: { path: { id: b.id }, header: { 'Idempotency-Key': key } }, body: { version: b.version } })), onSuccess: onDone });
  return (
    <Dialog title={`Mark ${b.label} as paid?`} onClose={onClose}>
      <p>Take <strong>{formatMoney(b.due)}</strong> by cash, card or UPI on your own machine, then mark it paid here. This issues the invoice and frees the table.</p>
      {go.isError && <Notice tone="error">{go.error.message}</Notice>}
      <div className="flex gap-3"><Button busy={go.isPending} onClick={() => go.mutate()}>Mark as paid</Button><Button look="secondary" onClick={onClose}>Cancel</Button></div>
    </Dialog>
  );
}

function DiscountDialog({ bill: b, onClose, onDone }: { bill: Bill; onClose: () => void; onDone: () => void }) {
  const [by, setBy] = useState<'percent' | 'amount'>('percent');
  const [value, setValue] = useState('');
  const [reason, setReason] = useState('');
  const percent = Number(value);
  const amount = toPaise(value);
  const valid = by === 'percent' ? value !== '' && percent > 0 && percent <= 100 : amount !== null && amount > 0 && amount <= b.subtotal;
  const go = useMutation({
    mutationFn: () => unwrap(api.POST('/bills/{id}/discount', { params: { path: { id: b.id } }, body: { ...(by === 'percent' ? { percent } : { amount: amount! }), reason: reason.trim(), version: b.version } })),
    onSuccess: onDone,
  });
  return (
    <Dialog title={`Discount on ${b.label}`} onClose={onClose}>
      <p className="text-ink-soft">Taken off before tax, on a subtotal of {formatMoney(b.subtotal)}. It replaces any earlier discount.</p>
      <div role="group" aria-label="Discount by" className="grid grid-cols-2 overflow-hidden rounded-control border border-line">
        {(['percent', 'amount'] as const).map((v) => <button key={v} type="button" aria-pressed={by === v} onClick={() => { setBy(v); setValue(''); }} className={`min-h-12 font-semibold ${by === v ? 'bg-ink text-bg' : 'bg-surface'}`}>{v === 'percent' ? 'Percent' : 'Rupees'}</button>)}
      </div>
      <Field label={by === 'percent' ? 'Percent off' : 'Rupees off'} inputMode="decimal" value={value} onChange={(e) => setValue(e.target.value)} error={value && !valid ? (by === 'percent' ? 'Enter a percent from 0.01 to 100.' : `Enter up to ${formatMoney(b.subtotal)}.`) : undefined} />
      <Field label="Reason" hint="Kept in the audit log." value={reason} onChange={(e) => setReason(e.target.value)} />
      {go.isError && <Notice tone="error">{go.error.message}</Notice>}
      <div className="flex gap-3"><Button busy={go.isPending} disabled={!valid || reason.trim().length < 2} onClick={() => go.mutate()}>Give discount</Button><Button look="secondary" onClick={onClose}>Cancel</Button></div>
    </Dialog>
  );
}

function SplitDialog({ bill: b, onClose, onDone }: { bill: Bill; onClose: () => void; onDone: (parts: Bill[]) => void }) {
  const [by, setBy] = useState<'ways' | 'dishes'>('ways');
  const [ways, setWays] = useState('2');
  const [key] = useState(newKey);
  // For each dish, how many go on the second bill. The rest stay on the first.
  const [moved, setMoved] = useState<Record<string, number>>({});
  const n = Number(ways);
  const lines = b.lines.filter((l) => Number.isInteger(l.quantity));
  const movedCount = Object.values(moved).reduce((s, v) => s + v, 0);
  const total = lines.reduce((s, l) => s + l.quantity, 0);
  const valid = by === 'ways' ? Number.isInteger(n) && n >= 2 && n <= 20 : movedCount > 0 && movedCount < total;
  const parts = () => {
    const first = lines.map((l) => ({ orderLineId: l.orderItemId, quantity: l.quantity - (moved[l.orderItemId] ?? 0) })).filter((p) => p.quantity > 0);
    const second = lines.map((l) => ({ orderLineId: l.orderItemId, quantity: moved[l.orderItemId] ?? 0 })).filter((p) => p.quantity > 0);
    return [{ lines: first }, { lines: second }];
  };
  const go = useMutation({
    mutationFn: () => unwrap(api.POST('/bills/{id}/split', { params: { path: { id: b.id }, header: { 'Idempotency-Key': key } }, body: by === 'ways' ? { ways: n, version: b.version } : { parts: parts(), version: b.version } })),
    onSuccess: onDone,
  });
  return (
    <Dialog title={`Split the bill for ${b.label}`} onClose={onClose} wide>
      <div role="group" aria-label="Split by" className="grid grid-cols-2 overflow-hidden rounded-control border border-line">
        {(['ways', 'dishes'] as const).map((v) => <button key={v} type="button" aria-pressed={by === v} disabled={v === 'dishes' && lines.length !== b.lines.length} onClick={() => setBy(v)} className={`min-h-12 font-semibold disabled:opacity-50 ${by === v ? 'bg-ink text-bg' : 'bg-surface'}`}>{v === 'ways' ? 'Equally' : 'By dishes'}</button>)}
      </div>
      {by === 'ways' ? (
        <Field label="Number of people" type="number" min={2} max={20} value={ways} onChange={(e) => setWays(e.target.value)} hint={valid ? `About ${formatMoney(Math.round(b.total / n / 100) * 100)} each. Every bill is rounded on its own.` : 'From 2 to 20.'} />
      ) : (
        <>
          <p className="text-ink-soft">Choose what goes on the second bill. The rest stays on the first.</p>
          <ul className="divide-y divide-line">
            {lines.map((l) => (
              <li key={l.orderItemId} className="flex min-h-14 items-center justify-between gap-3">
                <span>{l.quantity} × {l.name}</span>
                <span className="flex items-center gap-2">
                  <Button look="secondary" aria-label={`One less ${l.name} on the second bill`} disabled={!moved[l.orderItemId]} onClick={() => setMoved({ ...moved, [l.orderItemId]: (moved[l.orderItemId] ?? 0) - 1 })}>−</Button>
                  <output aria-label={`${l.name} on the second bill`} className="w-8 text-center text-lg font-bold">{moved[l.orderItemId] ?? 0}</output>
                  <Button look="secondary" aria-label={`One more ${l.name} on the second bill`} disabled={(moved[l.orderItemId] ?? 0) >= l.quantity} onClick={() => setMoved({ ...moved, [l.orderItemId]: (moved[l.orderItemId] ?? 0) + 1 })}>+</Button>
                </span>
              </li>
            ))}
          </ul>
        </>
      )}
      {go.isError && <Notice tone="error">{go.error.message}</Notice>}
      <div className="flex gap-3"><Button busy={go.isPending} disabled={!valid} onClick={() => go.mutate()}>Split</Button><Button look="secondary" onClick={onClose}>Cancel</Button></div>
    </Dialog>
  );
}

/** The payments taken on a bill, with any link still waiting for the guest. */
function BillPayments({ bill: b }: { bill: Bill }) {
  const queries = useQueryClient();
  const can = useCan();
  const q = useQuery({ queryKey: ['payments', 'bill', b.id], queryFn: () => unwrap(api.GET('/payments', { params: { query: { billId: b.id, limit: 20 } } })) });
  const cancel = useMutation({
    mutationFn: (id: string) => unwrap(api.POST('/payments/{id}/cancel', { params: { path: { id } } })),
    onSettled: () => Promise.all([queries.invalidateQueries({ queryKey: ['payments'] }), queries.invalidateQueries({ queryKey: ['bills'] })]),
  });
  const rows = q.data ?? [];
  if (rows.length === 0) return null;
  return (
    <section aria-label="Payments on this bill" className="mt-4 border-t border-line pt-3">
      <h3 className="font-bold">Payments</h3>
      <ul className="divide-y divide-line">
        {rows.map((p) => (
          <li key={p.id}>
            {p.status === 'PENDING' ? (
              <div className="space-y-2 py-2">
                <p><strong>Payment link, {formatMoney(p.amount)}</strong>: waiting for the guest</p>
                {p.linkUrl && <p className="flex flex-wrap items-center gap-2"><a href={p.linkUrl} target="_blank" rel="noreferrer" className="break-all underline">{p.linkUrl}</a>
                  <Button look="secondary" onClick={() => void navigator.clipboard?.writeText(p.linkUrl!)}>Copy link</Button></p>}
                {can('payment.collect') && <Button look="secondary" busy={cancel.isPending} onClick={() => cancel.mutate(p.id)}>Cancel link</Button>}
                {cancel.isError && <Notice tone="error">{cancel.error.message}</Notice>}
              </div>
            ) : <PaymentRow payment={p} compact />}
          </li>
        ))}
      </ul>
    </section>
  );
}

const counter = ['CASH', 'UPI', 'DEBIT_CARD', 'CREDIT_CARD', 'NET_BANKING', 'WALLET'] as const;

function TakePayment({ bill: b, onClose }: { bill: Bill; onClose: () => void }) {
  const queries = useQueryClient();
  const [method, setMethod] = useState<(typeof counter)[number] | 'PAYMENT_LINK'>('CASH');
  // What was left when this payment began; the bill refreshes under the dialog as payments land.
  const [left, setLeft] = useState(b.due);
  const [value, setValue] = useState(toRupeesString(b.due));
  const [phone, setPhone] = useState('');
  // One key per attempt, kept across retries of the same tap.
  const [key, setKey] = useState(newKey);
  const amount = toPaise(value);
  const digits = phone.replace(/\D/g, '').replace(/^91(?=\d{10}$)/, '');
  const phoneOk = digits === '' || /^[6-9]\d{9}$/.test(digits);
  const valid = amount !== null && amount > 0 && amount <= left && (method !== 'PAYMENT_LINK' || phoneOk);
  const go = useMutation({
    mutationFn: () => unwrap(api.POST('/bills/{id}/payments', { params: { path: { id: b.id }, header: { 'Idempotency-Key': key } },
      body: { method, amount: amount!, ...(method === 'PAYMENT_LINK' && digits ? { guestPhone: `+91${digits}` } : {}) } })),
    onSuccess: () => Promise.all([queries.invalidateQueries({ queryKey: ['bills'] }), queries.invalidateQueries({ queryKey: ['payments'] }), queries.invalidateQueries({ queryKey: ['shifts'] })]),
  });
  const done = go.data;
  return (
    <Dialog title={`Payment for ${b.label}`} onClose={onClose}>
      {done ? (
        <>
          {done.status === 'PENDING' ? (
            <>
              <Notice tone="success">Payment link ready for {formatMoney(done.amount)}.{digits ? ' Razorpay is texting it to the guest.' : ''} The bill settles when Razorpay confirms the payment.</Notice>
              {done.linkUrl && <p className="break-all"><a className="underline" href={done.linkUrl} target="_blank" rel="noreferrer">{done.linkUrl}</a></p>}
            </>
          ) : <Notice tone="success">{methodWords[done.method]} payment of {formatMoney(done.amount)} taken.{amount === left ? ' The bill is paid.' : ''}</Notice>}
          <div className="flex gap-3">
            <Button onClick={onClose}>Done</Button>
            {done.status === 'CAPTURED' && amount! < left && <Button look="secondary" onClick={() => { const rest = left - amount!; go.reset(); setKey(newKey()); setLeft(rest); setValue(toRupeesString(rest)); }}>Take the rest</Button>}
          </div>
        </>
      ) : (
        <>
          <Choice label="How it is paid" value={method} onChange={(e) => setMethod(e.target.value as typeof method)}>
            <option value="CASH">Cash, into the register</option>
            <option value="UPI">UPI to the restaurant's own code</option>
            <option value="DEBIT_CARD">Debit card on the card machine</option>
            <option value="CREDIT_CARD">Credit card on the card machine</option>
            <option value="PAYMENT_LINK">Payment link through Razorpay</option>
          </Choice>
          <Field label="Rupees" inputMode="decimal" value={value} onChange={(e) => setValue(e.target.value)}
            hint={`${formatMoney(left)} is left to pay. Take part now and the rest later if guests pay separately.`}
            error={value && (amount === null || amount <= 0 || amount > left) ? `Enter up to ${formatMoney(left)}.` : undefined} />
          {method === 'PAYMENT_LINK' && <Field label="Guest's mobile number" hint="Optional. Razorpay texts the link to it." inputMode="tel" value={phone} onChange={(e) => setPhone(e.target.value)} error={phoneOk ? undefined : 'Enter a 10-digit Indian mobile number.'} />}
          {method !== 'PAYMENT_LINK' && method !== 'CASH' && <p className="text-sm text-ink-soft">Take it on your own machine or UPI code first, then record it here.</p>}
          {go.isError && <Notice tone="error">{go.error.message}</Notice>}
          <div className="flex gap-3"><Button busy={go.isPending} disabled={!valid} onClick={() => go.mutate()}>{method === 'PAYMENT_LINK' ? 'Make payment link' : 'Record payment'}</Button><Button look="secondary" onClick={onClose}>Cancel</Button></div>
        </>
      )}
    </Dialog>
  );
}

const toRupeesString = (paise: number) => (paise % 100 === 0 ? String(paise / 100) : (paise / 100).toFixed(2));
