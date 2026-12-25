import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useEffect, useRef, useState } from 'react';
import { useNavigate, useSearchParams } from 'react-router';
import { PagedList } from '~/components/paged';
import { QueryView } from '~/components/query-view';
import { Button, Choice, Dialog, Field, Notice, PageTitle } from '~/components/ui';
import { api, body, unwrap, type Schemas } from '~/lib/api';
import { formatMoney, toPaise, toRupees, when } from '~/lib/format';
import { PlanGate, useFeature } from '~/lib/plan';
import { useCan, useMe } from '~/lib/session';
import { useBranches } from '../restaurant/shared';

type Payment = Schemas['Payment'];
type Shift = Schemas['Shift'];

export const methodWords: Record<string, string> = { CASH: 'Cash', UPI: 'UPI', CREDIT_CARD: 'Credit card', DEBIT_CARD: 'Debit card', NET_BANKING: 'Net banking', WALLET: 'Wallet', PAYMENT_LINK: 'Payment link' };
const statusWords: Record<string, string> = { PENDING: 'Waiting', CAPTURED: 'Paid', FAILED: 'Not paid' };
const refundWords: Record<string, string> = { REQUESTED: 'asked of Razorpay', SETTLED: 'refunded', FAILED: 'refund failed' };

/** Payments, the register, settlements and the Razorpay account. Each tab shows only to those who may use it. */
export function Payments() {
  const can = useCan();
  const me = useMe().data;
  const [params] = useSearchParams();
  const tracking = useFeature('payments.tracking');
  const register = useFeature('register.shifts');
  const tabs = [
    ...(can('payment.view') ? ['Transactions'] : []),
    ...(can('register.manage') ? ['Register'] : []),
    ...(can('payment.view') && me?.branchIds.length === 0 ? ['Settlements'] : []),
    ...(can('gateway.manage') ? ['Razorpay'] : []),
  ];
  const [tab, setTab] = useState(params.get('tab') ?? '');
  const shown = tabs.includes(tab) ? tab : tabs[0] ?? '';
  return (
    <>
      <PageTitle>Payments</PageTitle>
      {tabs.length === 0 ? <p className="text-ink-soft">Nothing here for your role.</p> : (
        <>
          <div role="tablist" aria-label="Payments" className="mb-6 flex flex-wrap gap-1">
            {tabs.map((t) => <button key={t} type="button" role="tab" aria-selected={shown === t} onClick={() => setTab(t)} className={`min-h-12 rounded-control px-4 font-semibold ${shown === t ? 'bg-ink text-bg' : 'border border-line bg-surface'}`}>{t}</button>)}
          </div>
          <div role="tabpanel" aria-label={shown}>
            {shown === 'Transactions' && <PlanGate feature="payments.tracking" what="Payment tracking">{!tracking.loading && <Transactions />}</PlanGate>}
            {shown === 'Register' && <PlanGate feature="register.shifts" what="The cash register">{!register.loading && <Register />}</PlanGate>}
            {shown === 'Settlements' && <PlanGate feature="payments.tracking" what="Reconciliation"><Settlements /></PlanGate>}
            {shown === 'Razorpay' && <PlanGate feature="payments.online" what="Online payments"><Gateway /></PlanGate>}
          </div>
        </>
      )}
    </>
  );
}

// ---------------------------------------------------------------- transactions

function Transactions() {
  const branches = useBranches();
  const [branchId, setBranch] = useState('');
  const [status, setStatus] = useState('');
  return (
    <>
      <div className="mb-4 flex flex-wrap gap-4">
        {(branches.data?.length ?? 0) > 1 && <div className="w-56"><Choice label="Branch" value={branchId} onChange={(e) => setBranch(e.target.value)}><option value="">All my branches</option>{branches.data?.map((b) => <option key={b.id} value={b.id}>{b.name}</option>)}</Choice></div>}
        <div className="w-56"><Choice label="Showing" value={status} onChange={(e) => setStatus(e.target.value)}><option value="">Every payment</option><option value="CAPTURED">Paid</option><option value="PENDING">Waiting</option><option value="FAILED">Not paid</option></Choice></div>
      </div>
      <PagedList<Payment> queryKey={['payments', branchId, status]} empty="No payments yet."
        load={(cursor) => body(api.GET('/payments', { params: { query: { cursor, limit: 30, branchId: branchId || undefined, status: (status || undefined) as Payment['status'] | undefined } } }))}>
        {(p) => <PaymentRow payment={p} />}
      </PagedList>
    </>
  );
}

export function PaymentRow({ payment: p, compact }: { payment: Payment; compact?: boolean }) {
  const can = useCan();
  const [refunding, setRefunding] = useState(false);
  const left = p.amount - p.refunded;
  return (
    <div className={`flex flex-wrap items-center justify-between gap-3 ${compact ? 'py-2' : 'px-4 py-3'}`}>
      <span>
        <strong>{methodWords[p.method] ?? p.method}</strong>{!compact && <> · {p.billLabel}</>}
        <span className="block text-sm text-ink-soft">
          {statusWords[p.status]}{p.capturedAt ? `, ${when(p.capturedAt)}` : `, ${when(p.createdAt)}`}{p.takenBy ? `, by ${p.takenBy}` : ''}{p.failureReason ? `. ${p.failureReason}` : ''}
        </span>
        {p.refunds.map((r) => <span key={r.id} className="block text-sm">{formatMoney(r.amount)} {refundWords[r.status]}{r.creditNoteNumber ? `, credit note ${r.creditNoteNumber}` : ''}{r.failureReason ? `: ${r.failureReason}` : ''}</span>)}
      </span>
      <span className="flex items-center gap-3">
        <strong>{formatMoney(p.amount)}</strong>
        {p.status === 'CAPTURED' && left > 0 && can('payment.refund') && <Button look="secondary" onClick={() => setRefunding(true)} aria-label={`Refund the ${methodWords[p.method] ?? p.method} payment of ${formatMoney(p.amount)}`}>Refund</Button>}
      </span>
      {refunding && <RefundDialog payment={p} onClose={() => setRefunding(false)} />}
    </div>
  );
}

function RefundDialog({ payment: p, onClose }: { payment: Payment; onClose: () => void }) {
  const queries = useQueryClient();
  const left = p.amount - p.refunded;
  const [value, setValue] = useState(toRupees(left));
  const [reason, setReason] = useState('');
  const [key] = useState(() => crypto.randomUUID());
  const amount = toPaise(value);
  const valid = amount !== null && amount > 0 && amount <= left && reason.trim().length >= 3;
  const go = useMutation({
    mutationFn: () => unwrap(api.POST('/payments/{id}/refunds', { params: { path: { id: p.id }, header: { 'Idempotency-Key': key } }, body: { amount: amount!, reason: reason.trim() } })),
    onSuccess: () => Promise.all([queries.invalidateQueries({ queryKey: ['payments'] }), queries.invalidateQueries({ queryKey: ['bills'] }), queries.invalidateQueries({ queryKey: ['shifts'] })]),
  });
  const how = p.online ? 'Razorpay returns it to the guest\'s card, bank or UPI, usually in 5 to 7 working days.'
    : p.method === 'CASH' ? 'Give the cash back from the open register; it comes off what the register expects.'
      : 'Refund it on your card machine or from your UPI app, then record it here.';
  return (
    <Dialog title={`Refund ${methodWords[p.method] ?? p.method}, ${formatMoney(p.amount)}`} onClose={onClose}>
      {go.isSuccess ? (
        <>
          <Notice tone="success">{go.data.status === 'SETTLED' ? `Refunded ${formatMoney(go.data.amount)}${go.data.creditNoteNumber ? `. Credit note ${go.data.creditNoteNumber}` : ''}.` : `Razorpay is refunding ${formatMoney(go.data.amount)}. It shows as refunded once Razorpay confirms.`}</Notice>
          <Button onClick={onClose}>Done</Button>
        </>
      ) : (
        <>
          <p className="text-ink-soft">{how} Up to {formatMoney(left)} can be refunded. A paid bill gets a credit note.</p>
          <Field label="Rupees to refund" inputMode="decimal" value={value} onChange={(e) => setValue(e.target.value)} error={value && (amount === null || amount <= 0 || amount > left) ? `Enter up to ${formatMoney(left)}.` : undefined} />
          <Field label="Reason" hint="Kept in the audit log and on the credit note." value={reason} onChange={(e) => setReason(e.target.value)} />
          {go.isError && <Notice tone="error">{go.error.message}</Notice>}
          <div className="flex gap-3"><Button busy={go.isPending} disabled={!valid} onClick={() => go.mutate()}>Refund</Button><Button look="secondary" onClick={onClose}>Cancel</Button></div>
        </>
      )}
    </Dialog>
  );
}

// ---------------------------------------------------------------- the register

function Register() {
  const branches = useBranches();
  const [chosen, setChosen] = useState('');
  const branchId = chosen || branches.data?.[0]?.id || '';
  const shifts = useQuery({ queryKey: ['shifts', branchId], enabled: !!branchId, queryFn: () => body(api.GET('/shifts', { params: { query: { branchId, limit: 20 } } })) });
  return (
    <>
      {(branches.data?.length ?? 0) > 1 && <div className="mb-4 w-64"><Choice label="Branch" value={branchId} onChange={(e) => setChosen(e.target.value)}>{branches.data?.map((b) => <option key={b.id} value={b.id}>{b.name}</option>)}</Choice></div>}
      <QueryView query={shifts}>{({ data }) => {
        const open = data.find((s) => !s.closedAt);
        const closed = data.filter((s) => s.closedAt);
        return (
          <div className="space-y-8">
            {open ? <OpenShift shift={open} /> : <OpenForm branchId={branchId} />}
            <section aria-labelledby="closed">
              <h2 id="closed" className="mb-3 text-xl font-bold">Closed registers</h2>
              {closed.length === 0 ? <p className="text-ink-soft">None yet.</p> : (
                <ul className="divide-y divide-line rounded-card border border-line bg-surface">
                  {closed.map((s) => (
                    <li key={s.id} className="flex flex-wrap justify-between gap-3 px-4 py-3">
                      <span>{when(s.openedAt)} to {when(s.closedAt!)}<span className="block text-sm text-ink-soft">{s.openedBy ?? 'Someone'} opened, {s.closedBy ?? 'someone'} closed{s.note ? `. ${s.note}` : ''}</span></span>
                      <span className="text-right">Counted {formatMoney(s.countedCash ?? 0)}<span className={`block text-sm ${s.difference ? 'font-semibold text-danger' : 'text-ink-soft'}`}>{s.difference ? `${s.difference > 0 ? 'Over' : 'Short'} by ${formatMoney(Math.abs(s.difference))}` : 'Matched'}</span></span>
                    </li>
                  ))}
                </ul>
              )}
            </section>
          </div>
        );
      }}</QueryView>
    </>
  );
}

function OpenForm({ branchId }: { branchId: string }) {
  const queries = useQueryClient();
  const [value, setValue] = useState('');
  const amount = toPaise(value || '0');
  const go = useMutation({ mutationFn: () => unwrap(api.POST('/shifts', { body: { branchId, openingCash: amount! } })), onSuccess: () => queries.invalidateQueries({ queryKey: ['shifts'] }) });
  return (
    <section aria-label="Open the register" className="max-w-md space-y-3 rounded-card border border-line bg-surface p-5">
      <h2 className="text-xl font-bold">The register is closed</h2>
      <p className="text-ink-soft">Count the cash in the drawer to start. Cash payments and cash refunds need an open register.</p>
      <Field label="Cash in the drawer, ₹" inputMode="decimal" value={value} onChange={(e) => setValue(e.target.value)} error={amount === null ? 'Enter an amount in rupees.' : undefined} />
      {go.isError && <Notice tone="error">{go.error.message}</Notice>}
      <Button busy={go.isPending} disabled={amount === null} onClick={() => go.mutate()}>Open the register</Button>
    </section>
  );
}

function OpenShift({ shift: s }: { shift: Shift }) {
  const [closing, setClosing] = useState(false);
  return (
    <section aria-label="Open register" className="max-w-md rounded-card border border-line bg-surface p-5">
      <h2 className="text-xl font-bold">Open since {when(s.openedAt)}</h2>
      <p className="text-ink-soft">Opened by {s.openedBy ?? 'someone'}</p>
      <dl className="mt-3 space-y-1">
        <div className="flex justify-between"><dt>Float</dt><dd>{formatMoney(s.openingCash)}</dd></div>
        <div className="flex justify-between"><dt>Cash taken</dt><dd>{formatMoney(s.cashTaken)}</dd></div>
        <div className="flex justify-between"><dt>Cash refunded</dt><dd>−{formatMoney(s.cashRefunded)}</dd></div>
        <div className="flex justify-between border-t border-line pt-2 text-lg font-bold"><dt>Expected in the drawer</dt><dd>{formatMoney(s.expectedCash)}</dd></div>
      </dl>
      <div className="mt-4"><Button onClick={() => setClosing(true)}>Count and close</Button></div>
      {closing && <CloseDialog shift={s} onClose={() => setClosing(false)} />}
    </section>
  );
}

function CloseDialog({ shift: s, onClose }: { shift: Shift; onClose: () => void }) {
  const queries = useQueryClient();
  const [value, setValue] = useState('');
  const [note, setNote] = useState('');
  const counted = toPaise(value);
  const diff = counted === null ? 0 : counted - s.expectedCash;
  const go = useMutation({
    mutationFn: () => unwrap(api.POST('/shifts/{id}/close', { params: { path: { id: s.id } }, body: { countedCash: counted!, ...(note.trim() ? { note: note.trim() } : {}) } })),
    onSuccess: () => { void queries.invalidateQueries({ queryKey: ['shifts'] }); onClose(); },
  });
  return (
    <Dialog title="Count and close the register" onClose={onClose}>
      <p>Expected: <strong>{formatMoney(s.expectedCash)}</strong></p>
      <Field label="Cash counted, ₹" inputMode="decimal" value={value} onChange={(e) => setValue(e.target.value)} />
      {counted !== null && diff !== 0 && <Notice>{diff > 0 ? 'Over' : 'Short'} by {formatMoney(Math.abs(diff))}. Say why below.</Notice>}
      <Field label="Note" hint={diff !== 0 ? 'Needed when the count differs.' : 'Optional.'} value={note} onChange={(e) => setNote(e.target.value)} />
      {go.isError && <Notice tone="error">{go.error.message}</Notice>}
      <div className="flex gap-3"><Button busy={go.isPending} disabled={counted === null || (diff !== 0 && note.trim().length < 3)} onClick={() => go.mutate()}>Close the register</Button><Button look="secondary" onClick={onClose}>Cancel</Button></div>
    </Dialog>
  );
}

// ---------------------------------------------------------------- settlements

function Settlements() {
  const queries = useQueryClient();
  const [open, setOpen] = useState<string | null>(null);
  const check = useMutation({ mutationFn: () => body(api.POST('/settlements/refresh')), onSuccess: () => queries.invalidateQueries({ queryKey: ['settlements'] }) });
  return (
    <>
      <p className="mb-3 text-ink-soft">Razorpay pays the money it collects into your bank a day or two later, less its fee. Each settlement is checked line by line against the payments recorded here, every morning.</p>
      <div className="mb-4 flex flex-wrap items-center gap-3">
        <Button look="secondary" busy={check.isPending} onClick={() => check.mutate()}>Check the last seven days now</Button>
        {check.isSuccess && <span role="status">{check.data.message}</span>}
        {check.isError && <Notice tone="error">{check.error.message}</Notice>}
      </div>
      <PagedList<Schemas['Settlement']> queryKey={['settlements']} empty="No settlements yet. They appear after Razorpay pays out."
        load={(cursor) => body(api.GET('/settlements', { params: { query: { cursor, limit: 20 } } }))}>
        {(s) => (
          <button type="button" onClick={() => setOpen(s.id)} className="flex min-h-14 w-full flex-wrap items-center justify-between gap-3 px-4 py-3 text-left">
            <span><strong>{new Intl.DateTimeFormat('en-IN', { dateStyle: 'medium' }).format(new Date(s.settledOn))}</strong>{s.utr ? ` · UTR ${s.utr}` : ''}
              <span className={`block text-sm ${s.match === 'MISMATCH' ? 'font-semibold text-danger' : 'text-ink-soft'}`}>{s.match === 'MATCHED' ? `All ${s.items} lines match` : `${s.problems} of ${s.items} lines need a look`}</span></span>
            <span className="text-right"><strong>{formatMoney(s.net)}</strong><span className="block text-sm text-ink-soft">{formatMoney(s.gross)} less {formatMoney(s.fee)} fee</span></span>
          </button>
        )}
      </PagedList>
      {open && <SettlementDialog id={open} onClose={() => setOpen(null)} />}
    </>
  );
}

function SettlementDialog({ id, onClose }: { id: string; onClose: () => void }) {
  const q = useQuery({ queryKey: ['settlements', id], queryFn: () => unwrap(api.GET('/settlements/{id}', { params: { path: { id } } })) });
  return (
    <Dialog title="Settlement" onClose={onClose} wide>
      <QueryView query={q}>{(s) => (
        <>
          <p>{s.reference}{s.utr ? `, UTR ${s.utr}` : ''}: {formatMoney(s.net)} paid in.</p>
          <ul className="divide-y divide-line">
            {(s.lines ?? []).map((l) => (
              <li key={l.entityId} className="flex flex-wrap justify-between gap-3 py-2">
                <span>{l.kind === 'payment' ? 'Payment' : l.kind === 'refund' ? 'Refund' : 'Adjustment'} {l.entityId}{l.billLabel ? ` · ${l.billLabel}` : ''}
                  {l.problem && <span className="block font-semibold text-danger">{l.problem}</span>}</span>
                <span>{formatMoney(l.amount)}<span className="block text-sm text-ink-soft">fee {formatMoney(l.fee)}</span></span>
              </li>
            ))}
          </ul>
          <Button onClick={onClose}>Close</Button>
        </>
      )}</QueryView>
    </Dialog>
  );
}

// ---------------------------------------------------------------- the Razorpay account

function Gateway() {
  const queries = useQueryClient();
  const q = useQuery({ queryKey: ['gateway'], queryFn: () => unwrap(api.GET('/gateway-account')) });
  const [confirm, setConfirm] = useState(false);
  const off = useMutation({ mutationFn: () => unwrap(api.DELETE('/gateway-account')), onSuccess: () => { setConfirm(false); void queries.invalidateQueries({ queryKey: ['gateway'] }); } });
  return (
    <QueryView query={q}>{(g) => (
      <section aria-label="Razorpay account" className="max-w-2xl space-y-3 rounded-card border border-line bg-surface p-5">
        <h2 className="text-xl font-bold">{g.status === 'ACTIVE' ? 'Connected to Razorpay' : g.status === 'PENDING' ? 'Razorpay needs attention' : 'Not connected'}</h2>
        <p className="text-ink-soft">Payment links and online payments go straight into your own Razorpay account. The platform never holds your money or sees card details.</p>
        {g.problem && <Notice tone={g.status === 'NOT_CONNECTED' ? 'info' : 'error'}>{g.problem}</Notice>}
        {g.accountRef && <dl className="space-y-1"><div><dt className="inline font-semibold">Account: </dt><dd className="inline">{g.accountRef}{g.mode === 'test' ? ' (test mode)' : ''}</dd></div>
          {g.webhookUrl && <div><dt className="inline font-semibold">Payment events arrive at: </dt><dd className="inline break-all">{g.webhookUrl}</dd></div>}</dl>}
        <div className="flex flex-wrap gap-3">
          {g.connectUrl && <a href={g.connectUrl} className="inline-flex min-h-12 items-center rounded-control bg-accent px-5 font-semibold text-on-accent">{g.status === 'NOT_CONNECTED' ? 'Connect your Razorpay account' : 'Connect again'}</a>}
          {g.status !== 'NOT_CONNECTED' && <Button look="secondary" onClick={() => setConfirm(true)}>Disconnect</Button>}
        </div>
        {!g.available && <p className="text-sm text-ink-soft">Until it is available, take payments at the counter and record them on the bill.</p>}
        {confirm && (
          <Dialog title="Disconnect Razorpay?" onClose={() => setConfirm(false)}>
            <p>Payment links stop working here. Money already paid stays in your Razorpay account, and refunds of online payments need the account connected.</p>
            {off.isError && <Notice tone="error">{off.error.message}</Notice>}
            <div className="flex gap-3"><Button busy={off.isPending} onClick={() => off.mutate()}>Disconnect</Button><Button look="secondary" onClick={() => setConfirm(false)}>Keep it</Button></div>
          </Dialog>
        )}
      </section>
    )}</QueryView>
  );
}

/** Where Razorpay sends the owner back after they allow access. */
export function ConnectReturn() {
  const [params] = useSearchParams();
  const navigate = useNavigate();
  const queries = useQueryClient();
  const sent = useRef(false);
  const code = params.get('code');
  const state = params.get('state');
  const refused = params.get('error');
  const go = useMutation({
    mutationFn: () => unwrap(api.PUT('/gateway-account', { body: { authorizationCode: code!, state: state! } })),
    onSuccess: () => { void queries.invalidateQueries({ queryKey: ['gateway'] }); void navigate('/restaurant/payments?tab=Razorpay', { replace: true }); },
  });
  useEffect(() => {
    if (code && state && !sent.current) { sent.current = true; go.mutate(); }
  }, [code, state, go]);
  return (
    <>
      <PageTitle>Connecting Razorpay</PageTitle>
      {refused || !code || !state ? <Notice tone="error">Razorpay did not give access{params.get('error_description') ? `: ${params.get('error_description')}` : ''}. Start again from Payments.</Notice>
        : go.isError ? <Notice tone="error">{go.error.message}</Notice> : <p role="status">Finishing the connection…</p>}
      {(refused || go.isError || !code) && <a href="/restaurant/payments?tab=Razorpay" className="underline">Back to Payments</a>}
    </>
  );
}
