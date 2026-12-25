import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { PagedList } from '~/components/paged';
import { QueryView } from '~/components/query-view';
import { ReasonDialog } from '~/components/reason-dialog';
import { Button, Check, Choice, Dialog, Field, Notice } from '~/components/ui';
import { api, body, unwrap, type Schemas } from '~/lib/api';
import { featureAreas, planNames } from '~/lib/features';
import { formatMoney, toPaise, toRupees, when } from '~/lib/format';

type Invoice = Schemas['PlatformInvoice'];
const tabs = ['Invoices', 'Plans', 'Offers'] as const;
const day = (iso: string) => new Intl.DateTimeFormat('en-IN', { day: 'numeric', month: 'short', year: 'numeric', timeZone: 'Asia/Kolkata' }).format(new Date(iso));

/** What restaurants owe and have paid, plan features and prices, and offers. */
export function PlatformBilling() {
  const [tab, setTab] = useState<(typeof tabs)[number]>('Invoices');
  return (
    <>
      <h1 className="mb-6 text-3xl font-bold">Billing</h1>
      <div role="tablist" aria-label="Billing" className="mb-6 flex flex-wrap gap-1">
        {tabs.map((t) => <button key={t} type="button" role="tab" aria-selected={tab === t} onClick={() => setTab(t)} className={`min-h-12 rounded-control px-4 font-semibold ${tab === t ? 'bg-ink text-bg' : 'border border-line bg-surface'}`}>{t}</button>)}
      </div>
      <div role="tabpanel" aria-label={tab}>
        {tab === 'Invoices' && <Invoices />}
        {tab === 'Plans' && <Plans />}
        {tab === 'Offers' && <Offers />}
      </div>
    </>
  );
}

function Invoices() {
  const [status, setStatus] = useState<'' | 'OPEN' | 'PAID' | 'VOID'>('OPEN');
  const [acting, setActing] = useState<{ invoice: Invoice; act: 'paid' | 'void' } | null>(null);
  const queries = useQueryClient();
  return (
    <>
      <div className="mb-4 w-56"><Choice label="Showing" value={status} onChange={(e) => setStatus(e.target.value as typeof status)}><option value="OPEN">Unpaid</option><option value="PAID">Paid</option><option value="VOID">Voided</option><option value="">All</option></Choice></div>
      <PagedList<Invoice> queryKey={['admin', 'invoices', status]} empty="No invoices here."
        load={(cursor) => body(api.GET('/admin/invoices', { params: { query: { cursor, limit: 30, status: status || undefined } } }))}>
        {(i) => (
          <div className="flex flex-wrap items-center justify-between gap-3 px-4 py-3">
            <span><strong>{i.restaurantName}</strong> · {i.number}<span className="block text-sm text-ink-soft">{i.description}. Issued {day(i.issuedAt)}{i.dueAt ? `, due ${day(i.dueAt)}` : ''}{i.paidAt ? `, paid ${day(i.paidAt)}` : ''}{i.paidNote ? ` (${i.paidNote})` : ''}{i.voidReason ? `. Voided: ${i.voidReason}` : ''}</span></span>
            <span className="flex flex-wrap items-center gap-2">
              <strong>{formatMoney(i.total)}</strong>
              <a className="underline" href={i.pdfUrl} target="_blank" rel="noreferrer">PDF<span className="sr-only"> of {i.number}</span></a>
              {i.status === 'OPEN' && <>
                <Button look="secondary" aria-label={`Record payment of ${i.number}`} onClick={() => setActing({ invoice: i, act: 'paid' })}>Record payment</Button>
                <Button look="secondary" aria-label={`Void ${i.number}`} onClick={() => setActing({ invoice: i, act: 'void' })}>Void</Button>
              </>}
            </span>
          </div>
        )}
      </PagedList>
      {acting && <ReasonDialog min={3} danger={acting.act === 'void'}
        title={acting.act === 'paid' ? `Record payment of ${acting.invoice.number}?` : `Void ${acting.invoice.number}?`}
        text={acting.act === 'paid' ? `Only when ${formatMoney(acting.invoice.total)} has arrived outside Razorpay, such as by bank transfer. Give the reference.` : 'A renewal is issued again with the current plan and branches.'}
        label={acting.act === 'paid' ? 'Record payment' : 'Void'}
        act={(text) => acting.act === 'paid' ? unwrap(api.POST('/admin/invoices/{id}/payments', { params: { path: { id: acting.invoice.id } }, body: { note: text } }))
          : unwrap(api.POST('/admin/invoices/{id}/void', { params: { path: { id: acting.invoice.id } }, body: { reason: text } }))}
        onClose={() => setActing(null)} onDone={() => { setActing(null); void queries.invalidateQueries({ queryKey: ['admin', 'invoices'] }); }} />}
    </>
  );
}

function Plans() {
  const q = useQuery({ queryKey: ['plans'], queryFn: () => unwrap(api.GET('/plans')) });
  const [editing, setEditing] = useState<Schemas['Plan'] | null>(null);
  return (
    <QueryView query={q}>{(plans) => (
      <>
        <ul className="grid gap-4 md:grid-cols-2">
          {plans.map((p) => (
            <li key={p.code} className="rounded-card border border-line bg-surface p-5">
              <h2 className="text-xl font-bold">{p.name}</h2>
              <p>{formatMoney(p.monthlyPerBranch)} a month, {formatMoney(p.annualPerBranch)} a year, per branch</p>
              {(p.nextPrices ?? []).map((n) => <p key={n.cycle + n.validFrom} className="text-sm text-ink-soft">From {day(n.validFrom)}: {formatMoney(n.perBranch)} {n.cycle === 'ANNUAL' ? 'a year' : 'a month'}</p>)}
              <p className="text-sm text-ink-soft">{p.features.filter((f) => f.included).length} features</p>
              <div className="mt-3"><Button look="secondary" onClick={() => setEditing(p)} aria-label={`Change ${p.name}`}>Change</Button></div>
            </li>
          ))}
        </ul>
        {editing && <PlanDialog plan={editing} onClose={() => setEditing(null)} />}
      </>
    )}</QueryView>
  );
}

function PlanDialog({ plan, onClose }: { plan: Schemas['Plan']; onClose: () => void }) {
  const queries = useQueryClient();
  const [features, setFeatures] = useState(() => new Set(plan.features.filter((f) => f.included).map((f) => f.feature)));
  const [monthly, setMonthly] = useState('');
  const [annual, setAnnual] = useState('');
  const [from, setFrom] = useState('');
  const [reason, setReason] = useState('');
  const m = monthly ? toPaise(monthly) : undefined;
  const a = annual ? toPaise(annual) : undefined;
  const pricing = m !== undefined || a !== undefined;
  const valid = m !== null && a !== null && (!pricing || from !== '') && reason.trim().length >= 3;
  const go = useMutation({
    mutationFn: () => unwrap(api.PUT('/admin/plans/{code}', { params: { path: { code: plan.code } }, body: { features: [...features], reason: reason.trim(),
      ...(m != null ? { monthlyPerBranch: m } : {}), ...(a != null ? { annualPerBranch: a } : {}), ...(pricing ? { validFrom: from } : {}) } })),
    onSuccess: () => { void queries.invalidateQueries({ queryKey: ['plans'] }); onClose(); },
  });
  return (
    <Dialog title={`Change ${plan.name}`} onClose={onClose} wide>
      <p className="text-ink-soft">Feature changes apply at once to every restaurant on {plan.name}. New prices start on a date and apply to invoices issued from then; old invoices keep their price.</p>
      {featureAreas.map(([area, list]) => (
        <fieldset key={area} className="space-y-1">
          <legend className="font-bold">{area}</legend>
          {list.map(([code, name]) => <Check key={code} label={name} checked={features.has(code)} onChange={(e) => { const next = new Set(features); if (e.target.checked) next.add(code); else next.delete(code); setFeatures(next); }} />)}
        </fieldset>
      ))}
      <div className="grid gap-3 sm:grid-cols-3">
        <Field label="New monthly price, ₹" inputMode="decimal" value={monthly} onChange={(e) => setMonthly(e.target.value)} hint={`Now ${toRupees(plan.monthlyPerBranch)}`} />
        <Field label="New yearly price, ₹" inputMode="decimal" value={annual} onChange={(e) => setAnnual(e.target.value)} hint={`Now ${toRupees(plan.annualPerBranch)}`} />
        <Field label="Prices start on" type="date" value={from} onChange={(e) => setFrom(e.target.value)} />
      </div>
      <Field label="Reason" hint="Kept in the audit log." value={reason} onChange={(e) => setReason(e.target.value)} />
      {go.isError && <Notice tone="error">{go.error.message}</Notice>}
      <div className="flex gap-3"><Button busy={go.isPending} disabled={!valid} onClick={() => go.mutate()}>Save</Button><Button look="secondary" onClick={onClose}>Cancel</Button></div>
    </Dialog>
  );
}

function Offers() {
  const queries = useQueryClient();
  const q = useQuery({ queryKey: ['admin', 'promotions'], queryFn: () => unwrap(api.GET('/admin/promotions')) });
  const [code, setCode] = useState('');
  const [percent, setPercent] = useState('10');
  const [plan, setPlan] = useState('');
  const [starts, setStarts] = useState('');
  const [ends, setEnds] = useState('');
  const pct = Number(percent);
  const valid = /^[A-Z0-9]{3,20}$/.test(code) && Number.isInteger(pct) && pct >= 1 && pct <= 100 && starts && ends && ends > starts;
  const go = useMutation({
    mutationFn: () => unwrap(api.POST('/admin/promotions', { body: { code, percentOff: pct, startsAt: new Date(starts).toISOString(), endsAt: new Date(ends).toISOString(), ...(plan ? { plan: plan as Schemas['Promotion']['plan'] } : {}) } })),
    onSuccess: () => { setCode(''); void queries.invalidateQueries({ queryKey: ['admin', 'promotions'] }); },
  });
  return (
    <div className="grid gap-8 lg:grid-cols-[minmax(0,1fr)_22rem]">
      <QueryView query={q}>{(list) => list.length === 0 ? <p className="text-ink-soft">No offers yet.</p> : (
        <ul className="divide-y divide-line rounded-card border border-line bg-surface">
          {list.map((o) => <li key={o.id} className="px-4 py-3"><strong>{o.code}</strong>: {o.percentOff}% off one invoice{o.plan ? ` on ${planNames[o.plan]}` : ''}
            <span className="block text-sm text-ink-soft">{when(o.startsAt)} to {when(o.endsAt)}, used {o.redeemed ?? 0} times</span></li>)}
        </ul>
      )}</QueryView>
      <section aria-label="New offer" className="space-y-3 rounded-card border border-line bg-surface p-5">
        <h2 className="text-xl font-bold">New offer</h2>
        <p className="text-sm text-ink-soft">Each restaurant can use an offer once, on one invoice.</p>
        <Field label="Code" value={code} onChange={(e) => setCode(e.target.value.toUpperCase())} hint="3 to 20 capital letters and digits" />
        <Field label="Percent off" type="number" min={1} max={100} value={percent} onChange={(e) => setPercent(e.target.value)} />
        <Choice label="Plan" value={plan} onChange={(e) => setPlan(e.target.value)}><option value="">Any plan</option>{Object.entries(planNames).map(([c, n]) => <option key={c} value={c}>{n}</option>)}</Choice>
        <Field label="Starts" type="datetime-local" value={starts} onChange={(e) => setStarts(e.target.value)} />
        <Field label="Ends" type="datetime-local" value={ends} onChange={(e) => setEnds(e.target.value)} />
        {go.isError && <Notice tone="error">{go.error.message}</Notice>}
        <Button busy={go.isPending} disabled={!valid} onClick={() => go.mutate()}>Create offer</Button>
      </section>
    </div>
  );
}

/** A restaurant's subscription, and changing it by hand with a reason. */
export function RestaurantSubscription({ id }: { id: string }) {
  const queries = useQueryClient();
  const key = ['admin', 'subscription', id];
  const q = useQuery({ queryKey: key, queryFn: () => unwrap(api.GET('/admin/restaurants/{id}/subscription', { params: { path: { id } } })) });
  const [open, setOpen] = useState(false);
  return (
    <section aria-label="Subscription" className="mb-10 max-w-3xl">
      <h2 className="mb-3 text-2xl font-bold">Subscription</h2>
      <QueryView query={q}>{(s) => (
        <>
          <p>{planNames[s.plan]} {s.cycle === 'ANNUAL' ? 'yearly' : 'monthly'}, {s.status.toLowerCase()}, until {when(s.periodEnd)}. {s.branchCount} {s.branchCount === 1 ? 'branch' : 'branches'}; next term {formatMoney(s.renewalTotal)}.</p>
          {s.openInvoices.length > 0 && <p className="text-ink-soft">{s.openInvoices.length} unpaid {s.openInvoices.length === 1 ? 'invoice' : 'invoices'}, {formatMoney(s.openInvoices.reduce((t, i) => t + i.total, 0))}.</p>}
          <div className="mt-3"><Button look="secondary" onClick={() => setOpen(true)}>Change by hand</Button></div>
          {open && <OverrideDialog id={id} s={s} onClose={() => setOpen(false)} onDone={() => { setOpen(false); void queries.invalidateQueries({ queryKey: key }); void queries.invalidateQueries({ queryKey: ['admin', 'entitlements', id] }); }} />}
        </>
      )}</QueryView>
    </section>
  );
}

function OverrideDialog({ id, s, onClose, onDone }: { id: string; s: Schemas['Subscription']; onClose: () => void; onDone: () => void }) {
  const [plan, setPlan] = useState(s.plan);
  const [cycle, setCycle] = useState(s.cycle);
  const [until, setUntil] = useState('');
  const [status, setStatus] = useState('');
  const [reason, setReason] = useState('');
  const go = useMutation({
    mutationFn: () => unwrap(api.PUT('/admin/restaurants/{id}/subscription', { params: { path: { id } }, body: { reason: reason.trim(),
      ...(plan !== s.plan ? { plan } : {}), ...(cycle !== s.cycle ? { cycle } : {}), ...(until ? { periodEnd: new Date(until).toISOString() } : {}),
      ...(status ? { status: status as 'ACTIVE' | 'EXPIRED' } : {}) } })),
    onSuccess: onDone,
  });
  return (
    <Dialog title="Change the subscription by hand" onClose={onClose}>
      <p className="text-ink-soft">This works at once, without an invoice. It is kept in the audit log, and the restaurant sees it in its own.</p>
      <Choice label="Plan" value={plan} onChange={(e) => setPlan(e.target.value as typeof plan)}>{Object.entries(planNames).map(([c, n]) => <option key={c} value={c}>{n}</option>)}</Choice>
      <Choice label="Billed" value={cycle} onChange={(e) => setCycle(e.target.value as typeof cycle)}><option value="MONTHLY">Monthly</option><option value="ANNUAL">Yearly</option></Choice>
      <Field label="Extend the term or trial to" type="datetime-local" value={until} onChange={(e) => setUntil(e.target.value)} />
      <Choice label="Status" value={status} onChange={(e) => setStatus(e.target.value)}><option value="">Leave as it is</option><option value="ACTIVE">Active: lift grace or expiry (needs a new end)</option><option value="EXPIRED">Expired: stop new orders now</option></Choice>
      <Field label="Reason" value={reason} onChange={(e) => setReason(e.target.value)} />
      {go.isError && <Notice tone="error">{go.error.message}</Notice>}
      <div className="flex gap-3"><Button busy={go.isPending} disabled={reason.trim().length < 3} onClick={() => go.mutate()}>Save</Button><Button look="secondary" onClick={onClose}>Cancel</Button></div>
    </Dialog>
  );
}
