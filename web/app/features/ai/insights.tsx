import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { QueryView } from '~/components/query-view';
import { Button, Choice, Field, Notice, PageTitle } from '~/components/ui';
import { addDays, indiaToday, span } from '~/features/analytics/period';
import { Stat } from '~/features/analytics/charts';
import { useBranches } from '~/features/restaurant/shared';
import { api, body, unwrap, type Schemas } from '~/lib/api';
import { formatMoney, when } from '~/lib/format';
import { PlanGate } from '~/lib/plan';
import { useCan } from '~/lib/session';

const TABS = [['suggestions', 'Suggestions', 'ai.recommendations'], ['forecasts', 'Forecasts', 'ai.forecast'], ['profit', 'Profitability', 'ai.profitability'],
  ['customers', 'Customers', 'ai.customers'], ['ask', 'Ask', 'ai.assistant']] as const;
type Tab = (typeof TABS)[number][0];

/** Elite Plus insights. Everything here is worked out from the restaurant's own figures, with the evidence shown. */
export function Insights() {
  const can = useCan();
  const [tab, setTab] = useState<Tab>('suggestions');
  if (!can('report.revenue')) return <Notice>Insights are for owners and admins.</Notice>;
  const [, name, feature] = TABS.find(([k]) => k === tab)!;
  return (
    <>
      <PageTitle>Insights</PageTitle>
      <p className="mb-6 max-w-3xl text-ink-soft">Worked out each night from your own sales, stock and orders. Each suggestion shows the figures it rests on; nothing here comes from guesswork or another restaurant&apos;s data.</p>
      <div role="tablist" aria-label="Insights" className="mb-6 flex flex-wrap gap-1">
        {TABS.map(([key, label]) => <button key={key} type="button" role="tab" aria-selected={tab === key} onClick={() => setTab(key)} className={`min-h-12 rounded-control px-4 font-semibold ${tab === key ? 'bg-ink text-bg' : 'border border-line bg-surface'}`}>{label}</button>)}
      </div>
      <div role="tabpanel" aria-label={name}>
        <PlanGate feature={feature} what={name === 'Ask' ? 'The assistant' : name}>
          {tab === 'suggestions' && <Suggestions />}
          {tab === 'forecasts' && <Forecasts />}
          {tab === 'profit' && <Profit />}
          {tab === 'customers' && <Customers />}
          {tab === 'ask' && (can('ai.ask') ? <Ask /> : <Notice>Asking questions needs the AI assistant permission.</Notice>)}
        </PlanGate>
      </div>
    </>
  );
}

// ---- Suggestions ----

const KINDS: Record<string, string> = { PRICE_UP: 'Price', PROMOTE: 'Promote', SLOW_ITEM: 'Slow seller', COMBO: 'Combo', STAFFING: 'Staffing', WASTAGE: 'Wastage', REDUCE_PURCHASE: 'Buying', RESTOCK: 'Tomorrow' };
const LEVELS: Record<string, string> = { HIGH: 'High confidence', MEDIUM: 'Medium confidence', LOW: 'Low confidence' };
const MONEY = new Set(['averagePrice', 'costPerPlate', 'suggestedIncrease', 'wastedValue', 'usedValue']);
const LABELS: Record<string, string> = {
  plates: 'Plates sold', previousPlates: 'Plates in the four weeks before', averagePrice: 'Average price', costPerPlate: 'Ingredients per plate', marginPercent: 'Kept after ingredients (%)',
  medianMarginPercent: 'Middle margin of your dishes (%)', medianPlates: 'Middle plates sold', suggestedIncrease: 'Suggested increase', days: 'Open days looked at', together: 'Orders with both',
  ordersWithFirst: 'Orders with the first', ordersWithSecond: 'Orders with the second', orders: 'All orders', lift: 'Times more than chance', ordersPerHour: 'Orders an hour then',
  usualOrdersPerHour: 'Orders in a usual hour', weeks: 'Weeks seen', wasted: 'Thrown away', wastedValue: 'Value thrown away', used: 'Used in dishes', usedValue: 'Value used',
  onHand: 'In stock', received: 'Bought', daysOfCover: 'Days the stock lasts', dishesCovered: 'Dishes forecast',
};

function Evidence({ e }: { e: Record<string, unknown> }) {
  const unit = typeof e.unit === 'string' ? ` ${e.unit}` : '';
  const rows = Object.entries(e).filter(([k, v]) => LABELS[k] && v != null);
  const ingredients = Array.isArray(e.ingredients) ? (e.ingredients as Record<string, unknown>[]) : [];
  return (
    <div className="mt-2 space-y-2 text-sm">
      {typeof e.basis === 'string' && <p>{e.basis}</p>}
      {rows.length > 0 && <dl className="grid gap-x-6 gap-y-1 sm:grid-cols-2">{rows.map(([k, v]) => (
        <div key={k} className="flex justify-between gap-3 border-b border-line/40 py-1"><dt className="text-ink-soft">{LABELS[k]}</dt>
          <dd className="tabular-nums">{MONEY.has(k) ? formatMoney(Number(v)) : ['wasted', 'used', 'onHand', 'received'].includes(k) ? `${v}${unit}` : String(v)}</dd></div>
      ))}</dl>}
      {ingredients.length > 0 && <ul className="list-disc pl-5">{ingredients.map((i) => <li key={String(i.ingredientId)}>{String(i.name)}: buy {String(i.buy)} {String(i.unit)} (in stock {String(i.onHand)})</li>)}</ul>}
    </div>
  );
}

function Suggestions() {
  const queries = useQueryClient();
  const [status, setStatus] = useState<'OPEN' | 'APPLIED' | 'DISMISSED'>('OPEN');
  const q = useQuery({ queryKey: ['recommendations', status], queryFn: () => unwrap(api.GET('/insights/recommendations', { params: { query: { status } } })) });
  const refresh = useMutation({ mutationFn: () => unwrap(api.POST('/insights/recommendations/refresh')), onSuccess: (list) => queries.setQueryData(['recommendations', 'OPEN'], list) });
  const act = useMutation({
    mutationFn: ({ id, verb }: { id: string; verb: 'apply' | 'dismiss' }) => unwrap(verb === 'apply' ? api.POST('/insights/recommendations/{id}/apply', { params: { path: { id } } }) : api.POST('/insights/recommendations/{id}/dismiss', { params: { path: { id } } })),
    onSettled: () => queries.invalidateQueries({ queryKey: ['recommendations'] }),
  });
  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <div className="w-56"><Choice label="Show" value={status} onChange={(e) => setStatus(e.target.value as typeof status)}><option value="OPEN">Open suggestions</option><option value="APPLIED">Done</option><option value="DISMISSED">Dismissed</option></Choice></div>
        {status === 'OPEN' && <Button look="secondary" busy={refresh.isPending} onClick={() => refresh.mutate()}>Check again now</Button>}
      </div>
      {act.isError && <Notice tone="error">{act.error.message}</Notice>}
      <QueryView query={q}>{(list) => list.length === 0 ? <p className="text-ink-soft">{status === 'OPEN' ? 'Nothing to suggest right now. Suggestions need at least two weeks of sales, and stock records for buying and wastage.' : 'None yet.'}</p> : (
        <ul className="space-y-3">{list.map((r) => (
          <li key={r.id}><article aria-label={r.headline} className="rounded-card border border-line bg-surface p-4">
            <div className="flex flex-wrap items-center gap-2 text-sm"><span className="rounded-control bg-ink px-2 py-0.5 font-semibold text-bg">{KINDS[r.kind] ?? r.kind}</span>
              {r.level && <span className="text-ink-soft">{LEVELS[r.level]} ({Math.round((r.confidence ?? 0) * 100)}%)</span>}</div>
            <p className="mt-2 text-lg font-semibold">{r.headline}</p>
            <details className="mt-1"><summary className="min-h-12 cursor-pointer content-center font-semibold underline">Why</summary><Evidence e={r.evidence} /></details>
            {status === 'OPEN' ? (
              <div className="mt-3 flex flex-wrap gap-3">
                <Button onClick={() => act.mutate({ id: r.id, verb: 'apply' })} disabled={act.isPending}>Done it</Button>
                <Button look="secondary" onClick={() => act.mutate({ id: r.id, verb: 'dismiss' })} disabled={act.isPending}>Not for us</Button>
              </div>
            ) : <p className="mt-2 text-sm text-ink-soft">{r.appliedAt ? `Done ${when(r.appliedAt)}` : r.dismissedAt ? `Dismissed ${when(r.dismissedAt)}; it may come back after 30 days if still true.` : ''}</p>}
          </article></li>
        ))}</ul>
      )}</QueryView>
    </div>
  );
}

// ---- Forecasts and the purchase plan ----

const CONFIDENCE: Record<string, string> = { HIGH: 'Reliable', MEDIUM: 'Fair', LOW: 'Rough' };

function Forecasts() {
  const today = indiaToday();
  const days = Array.from({ length: 7 }, (_, i) => addDays(today, i + 1));
  const [day, setDay] = useState(days[0]);
  const branches = useBranches();
  const [branchId, setBranch] = useState('');
  const branch = branchId || branches.data?.[0]?.id;
  const q = useQuery({ queryKey: ['forecasts', day], queryFn: () => unwrap(api.GET('/insights/forecasts', { params: { query: { day } } })) });
  const plan = useQuery({ queryKey: ['purchase-plan', day, branch], enabled: !!branch, queryFn: () => unwrap(api.GET('/insights/purchase-plan', { params: { query: { day, branchId: branch! } } })) });
  const name = (d: string) => new Intl.DateTimeFormat('en-IN', { weekday: 'long', day: 'numeric', month: 'short', timeZone: 'UTC' }).format(new Date(`${d}T00:00:00Z`));
  return (
    <div className="space-y-8">
      <div className="w-64"><Choice label="Day" value={day} onChange={(e) => setDay(e.target.value)}>{days.map((d, i) => <option key={d} value={d}>{i === 0 ? `Tomorrow, ${name(d)}` : name(d)}</option>)}</Choice></div>
      <QueryView query={q}>{(f) => (
        <section aria-labelledby="dishes">
          <h2 id="dishes" className="mb-2 text-xl font-bold">Dishes expected</h2>
          {f.items.length === 0 ? <p className="text-ink-soft">No forecast for this day. Forecasts are made each night for dishes with at least six weeks of sales, and shown only when they beat &ldquo;same day last week&rdquo;.</p> : (
            <div className="overflow-x-auto"><table className="w-full rounded-card border border-line bg-surface text-left">
              <thead><tr className="border-b border-line text-sm text-ink-soft"><th className="px-4 py-2">Dish</th><th className="px-4 py-2 text-right">Expected plates</th><th className="px-4 py-2 text-right">Likely range</th><th className="px-4 py-2">How sure</th><th className="px-4 py-2">Why</th></tr></thead>
              <tbody>{f.items.map((i) => (
                <tr key={`${i.branchId}-${i.menuItemId}`} className="border-b border-line/40 align-top"><td className="px-4 py-2">{i.name}{(branches.data?.length ?? 0) > 1 && <span className="block text-sm text-ink-soft">{i.branch}</span>}</td>
                  <td className="px-4 py-2 text-right tabular-nums">{Math.round(i.expected)}</td><td className="px-4 py-2 text-right tabular-nums">{Math.round(i.low)}–{Math.round(i.high)}</td>
                  <td className="px-4 py-2">{CONFIDENCE[i.confidence]}<span className="block text-sm text-ink-soft">off by {i.modelError.toFixed(1)} a day; last week&apos;s rule {i.baselineError.toFixed(1)}</span></td>
                  <td className="px-4 py-2 text-sm">{i.explanation}</td></tr>
              ))}</tbody>
            </table></div>
          )}
          <p className="mt-2 text-sm text-ink-soft">
            {f.held > 0 && `${f.held} ${f.held === 1 ? 'dish is' : 'dishes are'} left out because the forecast did no better than "same day last week". `}
            {f.lastRun ? `Last made ${when(f.lastRun.startedAt)}${f.lastRun.outcome === 'FAILED' ? ', with a problem: some restaurants were skipped' : ''}.` : 'Forecasts have not been made yet.'}
            {' '}The range is where 8 days in 10 fell when tested.
          </p>
        </section>
      )}</QueryView>
      <section aria-labelledby="buy">
        <h2 id="buy" className="mb-2 text-xl font-bold">What to have in stock</h2>
        {(branches.data?.length ?? 0) > 1 && <div className="mb-3 w-64"><Choice label="Branch" value={branch ?? ''} onChange={(e) => setBranch(e.target.value)}>{branches.data?.map((b) => <option key={b.id} value={b.id}>{b.name}</option>)}</Choice></div>}
        <QueryView query={plan}>{(p) => (
          <>
            {p.ingredients.length === 0 ? <p className="text-ink-soft">{p.dishesCovered === 0 ? 'No forecast dishes for this branch and day.' : 'The forecast dishes have no stock use on record yet. Add recipes and the plan follows.'}</p> : (
              <table className="w-full rounded-card border border-line bg-surface text-left">
                <thead><tr className="border-b border-line text-sm text-ink-soft"><th className="px-4 py-2">Ingredient</th><th className="px-4 py-2 text-right">May use</th><th className="px-4 py-2 text-right">In stock</th><th className="px-4 py-2 text-right">Buy</th></tr></thead>
                <tbody>{p.ingredients.map((l) => (
                  <tr key={l.ingredientId} className="border-b border-line/40"><td className="px-4 py-2">{l.name}</td><td className="px-4 py-2 text-right tabular-nums">{l.expectedUse}–{l.highUse} {l.unit}</td>
                    <td className="px-4 py-2 text-right tabular-nums">{l.onHand} {l.unit}</td><td className="px-4 py-2 text-right font-semibold tabular-nums">{l.buy > 0 ? `${l.buy} ${l.unit}` : 'Enough'}</td></tr>
                ))}</tbody>
              </table>
            )}
            <p className="mt-2 text-sm text-ink-soft">{p.basis}{p.uncovered.length > 0 && ` Not counted, as they have no reliable forecast: ${p.uncovered.slice(0, 8).join(', ')}${p.uncovered.length > 8 ? ' and more' : ''}.`}</p>
          </>
        )}</QueryView>
      </section>
    </div>
  );
}

// ---- Profitability and customers ----

function Profit() {
  const q = useQuery({ queryKey: ['profitability'], queryFn: () => unwrap(api.GET('/insights/profitability')) });
  return (
    <QueryView query={q}>{(p) => (
      <div className="space-y-4">
        <dl className="grid gap-px overflow-hidden rounded-card border border-line bg-line sm:grid-cols-3">
          <Stat label={`Dish revenue, ${span(p.from, p.to)}`} value={formatMoney(p.revenue)} />
          <Stat label="Ingredients used" value={p.cost == null ? 'Not known' : formatMoney(p.cost)} note="For dishes with a known cost" />
          <Stat label="Kept after ingredients" value={p.marginPercent == null ? 'Not known' : `${p.marginPercent}%`} />
        </dl>
        {p.items.length === 0 ? <p className="text-ink-soft">No dishes sold in the last four weeks.</p> : (
          <div className="overflow-x-auto"><table className="w-full rounded-card border border-line bg-surface text-left">
            <thead><tr className="border-b border-line text-sm text-ink-soft"><th className="px-4 py-2">Dish</th><th className="px-4 py-2 text-right">Plates</th><th className="px-4 py-2 text-right">Price</th>
              <th className="px-4 py-2 text-right">Ingredients</th><th className="px-4 py-2 text-right">Kept per plate</th><th className="px-4 py-2 text-right">Kept in all</th></tr></thead>
            <tbody>{p.items.map((i) => (
              <tr key={i.menuItemId} className="border-b border-line/40"><td className="px-4 py-2">{i.name}</td><td className="px-4 py-2 text-right tabular-nums">{i.quantity}</td><td className="px-4 py-2 text-right tabular-nums">{formatMoney(i.averagePrice)}</td>
                {i.costPerPlate == null ? <td colSpan={3} className="px-4 py-2 text-right text-ink-soft">No recipe or stock use recorded</td> : <>
                  <td className="px-4 py-2 text-right tabular-nums">{formatMoney(i.costPerPlate)}</td>
                  <td className="px-4 py-2 text-right tabular-nums">{formatMoney(i.marginPerPlate!)} ({i.marginPercent}%){i.costedShare < 100 && <span className="block text-sm text-ink-soft">from {i.costedShare}% of plates</span>}</td>
                  <td className="px-4 py-2 text-right tabular-nums">{formatMoney(i.contribution!)}</td></>}</tr>
            ))}</tbody>
          </table></div>
        )}
        <p className="text-sm text-ink-soft">Ingredient cost is what the stock ledger says each plate used, at the price you paid. Lowest margin first.</p>
      </div>
    )}</QueryView>
  );
}

const SOURCES: Record<string, string> = { QR: 'QR code', CUSTOMER_APP: 'Customer app', CUSTOMER_WEB: 'Website', WAITER: 'Waiter', POS: 'Till', ZOMATO: 'Zomato', SWIGGY: 'Swiggy', OTHER_PARTNER: 'Other apps' };
const FULFILMENT: Record<string, string> = { DINE_IN: 'Dine in', TAKEAWAY: 'Takeaway', DELIVERY: 'Delivery' };

function Customers() {
  const q = useQuery({ queryKey: ['customer-patterns'], queryFn: () => unwrap(api.GET('/insights/customers')) });
  return (
    <QueryView query={q}>{(c) => (
      <div className="space-y-6">
        <dl className="grid gap-px overflow-hidden rounded-card border border-line bg-line sm:grid-cols-2 xl:grid-cols-4">
          <Stat label={`Customers, ${span(c.from, c.to)}`} value={c.customers} note={`${c.newCustomers} new, ${c.returning} returning`} />
          <Stat label="Came back" value={`${c.repeatShare}%`} note="Ordered before this period too" />
          <Stat label="Orders each" value={c.ordersPerCustomer} note={c.daysBetweenOrders != null ? `${c.daysBetweenOrders} days apart on average` : undefined} />
          <Stat label="Orders without an account" value={c.guestOrders} note="Walk-ins and guests" />
        </dl>
        <div className="grid gap-6 md:grid-cols-2">
          {([['Where orders come from', c.bySource, SOURCES], ['How they are served', c.byFulfilment, FULFILMENT]] as const).map(([title, rows, names]) => (
            <section key={title} aria-label={title}><h3 className="mb-2 font-bold">{title}</h3>
              <table className="w-full rounded-card border border-line bg-surface text-left"><tbody>{rows.map((r) => (
                <tr key={r.key} className="border-b border-line/40"><td className="px-4 py-2">{names[r.key as keyof typeof names] ?? r.key}</td><td className="px-4 py-2 text-right tabular-nums">{r.orders} orders</td><td className="px-4 py-2 text-right tabular-nums">{formatMoney(r.sales)}</td></tr>
              ))}</tbody></table></section>
          ))}
        </div>
        <p className="text-sm text-ink-soft">Totals only. No customer is named here.</p>
      </div>
    )}</QueryView>
  );
}

// ---- The assistant ----

const TOOLS: Record<string, string> = { best_sellers: 'Dish sales', profitability: 'Margins', purchase_plan: 'Forecasts and stock', recommendations: 'Suggestions', weekdays: 'Sales by weekday',
  hours: 'Sales by hour', sales_totals: 'Sales totals', dish_changes: 'Dish changes', branch_changes: 'Branch changes', sales_by_day: 'Sales by day' };

function Ask() {
  const catalog = useQuery({ queryKey: ['assistant'], queryFn: () => unwrap(api.GET('/assistant/questions')) });
  const [answers, setAnswers] = useState<{ question: string; answer: Schemas['Answer'] }[]>([]);
  const [typed, setTyped] = useState('');
  const queries = useQueryClient();
  const conversationId = answers[0]?.answer.conversationId;
  const ask = useMutation({
    mutationFn: (input: { questionId?: string; question?: string; label: string }) => body(api.POST('/assistant/questions', { body: { questionId: input.questionId, question: input.question, conversationId } })),
    onSuccess: (r, input) => { if (r.data) setAnswers((a) => [{ question: input.label, answer: r.data! }, ...a]); setTyped(''); queries.invalidateQueries({ queryKey: ['assistant'] }); },
  });
  return (
    <QueryView query={catalog}>{(c) => (
      <div className="space-y-6">
        <section aria-labelledby="questions">
          <h2 id="questions" className="mb-2 text-xl font-bold">Ask about your restaurant</h2>
          <div className="flex flex-wrap gap-2">{c.questions.map((q) => (
            <Button key={q.id} look="secondary" disabled={ask.isPending} onClick={() => ask.mutate({ questionId: q.id, label: q.text })}>{q.text}</Button>
          ))}</div>
          <p className="mt-2 text-sm text-ink-soft">These are answered by the platform from your own figures, and are free.</p>
        </section>
        {c.modelConnected ? (
          <form className="flex flex-wrap items-end gap-3" onSubmit={(e) => { e.preventDefault(); if (typed.trim()) ask.mutate({ question: typed.trim(), label: typed.trim() }); }}>
            <div className="min-w-72 flex-1"><Field label="Or type a question" value={typed} maxLength={500} onChange={(e) => setTyped(e.target.value)} hint={c.questionsLeft != null ? `${c.questionsLeft} typed questions left this month` : undefined} /></div>
            <Button type="submit" busy={ask.isPending} disabled={!typed.trim()}>Ask</Button>
          </form>
        ) : <Notice>Typed questions need an AI model, and the platform has not connected one yet. The questions above work now.</Notice>}
        {ask.isError && <Notice tone="error">{ask.error.message}</Notice>}
        <div aria-live="polite" className="space-y-4">
          {answers.map(({ question, answer }, i) => (
            <article key={`${answers.length - i}`} aria-label={question} className="rounded-card border border-line bg-surface p-4">
              <h3 className="font-bold">{question}</h3>
              <p className="mt-2 whitespace-pre-line">{answer.text}</p>
              <p className="mt-3 text-sm text-ink-soft">From: {answer.sources.map((s) => `${TOOLS[s.tool] ?? s.tool} (${s.rows} ${s.rows === 1 ? 'row' : 'rows'})`).join(', ')}. Answered by {answer.answeredBy === 'platform' ? 'the platform' : answer.answeredBy}.</p>
            </article>
          ))}
        </div>
      </div>
    )}</QueryView>
  );
}
