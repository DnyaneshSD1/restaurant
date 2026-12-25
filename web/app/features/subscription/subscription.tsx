import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { PagedList } from '~/components/paged';
import { QueryView } from '~/components/query-view';
import { Button, Dialog, Field, Notice, PageTitle } from '~/components/ui';
import { api, body, unwrap, type Schemas } from '~/lib/api';
import { pay } from '~/lib/checkout';
import { featureAreas, planNames } from '~/lib/features';
import { formatMoney } from '~/lib/format';

type Subscription = Schemas['Subscription'];
type Invoice = Schemas['PlatformInvoice'];
type Plan = Schemas['Plan'];
type Cycle = 'MONTHLY' | 'ANNUAL';

const day = (iso: string) => new Intl.DateTimeFormat('en-IN', { day: 'numeric', month: 'long', year: 'numeric', timeZone: 'Asia/Kolkata' }).format(new Date(iso));
const kindWords: Record<string, string> = { RENEWAL: 'Renewal', UPGRADE: 'Upgrade', BRANCH: 'New branch' };

/** The owner's subscription: what it is, what is owed, and changing the plan. */
export function SubscriptionPage() {
  const sub = useQuery({ queryKey: ['subscription'], queryFn: () => unwrap(api.GET('/subscription')) });
  return (
    <>
      <PageTitle>Subscription</PageTitle>
      <QueryView query={sub}>{(s) => (
        <div className="space-y-10">
          <Summary s={s} />
          {s.openInvoices.length > 0 && <OpenInvoices s={s} />}
          <Plans s={s} />
          <section aria-labelledby="history">
            <h2 id="history" className="mb-3 text-xl font-bold">Invoices</h2>
            <PagedList<Invoice> queryKey={['subscription', 'invoices']} empty="No invoices yet."
              load={(cursor) => body(api.GET('/subscription/invoices', { params: { query: { cursor, limit: 20 } } }))}>
              {(i) => (
                <div className="flex flex-wrap items-center justify-between gap-3 px-4 py-3">
                  <span><strong>{i.number}</strong> · {i.description}<span className="block text-sm text-ink-soft">{day(i.issuedAt)}{i.status === 'PAID' && i.paidAt ? `, paid ${day(i.paidAt)}` : i.status === 'VOID' ? ', voided' : ', not paid'}</span></span>
                  <span className="flex items-center gap-3"><strong>{formatMoney(i.total)}</strong><a className="underline" href={i.pdfUrl} target="_blank" rel="noreferrer">PDF<span className="sr-only"> of invoice {i.number}</span></a></span>
                </div>
              )}
            </PagedList>
          </section>
        </div>
      )}</QueryView>
    </>
  );
}

function Summary({ s }: { s: Subscription }) {
  const name = planNames[s.plan];
  const line = s.status === 'TRIAL' ? `Free trial of ${name}, until ${day(s.periodEnd)}.`
    : s.status === 'GRACE' ? `${name}. The renewal is unpaid: new orders stop on ${day(s.graceUntil ?? s.periodEnd)}.`
      : s.status === 'EXPIRED' ? `${name} has ended. New orders have stopped; open orders and bills can still be finished.`
        : `${name}, ${s.cycle === 'ANNUAL' ? 'yearly' : 'monthly'}. This term ends on ${day(s.periodEnd)}.`;
  return (
    <section aria-label="Your plan" className="rounded-card border border-line bg-surface p-5">
      <h2 className="text-2xl font-bold">{name}</h2>
      {s.status === 'GRACE' || s.status === 'EXPIRED' ? <Notice tone="error">{line}</Notice> : <p>{line}</p>}
      <p className="mt-2 text-ink-soft">
        {s.branchCount} {s.branchCount === 1 ? 'branch' : 'branches'}. The next term costs {formatMoney(s.renewalTotal)} with GST
        {s.nextPlan || s.nextCycle ? `, on ${planNames[s.nextPlan ?? s.plan]} ${(s.nextCycle ?? s.cycle) === 'ANNUAL' ? 'yearly' : 'monthly'}` : ''}.
      </p>
      <p className="mt-2 text-sm text-ink-soft">Renewals are not taken automatically: the invoice is emailed a week before the term ends, and you pay it here.</p>
    </section>
  );
}

function OpenInvoices({ s }: { s: Subscription }) {
  return (
    <section aria-labelledby="to-pay">
      <h2 id="to-pay" className="mb-3 text-xl font-bold">To pay</h2>
      {!s.canPayOnline && <Notice>Online payment is not set up yet. Pay by bank transfer and send the reference to support; the invoice is marked paid once it arrives.</Notice>}
      <ul className="space-y-3">{s.openInvoices.map((i) => <li key={i.id}><OpenInvoice invoice={i} online={s.canPayOnline} /></li>)}</ul>
    </section>
  );
}

function OpenInvoice({ invoice: i, online }: { invoice: Invoice; online: boolean }) {
  const paying = usePay();
  return (
    <article aria-label={`Invoice ${i.number}`} className="flex flex-wrap items-center justify-between gap-3 rounded-card border border-line bg-surface p-4">
      <span>
        <strong>{kindWords[i.kind]}: {i.description}</strong>
        <span className="block text-sm text-ink-soft">{i.number}{i.dueAt ? `, due ${day(i.dueAt)}` : ''}{i.credit > 0 ? `. Includes ${formatMoney(i.credit)} credit` : ''}{i.discount > 0 ? `, ${formatMoney(i.discount)} off` : ''}</span>
      </span>
      <span className="flex flex-wrap items-center gap-3">
        <strong className="text-lg">{formatMoney(i.total)}</strong>
        <a className="underline" href={i.pdfUrl} target="_blank" rel="noreferrer">PDF<span className="sr-only"> of invoice {i.number}</span></a>
        {online && <Button busy={paying.isPending} onClick={() => paying.mutate(i.id)} aria-label={`Pay invoice ${i.number}`}>Pay {formatMoney(i.total)}</Button>}
      </span>
      {paying.isError && <div className="w-full"><Notice tone="error">{paying.error.message}</Notice></div>}
      {paying.data === 'closed' && <div className="w-full"><Notice>The payment window was closed. Nothing was charged.</Notice></div>}
    </article>
  );
}

/** Starts Checkout for an invoice and confirms Razorpay's answer here, so the plan changes at once. */
function usePay() {
  const queries = useQueryClient();
  return useMutation({
    mutationFn: async (invoiceId: string): Promise<'paid' | 'closed'> => {
      const session = await unwrap(api.POST('/subscription/checkout', { params: { header: { 'Idempotency-Key': crypto.randomUUID() } }, body: { invoiceId } }));
      const result = await pay(session);
      if (!result) return 'closed';
      await unwrap(api.POST('/subscription/checkout/verify', { body: result }));
      return 'paid';
    },
    onSettled: () => Promise.all([queries.invalidateQueries({ queryKey: ['subscription'] }), queries.invalidateQueries({ queryKey: ['entitlements'] })]),
  });
}

function Plans({ s }: { s: Subscription }) {
  const plans = useQuery({ queryKey: ['plans'], staleTime: 300_000, queryFn: () => unwrap(api.GET('/plans')) });
  const [cycle, setCycle] = useState<Cycle>(s.cycle);
  const [choosing, setChoosing] = useState<Plan | null>(null);
  return (
    <section aria-labelledby="plans">
      <div className="mb-3 flex flex-wrap items-center justify-between gap-3">
        <h2 id="plans" className="text-xl font-bold">Plans</h2>
        <div role="group" aria-label="Billed" className="grid grid-cols-2 overflow-hidden rounded-control border border-line">
          {(['MONTHLY', 'ANNUAL'] as const).map((c) => <button key={c} type="button" aria-pressed={cycle === c} onClick={() => setCycle(c)} className={`min-h-12 px-5 font-semibold ${cycle === c ? 'bg-ink text-bg' : 'bg-surface'}`}>{c === 'MONTHLY' ? 'Monthly' : 'Yearly'}</button>)}
        </div>
      </div>
      <p className="mb-4 text-ink-soft">Prices are per open branch, before 18% GST.</p>
      <QueryView query={plans}>{(list) => (
        <>
          <ul className="grid gap-4 md:grid-cols-2 xl:grid-cols-4">
            {list.map((p) => {
              const current = p.code === s.plan && cycle === s.cycle;
              const price = cycle === 'ANNUAL' ? p.annualPerBranch : p.monthlyPerBranch;
              const saving = p.monthlyPerBranch * 12 - p.annualPerBranch;
              return (
                <li key={p.code} className={`flex flex-col gap-3 rounded-card border bg-surface p-5 ${current ? 'border-accent' : 'border-line'}`}>
                  <h3 className="text-xl font-bold">{p.name}</h3>
                  <p><strong className="text-2xl">{formatMoney(price)}</strong> a {cycle === 'ANNUAL' ? 'year' : 'month'}</p>
                  {cycle === 'ANNUAL' && saving > 0 && <p className="text-sm text-ink-soft">Saves {formatMoney(saving)} against paying monthly</p>}
                  <div className="mt-auto">{current ? <p className="font-semibold">Your plan</p>
                    : <Button look={p.code === s.plan ? 'secondary' : 'primary'} onClick={() => setChoosing(p)} aria-label={`Choose ${p.name} ${cycle === 'ANNUAL' ? 'yearly' : 'monthly'}`}>Choose</Button>}</div>
                </li>
              );
            })}
          </ul>
          <Compare plans={list} />
        </>
      )}</QueryView>
      {choosing && <ChangeDialog s={s} plan={choosing} cycle={cycle} onClose={() => setChoosing(null)} />}
    </section>
  );
}

function Compare({ plans }: { plans: Plan[] }) {
  const has = (p: Plan, code: string) => p.features.some((f) => f.feature === code && f.included);
  return (
    <details className="mt-6 rounded-card border border-line bg-surface p-4">
      <summary className="min-h-12 cursor-pointer font-semibold leading-[3rem]">Compare what each plan includes</summary>
      <div className="overflow-x-auto">
        <table className="w-full min-w-[36rem] text-left">
          <thead><tr><th scope="col" className="py-2">Feature</th>{plans.map((p) => <th key={p.code} scope="col" className="py-2">{p.name}</th>)}</tr></thead>
          {featureAreas.map(([area, features]) => (
            <tbody key={area}>
              <tr><th colSpan={plans.length + 1} scope="colgroup" className="pt-4 text-lg">{area}</th></tr>
              {features.map(([code, name]) => (
                <tr key={code} className="border-t border-line">
                  <th scope="row" className="py-2 font-normal">{name}</th>
                  {plans.map((p) => <td key={p.code}>{has(p, code) ? <span aria-label="Included">✓</span> : <span aria-label="Not included" className="text-ink-soft">–</span>}</td>)}
                </tr>
              ))}
            </tbody>
          ))}
        </table>
      </div>
    </details>
  );
}

function ChangeDialog({ s, plan, cycle, onClose }: { s: Subscription; plan: Plan; cycle: Cycle; onClose: () => void }) {
  const queries = useQueryClient();
  const [code, setCode] = useState('');
  const [applied, setApplied] = useState<string | undefined>();
  const choice = { plan: plan.code, cycle, ...(applied ? { promotionCode: applied } : {}) };
  const quote = useQuery({ queryKey: ['subscription', 'quote', choice], retry: false, queryFn: () => unwrap(api.POST('/subscription/quote', { body: choice })) });
  const paying = usePay();
  const [key] = useState(() => crypto.randomUUID());
  const go = useMutation({
    mutationFn: () => unwrap(api.POST('/subscription/change', { params: { header: { 'Idempotency-Key': key } }, body: choice })),
    onSuccess: async (after) => {
      await queries.invalidateQueries({ queryKey: ['subscription'] });
      await queries.invalidateQueries({ queryKey: ['entitlements'] });
      const upgrade = after.openInvoices.find((i) => i.kind === 'UPGRADE');
      if (upgrade && after.canPayOnline) paying.mutate(upgrade.id, { onSuccess: (r) => { if (r === 'paid') onClose(); } });
      else onClose();
    },
  });
  const q = quote.data;
  return (
    <Dialog title={`${plan.name}, ${cycle === 'ANNUAL' ? 'yearly' : 'monthly'}`} onClose={onClose}>
      {quote.isError && <Notice tone="error">{quote.error.message}</Notice>}
      {quote.isPending && <p>Working out the price…</p>}
      {q && (
        <>
          <p>{q.explanation}</p>
          {q.when === 'NOW' && q.chargeNow > 0 && (
            <dl className="space-y-1 border-t border-line pt-3">
              <div className="flex justify-between"><dt>{plan.name}</dt><dd>{formatMoney(q.subtotal)}</dd></div>
              {q.credit > 0 && <div className="flex justify-between"><dt>Credit for unused days</dt><dd>−{formatMoney(q.credit)}</dd></div>}
              {q.discount > 0 && <div className="flex justify-between"><dt>Offer</dt><dd>−{formatMoney(q.discount)}</dd></div>}
              <div className="flex justify-between"><dt>GST</dt><dd>{formatMoney(q.tax)}</dd></div>
              <div className="flex justify-between border-t border-line pt-2 text-xl font-bold"><dt>To pay now</dt><dd>{formatMoney(q.chargeNow)}</dd></div>
            </dl>
          )}
          <p className="text-ink-soft">The term after that costs {formatMoney(q.nextRenewal)} with GST{q.discount > 0 && q.when !== 'NOW' ? ', with your offer' : ''}.</p>
        </>
      )}
      <div className="flex items-end gap-2">
        <div className="flex-1"><Field label="Offer code" value={code} onChange={(e) => setCode(e.target.value.toUpperCase())} autoCapitalize="characters" /></div>
        <Button look="secondary" disabled={code.trim().length < 3} onClick={() => setApplied(code.trim())}>Apply</Button>
      </div>
      {go.isError && <Notice tone="error">{go.error.message}</Notice>}
      {paying.isError && <Notice tone="error">{paying.error.message}</Notice>}
      {paying.data === 'closed' && <Notice>The payment window was closed. The upgrade waits under To pay for two days.</Notice>}
      {q && !s.canPayOnline && q.chargeNow > 0 && <Notice>Online payment is not set up yet. The invoice will wait under To pay for a bank transfer.</Notice>}
      <div className="flex gap-3">
        <Button busy={go.isPending || paying.isPending} disabled={!q || quote.isError} onClick={() => go.mutate()}>
          {q?.when === 'NOW' && q.chargeNow > 0 ? `Upgrade and pay ${formatMoney(q.chargeNow)}` : q?.when === 'AT_RENEWAL' ? 'Change at the renewal' : 'Change plan'}
        </Button>
        <Button look="secondary" onClick={onClose}>Cancel</Button>
      </div>
    </Dialog>
  );
}
